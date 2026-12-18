package reconcile

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"io"
	"io.reconcile/validation-sdk-go/internal/jsonvalue"
	"net"
	"net/http"
	"net/url"
	"strings"
	"time"
)

// EvidenceTransport 是可扩展通道边界；实现必须并发安全、响应 context 取消且返回真实回执。
// 禁止自行记录正文或认证令牌；SDK 不为每次发送创建不可回收的 goroutine。
type EvidenceTransport interface {
	Send(context.Context, *Event) (Receipt, error)
}

// TransportError 用脱敏原因、HTTP 状态与可重试标志描述失败；不携带原始响应或 URL。
type TransportError struct {
	Status    int    // HTTP 状态；网络错误时为零。
	Retryable bool   // 仅网络、429、5xx 可有限重试。
	Reason    string // 不含令牌和业务字段的说明。
}

// Error 返回脱敏原因，满足 error 接口。
func (e *TransportError) Error() string { return e.Reason }

// HTTPTransport 使用实例独立连接池；固定可信目标、禁止重定向、默认验证 TLS。
type HTTPTransport struct {
	url    string          // 平台根地址加 /evidence，不从采集事件读取目标。
	token  string          // 实例持有的应用凭据，不输出日志。
	client *http.Client    // 有总请求时限的并发安全客户端。
	pool   *http.Transport // 本实例拥有的连接池，关闭时不影响其他客户端。
}

// NewHTTPTransport 构造固定地址通道；timeout 覆盖连接、响应头与正文读取。
func NewHTTPTransport(baseURL, token string, timeout time.Duration) (*HTTPTransport, error) {
	u, e := url.Parse(baseURL)
	if e != nil || u.Hostname() == "" || (u.Scheme != "http" && u.Scheme != "https") || u.User != nil || u.RawQuery != "" || u.Fragment != "" || u.Opaque != "" {
		return nil, errors.New("invalid platform HTTP base URL")
	}
	if len(token) < 16 || timeout <= 0 || timeout > 300*time.Second {
		return nil, errors.New("invalid credential or HTTP timeout")
	}
	for _, r := range token {
		if r < 33 || r > 126 {
			return nil, errors.New("invalid credential")
		}
	}
	pool := &http.Transport{Proxy: http.ProxyFromEnvironment, DialContext: (&net.Dialer{Timeout: 30 * time.Second, KeepAlive: 30 * time.Second}).DialContext, ForceAttemptHTTP2: true, MaxIdleConns: 100, IdleConnTimeout: 90 * time.Second, TLSHandshakeTimeout: 10 * time.Second, ExpectContinueTimeout: time.Second}
	client := &http.Client{Transport: pool, Timeout: timeout, CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse }}
	return &HTTPTransport{strings.TrimRight(baseURL, "/") + "/evidence", token, client, pool}, nil
}

// Send 执行一次上报；HTTP 200 也必须验证回执，失败重试由 Publisher 统一负责。
func (t *HTTPTransport) Send(ctx context.Context, event *Event) (Receipt, error) {
	if ctx == nil || event == nil || len(event.body) == 0 {
		return Receipt{}, &TransportError{Reason: "invalid send arguments"}
	}
	raw, e := t.post(ctx, t.url, event.body)
	if e != nil {
		return Receipt{}, e
	}
	receipt, e := receiptFrom(raw)
	if e != nil {
		return Receipt{}, &TransportError{Reason: "invalid platform receipt"}
	}
	return receipt, nil
}

// SendBatch 保留冻结 JSON 顺序发送一次 HTTP 请求；完整校验响应后才允许文件层推进确认位置。
func (t *HTTPTransport) SendBatch(ctx context.Context, events []*Event) (*BatchResponse, error) {
	if ctx == nil || len(events) == 0 || len(events) > 256 {
		return nil, &TransportError{Reason: "invalid batch size"}
	}
	var body bytes.Buffer
	body.WriteString(`{"events":[`)
	for i, event := range events {
		if event == nil {
			return nil, &TransportError{Reason: "nil event"}
		}
		if i > 0 {
			body.WriteByte(',')
		}
		body.Write(event.body)
	}
	body.WriteString(`]}`)
	if body.Len() > 2*1024*1024 {
		return nil, &TransportError{Reason: "batch exceeds size limit"}
	}
	raw, err := t.post(ctx, t.url+"/batch", body.Bytes())
	if err != nil {
		return nil, err
	}
	// 严格 JSON 解码拒绝重复键与尾随内容，再映射到类型化结构。
	if _, err = jsonvalue.Decode(raw); err != nil {
		return nil, &TransportError{Reason: "invalid batch receipt"}
	}
	response := new(BatchResponse)
	if err = json.Unmarshal(raw, response); err != nil {
		return nil, &TransportError{Reason: "invalid batch receipt"}
	}
	if _, err = confirmedPrefix(events, response); err != nil {
		return nil, err
	}
	return response, nil
}

// post 共用可信 URL、认证、连接池和响应体积限制；不把 HTTP 200 当作业务确认。
func (t *HTTPTransport) post(ctx context.Context, url string, body []byte) ([]byte, error) {
	request, e := http.NewRequestWithContext(ctx, http.MethodPost, url, bytes.NewReader(body))
	if e != nil {
		return nil, &TransportError{Reason: "invalid request"}
	}
	request.Header.Set("Authorization", "Bearer "+t.token)
	request.Header.Set("Content-Type", "application/json; charset=utf-8")
	request.Header.Set("Accept", "application/json")
	response, e := t.client.Do(request)
	if e != nil {
		return nil, &TransportError{Retryable: ctx.Err() == nil, Reason: "platform network unavailable"}
	}
	defer response.Body.Close()
	if response.StatusCode != 200 {
		return nil, &TransportError{Status: response.StatusCode, Retryable: response.StatusCode == 429 || response.StatusCode >= 500 && response.StatusCode <= 599, Reason: "platform HTTP rejected"}
	}
	raw, e := io.ReadAll(io.LimitReader(response.Body, 1024*1024+1))
	if e != nil {
		return nil, &TransportError{Retryable: ctx.Err() == nil, Reason: "receipt read failed"}
	}
	if e != nil || len(raw) > 1024*1024 {
		return nil, &TransportError{Reason: "invalid receipt size"}
	}
	return raw, nil
}

// CloseIdleConnections 释放空闲连接；应在 Publisher 关闭后由持有通道的应用调用。
func (t *HTTPTransport) CloseIdleConnections() { t.pool.CloseIdleConnections() }
