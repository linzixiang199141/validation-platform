package reconcile

import (
	"context"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"sync"
	"sync/atomic"
	"testing"
	"time"
)

// batchTransportFunc 为测试提供原生批量通道，单条入口不应被调用。
type batchTransportFunc func(context.Context, []*Event) (*BatchResponse, error)

func (f batchTransportFunc) Send(context.Context, *Event) (Receipt, error) {
	panic("native batch expected")
}
func (f batchTransportFunc) SendBatch(ctx context.Context, e []*Event) (*BatchResponse, error) {
	return f(ctx, e)
}

// batchReply 生成逐条回执，首条失败后为未尝试，允许同事件 ID 重复出现。
func batchReply(events []*Event, prefix int) *BatchResponse {
	r := new(BatchResponse)
	for i, e := range events {
		index, code := i, 0
		v, _ := e.Snapshot()
		item := BatchItem{Index: &index, EventID: v["eventId"].(string), ErrorCode: &code}
		if i < prefix {
			item.Receipt = &Receipt{"case", "ACCEPTED"}
		} else if i == prefix {
			code = 503
		} else {
			code = 424
		}
		r.Items = append(r.Items, item)
	}
	return r
}

// TestBatchPrefixRecovery 验证部分成功后只补传后缀，不删除未确认数据。
func TestBatchPrefixRecovery(t *testing.T) {
	o := fileOptions(t.TempDir())
	o.FileBuffer.SegmentRollInterval = time.Minute
	o.FileBuffer.CheckpointRecords = 1
	o.FileBuffer.RetryInterval = time.Hour
	p := publisherFor(t, transportFunc(offlineFile), o)
	for i := 0; i < 8; i++ {
		if !p.Publish(context.Background(), eventFor(t)) {
			t.Fatal("append")
		}
	}
	closeFile(p)
	var calls atomic.Int32
	p = publisherFor(t, batchTransportFunc(func(_ context.Context, e []*Event) (*BatchResponse, error) {
		calls.Add(1)
		return batchReply(e, 3), nil
	}), o)
	waitFile(t, func() bool { return p.Metrics().FileAcknowledged == 3 })
	if p.Metrics().FilePending != 5 || p.Metrics().FileRetainedFiles != 1 || calls.Load() != 1 {
		t.Fatal("incorrect prefix")
	}
	closeFile(p)
	var seen atomic.Int32
	p = publisherFor(t, transportFunc(func(context.Context, *Event) (Receipt, error) { seen.Add(1); return Receipt{"case", "DUPLICATE"}, nil }), o)
	ctx, cancel := context.WithTimeout(context.Background(), 2*time.Second)
	defer cancel()
	if !p.Flush(ctx) || seen.Load() != 5 {
		t.Fatal("did not resume prefix")
	}
}

// TestBatchReceiptValidation 缺失、错序、错误 ID 或失败后成功都不能被当作完整确认。
func TestBatchReceiptValidation(t *testing.T) {
	events := []*Event{eventFor(t), eventFor(t)}
	if count, err := confirmedPrefix(events, batchReply(events, 2)); err != nil || count != 2 {
		t.Fatal("valid receipt rejected")
	}
	changes := []func(*BatchResponse){
		func(r *BatchResponse) { r.Items = r.Items[:1] },
		func(r *BatchResponse) { r.Items[0].Index = nil },
		func(r *BatchResponse) { r.Items[1].EventID = "wrong" },
		func(r *BatchResponse) { r.Items[0].ErrorCode = nil },
		func(r *BatchResponse) { code := 503; r.Items[0].ErrorCode = &code; r.Items[0].Receipt = nil },
	}
	for _, change := range changes {
		r := batchReply(events, 2)
		change(r)
		if count, err := confirmedPrefix(events, r); err == nil || count != 0 {
			t.Fatal("invalid receipt confirmed")
		}
	}
}

// TestBatchHTTP 验证真实 HTTP 批量路径、认证、原始 JSON 与坏响应拒绝。
func TestBatchHTTP(t *testing.T) {
	events := []*Event{eventFor(t), eventFor(t)}
	var invalid atomic.Bool
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path != "/evidence/batch" || r.Header.Get("Authorization") != "Bearer batch-test-token-123" {
			t.Error("wrong endpoint/auth")
		}
		var request struct {
			Events []json.RawMessage `json:"events"`
		}
		if json.NewDecoder(r.Body).Decode(&request) != nil || len(request.Events) != 2 {
			t.Error("invalid request")
		}
		response := batchReply(events, 2)
		if invalid.Load() {
			response.Items = response.Items[:1]
		}
		_ = json.NewEncoder(w).Encode(response)
	}))
	defer server.Close()
	transport, err := NewHTTPTransport(server.URL, "batch-test-token-123", time.Second)
	if err != nil {
		t.Fatal(err)
	}
	defer transport.CloseIdleConnections()
	if _, err = transport.SendBatch(context.Background(), events); err != nil {
		t.Fatal(err)
	}
	invalid.Store(true)
	if _, err = transport.SendBatch(context.Background(), events); err == nil {
		t.Fatal("missing tail accepted")
	}
}

// TestBatchParallelLimit 按场景文件并行，同一文件只有一个在途批次，批次条数受配置限制。
func TestBatchParallelLimit(t *testing.T) {
	o := fileOptions(t.TempDir())
	o.FileBuffer.SegmentRollInterval = time.Minute
	o.FileBuffer.BatchMaxRecords = 2
	p := publisherFor(t, transportFunc(offlineFile), o)
	for i := 0; i < 12; i++ {
		raw, _ := eventFor(t).Snapshot()
		raw["sceneId"] = []string{"one", "two", "three"}[i%3]
		body, _ := json.Marshal(raw)
		if !p.Publish(context.Background(), &Event{body: body}) {
			t.Fatal("append")
		}
	}
	closeFile(p)
	var mu sync.Mutex
	active := map[string]bool{}
	peak := 0
	overlap := false
	batches := 0
	entered := make(chan struct{}, 1)
	release := make(chan struct{})
	p = publisherFor(t, batchTransportFunc(func(_ context.Context, events []*Event) (*BatchResponse, error) {
		raw, _ := events[0].Snapshot()
		scene := raw["sceneId"].(string)
		mu.Lock()
		if active[scene] {
			overlap = true
		}
		active[scene] = true
		if len(active) > peak {
			peak = len(active)
		}
		if len(active) == 2 {
			select {
			case entered <- struct{}{}:
			default:
			}
		}
		batches++
		if len(events) > 2 {
			t.Error("batch cap")
		}
		mu.Unlock()
		<-release
		mu.Lock()
		delete(active, scene)
		mu.Unlock()
		return batchReply(events, len(events)), nil
	}), o)
	select {
	case <-entered:
	case <-time.After(time.Second):
		close(release)
		t.Fatal("not parallel")
	}
	close(release)
	ctx, cancel := context.WithTimeout(context.Background(), 2*time.Second)
	defer cancel()
	if !p.Flush(ctx) {
		t.Fatal("drain failed")
	}
	mu.Lock()
	defer mu.Unlock()
	if overlap || peak != 2 || batches != 6 {
		t.Fatalf("overlap=%v peak=%d batches=%d", overlap, peak, batches)
	}
}
