// Package httpcapture 为 net/http、Gin、Chi 等提供入口层 JSON 采集，不参与业务处理。
package httpcapture

import (
	"bufio"
	"errors"
	"github.com/felixge/httpsnoop"
	"io"
	reconcile "io.reconcile/validation-sdk-go"
	"io.reconcile/validation-sdk-go/internal/jsonvalue"
	"net"
	"net/http"
	"strings"
)

// Route 只允许精确 method/path 命中的 JSON 接口采集，避免意外收集其他请求。
type Route struct {
	Method   string // 大写 HTTP 方法。
	Path     string // 精确 URL 路径，不包含 query。
	Binding  string // 平台下载配置中的 bindingId。
	Statuses []int  // 可采集返回状态；为空只接受 200。
}

// buffer 在调用原读写方法后保存有限数据；超限清空，绝不上传截断正文。
type buffer struct {
	data     []byte // 已经经过业务读写的片段。
	limit    int    // 单侧容量上限。
	overflow bool   // 一旦超限，不再分配正文缓冲。
}

// add 复制必要片段，避免持有业务后续复用的字节切片。
func (b *buffer) add(p []byte) {
	if b.overflow {
		return
	}
	if len(p) > b.limit-len(b.data) {
		b.overflow = true
		b.data = nil
		return
	}
	b.data = append(b.data, p...)
}

// bodyReader 不预读请求，Close 和 Read 错误原样传给业务。
type bodyReader struct {
	io.ReadCloser         // 原请求体。
	capture       *buffer // 请求采集缓冲。
	eof           bool    // 已明确读到请求结尾。
	failed        bool    // 底层读取发生非 EOF 错误。
}

// Read 只记录本次业务真正读取的字节。
func (r *bodyReader) Read(p []byte) (int, error) {
	n, e := r.ReadCloser.Read(p)
	r.capture.add(p[:n])
	if e == io.EOF {
		r.eof = true
	} else if e != nil {
		r.failed = true
	}
	return n, e
}

// jsonHeaders 只采集未压缩 JSON，不采集 Cookie、鉴权头等数据。
func jsonHeaders(h http.Header) bool {
	c := strings.ToLower(strings.TrimSpace(strings.Split(h.Get("Content-Type"), ";")[0]))
	enc := strings.ToLower(h.Get("Content-Encoding"))
	return (c == "application/json" || strings.HasSuffix(c, "+json")) && (enc == "" || enc == "identity")
}

// New 校验并冻结路由；每次请求最多保留两侧 maxBodyBytes，默认为 64KiB。
// 保留 ResponseWriter 的 Flusher/Hijacker/Pusher/ReaderFrom 等接口。Flush、升级连接
// 或 ReaderFrom 快速通道仍执行原行为，但跳过采集；流式接口请使用显式完成事件。
func New(client *reconcile.Client, routes []Route, maxBodyBytes int) (func(http.Handler) http.Handler, error) {
	if maxBodyBytes == 0 {
		maxBodyBytes = 65536
	}
	if client == nil || maxBodyBytes < 1 || maxBodyBytes > 1048576 {
		return nil, errors.New("invalid capture options")
	}
	configured := map[string]Route{}
	for _, r := range routes {
		key := r.Method + " " + r.Path
		if r.Method == "" || r.Method != strings.ToUpper(r.Method) || !strings.HasPrefix(r.Path, "/") || r.Binding == "" {
			return nil, errors.New("invalid capture route")
		}
		if _, exists := configured[key]; exists {
			return nil, errors.New("duplicate capture route")
		}
		r.Statuses = append([]int(nil), r.Statuses...)
		if len(r.Statuses) == 0 {
			r.Statuses = []int{200}
		}
		for _, code := range r.Statuses {
			if code < 100 || code > 599 {
				return nil, errors.New("invalid capture status")
			}
		}
		configured[key] = r
	}
	return func(next http.Handler) http.Handler {
		return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
			route, found := configured[r.Method+" "+r.URL.Path]
			if !found || !jsonHeaders(r.Header) || r.Body == nil {
				next.ServeHTTP(w, r)
				return
			}
			input, output := &buffer{limit: maxBodyBytes}, &buffer{limit: maxBodyBytes}
			reader := &bodyReader{ReadCloser: r.Body, capture: input}
			original := r.Body
			r.Body = reader
			defer func() { r.Body = original }()
			status, eligible, streamed, writeFailed := 0, false, false, false
			recordHeader := func(code int) {
				if status == 0 && code >= 200 {
					status = code
					eligible = jsonHeaders(w.Header())
				}
			}
			wrapped := httpsnoop.Wrap(w, httpsnoop.Hooks{
				WriteHeader: func(next httpsnoop.WriteHeaderFunc) httpsnoop.WriteHeaderFunc {
					return func(code int) { recordHeader(code); next(code) }
				},
				Write: func(next httpsnoop.WriteFunc) httpsnoop.WriteFunc {
					return func(p []byte) (int, error) {
						recordHeader(200)
						n, e := next(p)
						output.add(p[:n])
						if e != nil {
							writeFailed = true
						}
						return n, e
					}
				},
				Flush: func(next httpsnoop.FlushFunc) httpsnoop.FlushFunc { return func() { streamed = true; next() } },
				Hijack: func(next httpsnoop.HijackFunc) httpsnoop.HijackFunc {
					return func() (net.Conn, *bufio.ReadWriter, error) { streamed = true; return next() }
				},
				ReadFrom: func(next httpsnoop.ReadFromFunc) httpsnoop.ReadFromFunc {
					return func(src io.Reader) (int64, error) { streamed = true; return next(src) }
				},
			})
			next.ServeHTTP(wrapped, r) // 业务 panic 原样传播，不通过 defer 上报伪造的完整结果。
			allowed := false
			for _, s := range route.Statuses {
				if s == status {
					allowed = true
				}
			}
			if !allowed || !eligible {
				client.RecordAdapterSkip(false)
				return
			}
			complete := reader.eof || (r.ContentLength >= 0 && int64(len(input.data)) == r.ContentLength)
			if streamed || writeFailed || reader.failed || !complete || input.overflow || output.overflow {
				client.RecordAdapterSkip(true)
				return
			}
			req, e1 := jsonvalue.Decode(input.data)
			resp, e2 := jsonvalue.Decode(output.data)
			if e1 != nil || e2 != nil {
				client.RecordCaptureFailure()
				return
			}
			client.Capture(r.Context(), route.Binding, reconcile.Observation{Args: []any{req}, Result: resp, Context: map[string]any{"http": map[string]any{"status": status}}})
		})
	}, nil
}
