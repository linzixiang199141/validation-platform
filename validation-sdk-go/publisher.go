package reconcile

import (
	"context"
	"errors"
	"math/rand"
	"sync"
	"time"
)

// DeliveryMode 定义投递发生在哪个执行环境，零值配置由默认选项补齐。
type DeliveryMode string

const (
	Async DeliveryMode = "ASYNC" // 使用有界队列和固定工作 goroutine。
	Sync  DeliveryMode = "SYNC"  // 调用 goroutine 等待平台确认，可能增加业务延迟。
)

// OverflowPolicy 定义队列满时的行为，不隐式改变接入方选择。
type OverflowPolicy string

const (
	DropAndCount OverflowPolicy = "DROP_AND_COUNT" // 丢弃并计数，不等待网络。
	CallerRuns   OverflowPolicy = "CALLER_RUNS"    // 调用 goroutine 执行发送，有界重试会增加耗时。
)

// DeliveryOptions 固定实例级投递策略；实例创建后不允许无同步地热改。
type DeliveryOptions struct {
	FileBuffer     *FileBufferOptions // nil 默认关闭；启用时同步落盘、后台发送。
	Mode           DeliveryMode       // ASYNC 或 SYNC，默认 ASYNC。
	Overflow       OverflowPolicy     // 队列溢出策略，默认 DROP_AND_COUNT。
	Capacity       int                // 队列事件数，另有固定工作 goroutine 的在途事件。
	Workers        int                // ASYNC 工作 goroutine 数，默认 2。
	Attempts       int                // 包含首次发送的次数上限，默认 3。
	AttemptTimeout time.Duration      // 每次通道调用的 context 时限，默认 3 秒。
	Backoff        time.Duration      // 重试退避基数；DefaultDeliveryOptions 为 50ms，显式零值禁用等待。
}

// DefaultDeliveryOptions 返回独立默认配置；调用方修改副本不会影响其他实例。
func DefaultDeliveryOptions() DeliveryOptions {
	return DeliveryOptions{Mode: Async, Overflow: DropAndCount, Capacity: 1024, Workers: 2, Attempts: 3, AttemptTimeout: 3 * time.Second, Backoff: 50 * time.Millisecond}
}

// Metrics 是并发安全计数的值副本，不包含业务字段或令牌；失败子项不可重复相加。
type Metrics struct {
	FilePersisted     uint64 // 本进程确认持久追加次数，不等于平台接收。
	FileRecovered     uint64 // 启动时恢复的未确认事件数。
	FileAcknowledged  uint64 // 有效上报回执确认事件数，不代表活动段已删除。
	FileRetries       uint64 // 失败后重新登记补传次数，不等于数据丢失数。
	FileRejected      uint64 // 未能确认落盘次数。
	FileDirectQueued  uint64 // 无法落盘后入内存直发队列的次数。
	FileIoErrors      uint64 // 文件操作异常次数。
	FilePending       uint64 // 当前待发与在途事件数，不含隔离。
	FileQuarantined   uint64 // 当前隔离与不完整文件数。
	FileBufferedBytes uint64 // 当前数据文件总字节数，含隔离。
	FileRetainedFiles uint64 // 当前所有数据段数，含隔离。

	AdapterSkipped  uint64 // 非目标状态或协议主动跳过。
	AdapterRejected uint64 // 正文超限、未读完或流式发送导致不完整，整条不采集。
	Queued          uint64 // 已进入异步队列。
	Delivered       uint64 // 获得 ACCEPTED/DUPLICATE 回执。
	Failed          uint64 // 所有采集和投递失败总数，包含丢弃。
	Dropped         uint64 // 队列溢出丢弃。
	Retried         uint64 // 实际额外发送次数。
	CaptureFailed   uint64 // 构建采集快照失败。
	SampledOut      uint64 // 按策略跳过的采集。
	CallerRuns      uint64 // 满队列时在调用方发送的次数。
	ClosedRejected  uint64 // 关闭后被拒绝的提交。
	ShutdownDropped uint64 // 关闭超时后取消的排队事件。
}

// Publisher 管理有界内存投递或可选文件补传；不落业务数据库，文件模式支持重启恢复。
type Publisher struct {
	file      *fileBuffer        // 可选独占文件队列，元数据由自己的锁保护。
	transport EvidenceTransport  // 并发安全、遵守 context 的宿主通道。
	options   DeliveryOptions    // 构造时复制的策略。
	mu        sync.Mutex         // 保护队列关闭、未完成计数、通知与指标。
	metrics   Metrics            // 实例私有累计计数。
	queue     chan *Event        // 只保存冻结事件，不保留业务请求 context。
	closed    bool               // 已经停止接受新事件。
	pending   int                // 排队、在途和同步发送总数。
	changed   chan struct{}      // 状态变化广播，Flush 使用，不采用扫队列轮询。
	lifecycle context.Context    // 实例生命周期，关闭超时会取消在途网络。
	cancel    context.CancelFunc // 仅取消本实例。
}

// NewPublisher 校验边界并启动固定 worker；参数错误立即返回，不运行到首次采集才报错。
func NewPublisher(transport EvidenceTransport, o DeliveryOptions) (*Publisher, error) {
	if transport == nil {
		return nil, errors.New("transport required")
	}
	defaults := DefaultDeliveryOptions()
	if o.Mode == "" {
		o.Mode = defaults.Mode
	}
	if o.Overflow == "" {
		o.Overflow = defaults.Overflow
	}
	if o.Capacity == 0 {
		o.Capacity = defaults.Capacity
	}
	if o.Workers == 0 {
		o.Workers = defaults.Workers
	}
	if o.Attempts == 0 {
		o.Attempts = defaults.Attempts
	}
	if o.AttemptTimeout == 0 {
		o.AttemptTimeout = defaults.AttemptTimeout
	}
	if o.Mode != Async && o.Mode != Sync || o.Overflow != DropAndCount && o.Overflow != CallerRuns || o.Capacity < 1 || o.Capacity > 100000 || o.Workers < 1 || o.Workers > 64 || o.Attempts < 1 || o.Attempts > 10 || o.AttemptTimeout <= 0 || o.AttemptTimeout > 300*time.Second || o.Backoff < 0 || o.Backoff > 2*time.Second {
		return nil, errors.New("invalid delivery options")
	}
	ctx, cancel := context.WithCancel(context.Background())
	p := &Publisher{transport: transport, options: o, queue: make(chan *Event, o.Capacity), changed: make(chan struct{}), lifecycle: ctx, cancel: cancel}
	if o.FileBuffer != nil {
		if o.Mode != Async {
			cancel()
			return nil, errors.New("file buffering requires ASYNC")
		}
		snapshot := *o.FileBuffer
		p.options.FileBuffer = &snapshot
		buffer, err := newFileBuffer(snapshot, func(event *Event) bool { return p.deliver(p.lifecycle, event) }, p.deliverBatch)
		if err != nil {
			cancel()
			return nil, err
		}
		p.file = buffer
	}
	if o.Mode == Async {
		for i := 0; i < o.Workers; i++ {
			go p.worker()
		}
	}
	return p, nil
}

// Metrics 返回快照供宿主监控；不绑定特定监控客户端。
func (p *Publisher) Metrics() Metrics {
	p.mu.Lock()
	m := p.metrics
	p.mu.Unlock()
	if p.file != nil {
		s := p.file.snapshot()
		m.FilePersisted = s.FilePersisted
		m.FileRecovered = s.FileRecovered
		m.FileAcknowledged = s.FileAcknowledged
		m.FileRetries = s.FileRetries
		m.FileRejected = s.FileRejected
		m.FileIoErrors = s.FileIoErrors
		m.FilePending = s.FilePending
		m.FileQuarantined = s.FileQuarantined
		m.FileBufferedBytes = s.FileBufferedBytes
		m.FileRetainedFiles = s.FileRetainedFiles
	}
	return m
}

// update 在统一锁下修改指标，防止采集线程与 worker 竞争。
func (p *Publisher) update(f func(*Metrics)) { p.mu.Lock(); defer p.mu.Unlock(); f(&p.metrics) }

// notify 在持有 mu 时唤醒全部 Flush/Close 等待者。
func (p *Publisher) notify() { close(p.changed); p.changed = make(chan struct{}) }

// complete 结束一个已接受事件并通知排空等待者。
func (p *Publisher) complete() { p.mu.Lock(); defer p.mu.Unlock(); p.pending--; p.notify() }

// Publish 返回是否接受/确认；ASYNC true 表示内存入队或文件持久接收，均不等于比对通过。
// DIRECT_SEND 降级只保证内存接收，观察 FileDirectQueued；SYNC/CallerRuns 尊重调用者取消。
// 已进入异步队列的事件使用 SDK 生命周期，不因业务请求 context 结束而被取消。
func (p *Publisher) Publish(ctx context.Context, event *Event) bool {
	p.mu.Lock()
	if p.closed {
		p.metrics.ClosedRejected++
		p.metrics.Failed++
		p.mu.Unlock()
		return false
	}
	if ctx == nil || ctx.Err() != nil || event == nil || len(event.body) == 0 {
		p.metrics.Failed++
		p.mu.Unlock()
		return false
	}
	if p.file != nil {
		p.mu.Unlock()
		if p.file.append(event) {
			return true
		}
		p.mu.Lock()
		if p.closed {
			p.metrics.ClosedRejected++
			p.metrics.Failed++
			p.mu.Unlock()
			return false
		}
		if p.options.FileBuffer.Overflow == FileDirectSend {
			select {
			case p.queue <- event:
				p.pending++
				p.metrics.Queued++
				p.metrics.FileDirectQueued++
				p.mu.Unlock()
				return true
			default:
				p.metrics.Dropped++
			}
		}
		p.metrics.Failed++
		p.mu.Unlock()
		return false
	}
	p.pending++
	if p.options.Mode == Async {
		select {
		case p.queue <- event:
			p.metrics.Queued++
			p.mu.Unlock()
			return true
		default:
		}
		if p.options.Overflow == DropAndCount {
			p.pending--
			p.metrics.Dropped++
			p.metrics.Failed++
			p.notify()
			p.mu.Unlock()
			return false
		}
		p.metrics.CallerRuns++
	}
	p.mu.Unlock()
	defer p.complete()
	return p.deliver(ctx, event)
}

// call 隔离自定义通道 panic，避免 worker 退出或覆盖业务结果；不恢复业务方法自身的 panic。
func (p *Publisher) call(ctx context.Context, event *Event) (r Receipt, err error) {
	defer func() {
		if recover() != nil {
			err = &TransportError{Reason: "transport panic"}
		}
	}()
	return p.transport.Send(ctx, event)
}

// deliver 以相同事件执行有限重试，取消和永久错误均停止；不创建逐次逃逸 goroutine。
func (p *Publisher) deliver(parent context.Context, event *Event) bool {
	ctx, cancel := context.WithCancel(parent)
	stop := context.AfterFunc(p.lifecycle, cancel)
	defer stop()
	defer cancel()
	for attempt := 0; attempt < p.options.Attempts; attempt++ {
		if ctx.Err() != nil || p.lifecycle.Err() != nil {
			break
		}
		if attempt > 0 {
			p.update(func(m *Metrics) { m.Retried++ })
		}
		callCtx, end := context.WithTimeout(ctx, p.options.AttemptTimeout)
		receipt, err := p.call(callCtx, event)
		timedOut := callCtx.Err() != nil
		end()
		if err == nil && validReceipt(receipt) {
			p.update(func(m *Metrics) { m.Delivered++ })
			return true
		}
		var failure *TransportError
		retry := (errors.As(err, &failure) && failure.Retryable) || timedOut
		if !retry || attempt+1 == p.options.Attempts || ctx.Err() != nil {
			break
		}
		delay := p.options.Backoff * time.Duration(1<<attempt)
		if delay > 2*time.Second {
			delay = 2 * time.Second
		}
		delay = time.Duration(float64(delay) * (0.5 + rand.Float64()*0.5))
		timer := time.NewTimer(delay)
		select {
		case <-timer.C:
		case <-ctx.Done():
			timer.Stop()
		}
	}
	p.update(func(m *Metrics) { m.Failed++ })
	return false
}

// callBatch 捕获自定义批量通道 panic，不创建逐调用 goroutine；实现必须响应 context。
func (p *Publisher) callBatch(ctx context.Context, transport BatchEvidenceTransport, events []*Event) (response *BatchResponse, err error) {
	defer func() {
		if recover() != nil {
			err = &TransportError{Reason: "batch transport panic"}
		}
	}()
	return transport.SendBatch(ctx, events)
}

// deliverBatch 批次部分成功立即返回前缀；暂时网络失败有限重试，原始 ID/时间不变。
func (p *Publisher) deliverBatch(events []*Event) int {
	transport, ok := p.transport.(BatchEvidenceTransport)
	if !ok {
		count := 0
		for _, event := range events {
			if !p.deliver(p.lifecycle, event) {
				break
			}
			count++
		}
		return count
	}
	count := 0
	for attempt := 0; attempt < p.options.Attempts; attempt++ {
		if p.lifecycle.Err() != nil {
			break
		}
		ctx, cancel := context.WithTimeout(p.lifecycle, p.options.AttemptTimeout)
		response, err := p.callBatch(ctx, transport, events)
		timedOut := ctx.Err() != nil
		cancel()
		if err == nil {
			count, err = confirmedPrefix(events, response)
		}
		if err == nil {
			break
		}
		var failure *TransportError
		if (!errors.As(err, &failure) || !failure.Retryable) && !timedOut {
			break
		}
		if attempt+1 < p.options.Attempts {
			delay := p.options.Backoff * time.Duration(1<<attempt)
			if delay > 2*time.Second {
				delay = 2 * time.Second
			}
			timer := time.NewTimer(delay)
			select {
			case <-timer.C:
			case <-p.lifecycle.Done():
				timer.Stop()
			}
			p.update(func(m *Metrics) { m.Retried++ })
		}
	}
	p.update(func(m *Metrics) { m.Delivered += uint64(count); m.Failed += uint64(len(events) - count) })
	return count
}

// worker 在关闭后排空通道；生命周期超时后对未开始事件计数并丢弃。
func (p *Publisher) worker() {
	for event := range p.queue {
		if p.lifecycle.Err() != nil {
			p.update(func(m *Metrics) { m.ShutdownDropped++; m.Failed++ })
		} else {
			p.deliver(p.lifecycle, event)
		}
		p.complete()
	}
}

// Flush 等待已接受事件处理结束；true 不表示所有发送成功，应结合 Failed/Delivered。
// 新提交也会加入等待范围，持续提交的场景应传入带时限 context。
func (p *Publisher) Flush(ctx context.Context) bool {
	if ctx == nil {
		return false
	}
	for {
		p.mu.Lock()
		if p.pending == 0 {
			p.mu.Unlock()
			if p.file != nil {
				return p.file.flush(ctx)
			}
			return true
		}
		changed := p.changed
		p.mu.Unlock()
		select {
		case <-changed:
		case <-ctx.Done():
			return false
		}
	}
}

// Close 原子停止提交并有界排空；超时取消网络及重试，并移除尚未处理的队列数据。
// 自定义通道必须响应 context，SDK 不通过额外 goroutine 掩盖无法中止的实现。
func (p *Publisher) Close(ctx context.Context) bool {
	if ctx == nil {
		return false
	}
	p.mu.Lock()
	if !p.closed {
		p.closed = true
		close(p.queue)
		p.notify()
	}
	p.mu.Unlock()
	if p.file != nil {
		p.cancel()
		empty := p.file.close(ctx)
		p.mu.Lock()
		defer p.mu.Unlock()
		return empty && p.pending == 0
	}
	drained := p.Flush(ctx)
	p.cancel()
	if !drained {
		for {
			select {
			case _, ok := <-p.queue:
				if !ok {
					return false
				}
				p.update(func(m *Metrics) { m.ShutdownDropped++; m.Failed++ })
				p.complete()
			default:
				return false
			}
		}
	}
	return true
}
