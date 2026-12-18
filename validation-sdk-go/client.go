package reconcile

import (
	"context"
	"errors"
	"sync"
	"sync/atomic"
	"time"
)

// ManagedTransport 是可转交生命周期的通道；基础 EvidenceTransport 仍保持原兼容契约。
type ManagedTransport interface {
	EvidenceTransport
	Close() error // 关闭本实例资源；自定义实现应有界返回。
}

// Client 统一装配采集器、投递器与关闭流程；应用启动后复用，不执行任何比对规则。
type Client struct {
	collector      *Collector   // 复用既有绑定、业务键、快照和采样。
	publisher      *Publisher   // 本客户端独立的有界队列与指标。
	closeTransport func() error // nil 表示借用外部通道，不改变宿主资源所有权。
	closed         atomic.Bool  // 关闭后即使未采样也拒绝新采集。
	once           sync.Once    // 保证并发 Close 只销毁一次资源。
	closeError     error        // 保存首次关闭结果，重复关闭不会伪造排空成功。
}

// NewClient 从平台配置装配客户端；通道由宿主提供和关闭，传输协议不影响采集代码。
func NewClient(path string, transport EvidenceTransport, delivery DeliveryOptions) (*Client, error) {
	return newClient(path, transport, delivery, nil)
}

// NewOwnedClient 接管通道生命周期；配置加载失败时也关闭通道，不泄漏 RPC 连接。
func NewOwnedClient(path string, transport ManagedTransport, delivery DeliveryOptions) (*Client, error) {
	if transport == nil {
		return nil, errors.New("transport required")
	}
	return newClient(path, transport, delivery, transport.Close)
}

// NewHTTPClient 是默认 HTTP 简化入口；地址和令牌由部署环境注入，不放到采集配置。
func NewHTTPClient(path, baseURL, token string, delivery DeliveryOptions) (*Client, error) {
	timeout := delivery.AttemptTimeout
	if timeout == 0 {
		timeout = DefaultDeliveryOptions().AttemptTimeout
	}
	transport, err := NewHTTPTransport(baseURL, token, timeout)
	if err != nil {
		return nil, err
	}
	return newClient(path, transport, delivery, func() error {
		transport.CloseIdleConnections()
		return nil
	})
}

// newClient 共享构造与失败回收，保留原始配置错误；不会隐藏错误并静默停止采集。
func newClient(path string, transport EvidenceTransport, delivery DeliveryOptions, cleanup func() error) (*Client, error) {
	publisher, err := NewPublisher(transport, delivery)
	if err != nil {
		if cleanup != nil {
			_ = cleanup()
		}
		return nil, err
	}
	collector, err := LoadCollector(path, publisher)
	if err != nil {
		ctx, cancel := context.WithTimeout(context.Background(), time.Second)
		defer cancel()
		publisher.Close(ctx)
		if cleanup != nil {
			_ = cleanup()
		}
		return nil, err
	}
	return &Client{collector: collector, publisher: publisher, closeTransport: cleanup}, nil
}

// Capture 只采集真实结果。异步 true 表示入队或未采样；同步 true 表示接收回执，均不是对账通过。
func (c *Client) Capture(ctx context.Context, binding string, observation Observation) bool {
	if c.closed.Load() {
		c.publisher.update(func(m *Metrics) { m.ClosedRejected++; m.Failed++ })
		return false
	}
	return c.collector.Capture(ctx, binding, observation)
}

// Metrics 返回线程安全副本；Failed 包含丢弃等子项，统计时不能重复累加。
func (c *Client) Metrics() Metrics { return c.publisher.Metrics() }

// Flush 等待投递处理完成，仍需用 Metrics 判断发送是否成功；调用者提供有界 context。
func (c *Client) Flush(ctx context.Context) bool { return c.publisher.Flush(ctx) }

// Close 停止提交、排空并关闭拥有的通道。无截止时间时使用五秒，超时返回明确错误。
// 内存模式不承诺补偿；文件模式保留未确认数据供下次启动恢复，积压时返回未排空错误。
// 通道收到取消信号后必须尽快结束；业务异常由业务自行处理。
func (c *Client) Close(ctx context.Context) error {
	if ctx == nil {
		return errors.New("close context required")
	}
	c.once.Do(func() {
		c.closed.Store(true)
		if _, exists := ctx.Deadline(); !exists {
			var cancel context.CancelFunc
			ctx, cancel = context.WithTimeout(ctx, 5*time.Second)
			defer cancel()
		}
		if !c.publisher.Close(ctx) {
			c.closeError = errors.New("delivery shutdown did not drain")
		}
		if c.closeTransport != nil {
			c.closeError = errors.Join(c.closeError, c.closeTransport())
		}
	})
	return c.closeError
}

// RecordCaptureFailure 供采集适配器记录投影/解码失败；不包含业务正文，不改变业务返回。
func (c *Client) RecordCaptureFailure() {
	if c != nil {
		c.publisher.update(func(m *Metrics) { m.CaptureFailed++; m.Failed++ })
	}
}

// RecordAdapterSkip 区分主动跳过与超限/不完整响应拒绝，方便接入方监控采集覆盖率。
func (c *Client) RecordAdapterSkip(rejected bool) {
	c.publisher.update(func(m *Metrics) {
		if rejected {
			m.AdapterRejected++
		} else {
			m.AdapterSkipped++
		}
	})
}
