package reconcile

import (
	"context"
	"errors"
	"sync"
	"sync/atomic"
	"testing"
	"time"
)

// clientTransport 验证门面生命周期，事件发送使用真实采集器和有界投递器。
type clientTransport struct {
	closed atomic.Int32
	sent   atomic.Int32
}

func (t *clientTransport) Send(_ context.Context, _ *Event) (Receipt, error) {
	if t.closed.Load() != 0 {
		return Receipt{}, errors.New("premature close")
	}
	t.sent.Add(1)
	return Receipt{ID: "case", Status: "ACCEPTED"}, nil
}
func (t *clientTransport) Close() error { t.closed.Add(1); return nil }

// TestClientOwnedAndBorrowed 保证自动装配仍正确采集、共享通道不被误关、关闭幂等。
func TestClientOwnedAndBorrowed(t *testing.T) {
	for _, owned := range []bool{false, true} {
		tr := &clientTransport{}
		constructor := NewClient
		var client *Client
		var err error
		if owned {
			client, err = NewOwnedClient("docs/examples/reconcile-go.json", tr, DefaultDeliveryOptions())
		} else {
			client, err = constructor("docs/examples/reconcile-go.json", tr, DefaultDeliveryOptions())
		}
		if err != nil {
			t.Fatal(err)
		}
		if !client.Capture(context.Background(), "limit-candidate", Observation{
			Args: []any{map[string]any{"bizRequestNo": "r1", "ruleCode": "daily"}}, Result: map[string]any{"pass": true},
		}) {
			t.Fatal("capture failed")
		}
		ctx, cancel := context.WithTimeout(context.Background(), time.Second)
		if err := client.Close(ctx); err != nil {
			t.Fatal(err)
		}
		cancel()
		var wg sync.WaitGroup
		for i := 0; i < 4; i++ {
			wg.Add(1)
			go func() { defer wg.Done(); _ = client.Close(context.Background()) }()
		}
		wg.Wait()
		if client.Capture(context.Background(), "limit-candidate", Observation{}) {
			t.Fatal("closed client accepted capture")
		}
		if client.Metrics().ClosedRejected != 1 {
			t.Fatal("missing closed rejection")
		}
		expected := int32(0)
		if owned {
			expected = 1
		}
		if tr.closed.Load() != expected || tr.sent.Load() != 1 || client.Metrics().Delivered != 1 {
			t.Fatal("lifecycle or receipt mismatch")
		}
	}
}

// TestClientConstructionFailureReleasesOwnedChannel 防止配置错误遗留网络连接或投递协程。
func TestClientConstructionFailureReleasesOwnedChannel(t *testing.T) {
	tr := &clientTransport{}
	if _, err := NewOwnedClient("missing-config.json", tr, DefaultDeliveryOptions()); err == nil {
		t.Fatal("expected config error")
	}
	if tr.closed.Load() != 1 {
		t.Fatal("owned channel leaked")
	}
	tr = &clientTransport{}
	if _, err := NewClient("missing-config.json", tr, DefaultDeliveryOptions()); err == nil {
		t.Fatal("expected config error")
	}
	if tr.closed.Load() != 0 {
		t.Fatal("borrowed channel closed")
	}
}

// TestClientBadCaptureIsolated 采集字段缺失应计数并返回 false，不影响业务执行。
func TestClientBadCaptureIsolated(t *testing.T) {
	client, err := NewClient("docs/examples/reconcile-go.json", &clientTransport{}, DefaultDeliveryOptions())
	if err != nil {
		t.Fatal(err)
	}
	defer client.Close(context.Background())
	if client.Capture(context.Background(), "limit-candidate", Observation{Args: []any{}, Result: true}) {
		t.Fatal("missing key accepted")
	}
	if client.Metrics().CaptureFailed != 1 {
		t.Fatal("missing failure metric")
	}
}
