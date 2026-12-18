package evidencerpc

import (
	"context"
	"errors"
	"github.com/apache/thrift/lib/go/thrift"
	"io"
	reconcile "io.reconcile/validation-sdk-go"
	"net"
	"sync"
)

// ThriftTransport 每次请求独立连接，避免多个 worker 共享非线程安全的 TProtocol。
type ThriftTransport struct {
	options Options               // 构造时冻结配置；本适配只支持 binary/unframed 明文。
	mu      sync.Mutex            // 保护 closed 和在途连接集合。
	closed  bool                  // 关闭后立即拒绝新请求。
	active  map[net.Conn]struct{} // Close 取消所有在途调用。
}

// NewThriftTransport 当前平台 Thrift 入口仅支持显式明文；不忽略 TLS 配置。
func NewThriftTransport(o Options) (*ThriftTransport, error) {
	if err := o.validate(); err != nil {
		return nil, err
	}
	if !o.Plaintext || o.TLSConfig != nil {
		return nil, errors.New("Thrift requires explicit plaintext; TLS not supported")
	}
	return &ThriftTransport{options: o, active: make(map[net.Conn]struct{})}, nil
}

// boundedWire 适配官方协议并对累计读写字节限流；socket 使用总 deadline。
type boundedWire struct {
	net.Conn
	read    int
	written int
}

// Read 拒绝超过消息大小预算的读取，避免恶意长度引发超大分配后的读取。
func (w *boundedWire) Read(b []byte) (int, error) {
	if len(b) > maxMessage-w.read {
		return 0, errors.New("Thrift response too large")
	}
	n, e := w.Conn.Read(b)
	w.read += n
	return n, e
}

// Write 限制整个协议消息大小，包含信封之外的字段头开销。
func (w *boundedWire) Write(b []byte) (int, error) {
	if len(b) > maxMessage-w.written {
		return 0, errors.New("Thrift request too large")
	}
	n, e := w.Conn.Write(b)
	w.written += n
	return n, e
}

// Open 已由 DialContext 建立连接。
func (w *boundedWire) Open() error { return nil }

// IsOpen 连接生命周期由调用者管理。
func (w *boundedWire) IsOpen() bool { return true }

// Flush 此实现不使用缓冲，不需要额外写入。
func (w *boundedWire) Flush(context.Context) error { return nil }

// RemainingBytes 返回可读取预算，供协议预检字符串长度。
func (w *boundedWire) RemainingBytes() uint64 { return uint64(maxMessage - w.read) }

// Send 严格校验固定方法/序号/成功字段，支持超时、取消和并发 Close。
func (t *ThriftTransport) Send(ctx context.Context, event *reconcile.Event) (reconcile.Receipt, error) {
	if ctx == nil {
		return reconcile.Receipt{}, failure("nil send context", 0, false)
	}
	body, err := t.options.envelope(event)
	if err != nil {
		return reconcile.Receipt{}, err
	}
	if len(body)+32 > maxMessage {
		return reconcile.Receipt{}, failure("Thrift message too large", 413, false)
	}
	t.mu.Lock()
	closed := t.closed
	t.mu.Unlock()
	if closed {
		return reconcile.Receipt{}, failure("Thrift transport closed", 0, false)
	}
	bounded, cancel := boundedContext(ctx, t.options.Timeout)
	defer cancel()
	conn, err := (&net.Dialer{}).DialContext(bounded, "tcp", t.options.address())
	if err != nil {
		return reconcile.Receipt{}, failure("Thrift connection failed", 0, ctx.Err() == nil)
	}
	defer conn.Close()
	t.mu.Lock()
	if t.closed {
		t.mu.Unlock()
		return reconcile.Receipt{}, failure("Thrift transport closed", 0, false)
	}
	t.active[conn] = struct{}{}
	t.mu.Unlock()
	defer func() { t.mu.Lock(); delete(t.active, conn); t.mu.Unlock() }()
	stop := context.AfterFunc(bounded, func() { conn.Close() })
	defer stop()
	deadline, _ := bounded.Deadline()
	if err = conn.SetDeadline(deadline); err != nil {
		return reconcile.Receipt{}, failure("Thrift deadline failed", 0, false)
	}
	p := thrift.NewTBinaryProtocolConf(&boundedWire{Conn: conn}, &thrift.TConfiguration{MaxMessageSize: maxMessage, TBinaryStrictRead: thrift.BoolPtr(true), TBinaryStrictWrite: thrift.BoolPtr(true)})
	raw, err := exchange(bounded, p, body)
	if err != nil {
		var network net.Error
		t.mu.Lock()
		closed = t.closed
		t.mu.Unlock()
		retry := !closed && ctx.Err() == nil && (errors.As(err, &network) || errors.Is(err, io.EOF) || errors.Is(err, io.ErrUnexpectedEOF) || bounded.Err() != nil)
		return reconcile.Receipt{}, failure("Thrift exchange failed", 0, retry)
	}
	return parseReply(raw)
}

// exchange 使用官方 Apache Thrift 二进制编解码器，匹配 evidence.thrift 单字符串方法。
func exchange(ctx context.Context, p *thrift.TBinaryProtocol, body string) (string, error) {
	steps := []func() error{
		func() error { return p.WriteMessageBegin(ctx, "submit", thrift.CALL, 1) },
		func() error { return p.WriteStructBegin(ctx, "submit_args") },
		func() error { return p.WriteFieldBegin(ctx, "envelope", thrift.STRING, 1) },
		func() error { return p.WriteString(ctx, body) },
		func() error { return p.WriteFieldEnd(ctx) }, func() error { return p.WriteFieldStop(ctx) },
		func() error { return p.WriteStructEnd(ctx) }, func() error { return p.WriteMessageEnd(ctx) }, func() error { return p.Flush(ctx) },
	}
	for _, step := range steps {
		if err := step(); err != nil {
			return "", err
		}
	}
	name, kind, seq, err := p.ReadMessageBegin(ctx)
	if err != nil {
		return "", err
	}
	if name != "submit" || kind != thrift.REPLY || seq != 1 {
		return "", errors.New("invalid Thrift response header")
	}
	if _, err = p.ReadStructBegin(ctx); err != nil {
		return "", err
	}
	_, typ, id, err := p.ReadFieldBegin(ctx)
	if err != nil {
		return "", err
	}
	if typ != thrift.STRING || id != 0 {
		return "", errors.New("missing Thrift result")
	}
	raw, err := p.ReadString(ctx)
	if err != nil {
		return "", err
	}
	if err = p.ReadFieldEnd(ctx); err != nil {
		return "", err
	}
	_, typ, _, err = p.ReadFieldBegin(ctx)
	if err != nil {
		return "", err
	}
	if typ != thrift.STOP {
		return "", errors.New("unexpected Thrift result field")
	}
	if err = p.ReadStructEnd(ctx); err != nil {
		return "", err
	}
	if err = p.ReadMessageEnd(ctx); err != nil {
		return "", err
	}
	return raw, nil
}

// Close 幂等取消所有在途连接，禁止后续上报。
func (t *ThriftTransport) Close() error {
	t.mu.Lock()
	defer t.mu.Unlock()
	t.closed = true
	for c := range t.active {
		c.Close()
	}
	return nil
}
