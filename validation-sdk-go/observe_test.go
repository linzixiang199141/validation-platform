package reconcile

import (
	"context"
	"errors"
	"testing"
)

// TestObserve 保证调用一次、保持业务返回且隔离投影 panic。
func TestObserve(t *testing.T) {
	c, e := NewClient("docs/examples/reconcile-go.json", &clientTransport{}, DefaultDeliveryOptions())
	if e != nil {
		t.Fatal(e)
	}
	defer c.Close(context.Background())
	calls := 0
	v, e := Observe(context.Background(), c, "limit-candidate", func() (int, error) { calls++; return 42, nil }, func(v int) Observation { panic("projection failed") })
	if v != 42 || e != nil || calls != 1 || c.Metrics().CaptureFailed != 1 {
		t.Fatal("business changed or missing failure")
	}
	boom := errors.New("business")
	_, e = Observe(context.Background(), c, "limit-candidate", func() (int, error) { return 0, boom }, func(v int) Observation { t.Fatal("projected failed business"); return Observation{} })
	if e != boom {
		t.Fatal("business error changed")
	}
}
