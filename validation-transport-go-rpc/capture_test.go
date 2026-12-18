package evidencerpc

import (
	"context"
	"errors"
	"google.golang.org/grpc"
	"google.golang.org/grpc/codes"
	"google.golang.org/grpc/credentials/insecure"
	"google.golang.org/grpc/health"
	healthpb "google.golang.org/grpc/health/grpc_health_v1"
	"google.golang.org/grpc/status"
	"google.golang.org/grpc/test/bufconn"
	reconcile "io.reconcile/validation-sdk-go"
	"net"
	"os"
	"path/filepath"
	"sync"
	"testing"
	"time"
)

// captureTransport 保护 gRPC handler 与测试线程之间的事件计数。
type captureTransport struct {
	mu    sync.Mutex
	count int
}

func (t *captureTransport) Send(_ context.Context, e *reconcile.Event) (reconcile.Receipt, error) {
	t.mu.Lock()
	defer t.mu.Unlock()
	t.count++
	return reconcile.Receipt{ID: "case", Status: "ACCEPTED"}, nil
}
func TestRealUnaryCapture(t *testing.T) {
	path := filepath.Join(t.TempDir(), "reconcile.json")
	os.WriteFile(path, []byte(`{"bindings":[{"bindingId":"limit","appId":"trade","sceneId":"limit","planId":"plan","side":"CANDIDATE","correlationMode":"RULE","keyPaths":{"operation":"/args/0/id"}}]}`), 0600)
	tr := &captureTransport{}
	o := reconcile.DefaultDeliveryOptions()
	o.Mode = reconcile.Sync
	c, e := reconcile.NewClient(path, tr, o)
	if e != nil {
		t.Fatal(e)
	}
	defer c.Close(context.Background())
	routes := map[string]CaptureRoute{"/grpc.health.v1.Health/Check": {Binding: "limit", Project: func(req, resp any) reconcile.Observation {
		id := req.(*healthpb.HealthCheckRequest).Service
		if id == "bad-project" {
			panic("projection")
		}
		return reconcile.Observation{Args: []any{map[string]any{"id": id}}, Result: map[string]any{"status": int32(resp.(*healthpb.HealthCheckResponse).Status)}}
	}}}
	capture, e := UnaryCaptureInterceptor(c, routes)
	if e != nil {
		t.Fatal(e)
	}
	server := grpc.NewServer(grpc.UnaryInterceptor(capture))
	hs := health.NewServer()
	hs.SetServingStatus("r1", healthpb.HealthCheckResponse_SERVING)
	hs.SetServingStatus("bad-project", healthpb.HealthCheckResponse_SERVING)
	healthpb.RegisterHealthServer(server, hs)
	lis := bufconn.Listen(1024 * 1024)
	defer lis.Close()
	defer server.Stop()
	go server.Serve(lis)
	conn, e := grpc.NewClient("passthrough:///capture-test", grpc.WithContextDialer(func(context.Context, string) (net.Conn, error) { return lis.Dial() }), grpc.WithTransportCredentials(insecure.NewCredentials()))
	if e != nil {
		t.Fatal(e)
	}
	defer conn.Close()
	ctx, cancel := context.WithTimeout(context.Background(), 3*time.Second)
	defer cancel()
	hc := healthpb.NewHealthClient(conn)
	for _, service := range []string{"r1", "bad-project"} {
		result, e := hc.Check(ctx, &healthpb.HealthCheckRequest{Service: service})
		if e != nil || result.Status != healthpb.HealthCheckResponse_SERVING {
			t.Fatal("changed business result")
		}
	}
	if _, e := hc.Check(ctx, &healthpb.HealthCheckRequest{Service: "missing"}); status.Code(e) != codes.NotFound {
		t.Fatal("changed business error")
	}
	tr.mu.Lock()
	count := tr.count
	tr.mu.Unlock()
	if count != 1 || c.Metrics().CaptureFailed != 1 {
		t.Fatal("wrong capture count")
	}
	boom := errors.New("business")
	_, e = capture(ctx, nil, &grpc.UnaryServerInfo{FullMethod: "/grpc.health.v1.Health/Check"}, func(context.Context, any) (any, error) { return nil, boom })
	if e != boom {
		t.Fatal("error replaced")
	}
}
