package evidencerpc

import (
	"context"
	"encoding/base64"
	"encoding/json"
	"errors"
	"io"
	reconcile "io.reconcile/validation-sdk-go"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync"
	"testing"
	"time"
)

func fixtureInstance() ServiceInstance {
	return ServiceInstance{ID: "node1", Host: "127.0.0.1", Port: 9091, Protocol: "GRPC", Alias: "Reconcile.Evidence.Service"}
}

// TestRegistryHTTPContracts 对四种REST目录执行真实HTTP请求，验证认证和Java元数据。
func TestRegistryHTTPContracts(t *testing.T) {
	for _, kind := range []string{"CONSUL", "EUREKA", "ETCD", "NACOS"} {
		t.Run(kind, func(t *testing.T) {
			instance, _ := json.Marshal(fixtureInstance())
			directory := "default--DEFAULT_GROUP--reconcile-evidence--grpc"
			logins := 0
			server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
				w.Header().Set("Content-Type", "application/json")
				if strings.HasSuffix(r.URL.Path, "/v1/auth/login") {
					logins++
					r.ParseForm()
					if r.Form.Get("username") != "account" {
						t.Error("wrong login")
					}
					io.WriteString(w, `{"accessToken":"private-token","tokenTtl":60}`)
					return
				}
				var result any
				switch kind {
				case "CONSUL":
					if r.Header.Get("X-Consul-Token") != "registry-token" || r.URL.Query().Get("passing") != "true" {
						t.Error("wrong Consul request")
					}
					result = []any{map[string]any{"Service": map[string]any{"Meta": map[string]string{"reconcile": string(instance)}}}}
				case "EUREKA":
					u, p, ok := r.BasicAuth()
					if !ok || u != "account" || p != "password" {
						t.Error("wrong Eureka auth")
					}
					result = map[string]any{"application": map[string]any{"instance": map[string]any{"status": "UP", "metadata": map[string]string{"directory": directory, "reconcile": string(instance)}}}}
				case "ETCD":
					if r.Header.Get("Authorization") != "registry-token" {
						t.Error("wrong etcd auth")
					}
					var b map[string]string
					json.NewDecoder(r.Body).Decode(&b)
					if b["limit"] != "257" {
						t.Error("missing limit")
					}
					result = map[string]any{"kvs": []any{map[string]string{"key": base64.StdEncoding.EncodeToString([]byte("/reconcile/" + directory + "/node1")), "value": base64.StdEncoding.EncodeToString(instance)}}}
				case "NACOS":
					q := r.URL.Query()
					if q.Get("serviceName") != "reconcile-evidence--grpc" || q.Get("accessToken") != "private-token" {
						t.Error("wrong Nacos query")
					}
					result = map[string]any{"hosts": []any{map[string]any{"healthy": true, "enabled": true, "metadata": map[string]string{"reconcile": string(instance)}}, map[string]any{"healthy": false, "enabled": true, "metadata": map[string]string{"reconcile": string(instance)}}}}
				}
				json.NewEncoder(w).Encode(result)
			}))
			defer server.Close()
			d := DiscoveryOptions{Type: kind, ServerAddress: server.URL}
			if kind == "CONSUL" || kind == "ETCD" {
				d.Token = "registry-token"
			} else {
				d.Username = "account"
				d.Password = "password"
			}
			d, e := d.normalized()
			if e != nil {
				t.Fatal(e)
			}
			r := newHTTPRegistry(d, "GRPC")
			defer r.Close()
			for i := 0; i < 2; i++ {
				found, e := r.Discover(context.Background())
				if e != nil || len(found) != 1 || found[0] != fixtureInstance() {
					t.Fatalf("%v %v", found, e)
				}
			}
			if kind == "NACOS" && logins != 1 {
				t.Fatal("token not cached")
			}
		})
	}
}

// controlledRegistry 在测试中由互斥锁保护，支持真实-race验证。
type controlledRegistry struct {
	mu    sync.Mutex
	rows  []ServiceInstance
	err   bool
	calls int
}

func (r *controlledRegistry) Discover(context.Context) ([]ServiceInstance, error) {
	r.mu.Lock()
	defer r.mu.Unlock()
	r.calls++
	if r.err {
		return nil, errors.New("private")
	}
	return append([]ServiceInstance(nil), r.rows...), nil
}
func (r *controlledRegistry) Close() error { return nil }
func (r *controlledRegistry) set(rows []ServiceInstance, fail bool) {
	r.mu.Lock()
	defer r.mu.Unlock()
	r.rows = rows
	r.err = fail
}

// controlledTransport 用通道阻塞一个在途请求，验证摘除不会提前关闭。
type controlledTransport struct {
	mu      sync.Mutex
	closed  bool
	port    int
	entered chan struct{}
	release chan struct{}
}

func (c *controlledTransport) Send(context.Context, *reconcile.Event) (reconcile.Receipt, error) {
	c.mu.Lock()
	entered, release := c.entered, c.release
	c.mu.Unlock()
	if entered != nil {
		close(entered)
		<-release
	}
	c.mu.Lock()
	defer c.mu.Unlock()
	if c.closed {
		return reconcile.Receipt{}, errors.New("closed while active")
	}
	return reconcile.Receipt{ID: "case", Status: "ACCEPTED"}, nil
}
func (c *controlledTransport) Close() error { c.mu.Lock(); c.closed = true; c.mu.Unlock(); return nil }
func TestRegistryRotationRetirementAndExpiry(t *testing.T) {
	source := &controlledRegistry{rows: []ServiceInstance{fixtureInstance()}}
	var clients []*controlledTransport
	factory := func(o Options) (Transport, error) {
		c := &controlledTransport{port: o.Port}
		clients = append(clients, c)
		return c, nil
	}
	d, _ := (DiscoveryOptions{Type: "CONSUL", ServerAddress: "http://localhost", Refresh: time.Minute, MaxStale: 30 * time.Millisecond}).normalized()
	tr, err := startRegistry("GRPC", Options{Plaintext: true}, d, source, factory)
	if err != nil {
		t.Fatal(err)
	}
	defer tr.Close()
	ctx := context.Background()
	if _, err = tr.Send(ctx, nil); err != nil {
		t.Fatal(err)
	}
	old := clients[0]
	old.mu.Lock()
	old.entered = make(chan struct{})
	old.release = make(chan struct{})
	old.mu.Unlock()
	finished := make(chan error, 1)
	go func() { _, err := tr.Send(ctx, nil); finished <- err }()
	<-old.entered
	next := fixtureInstance()
	next.Port = 9092
	source.set([]ServiceInstance{next}, false)
	if err = tr.Refresh(ctx); err != nil {
		t.Fatal(err)
	}
	old.mu.Lock()
	closed := old.closed
	old.mu.Unlock()
	if closed {
		t.Fatal("closed in-flight")
	}
	if _, err = tr.Send(ctx, nil); err != nil {
		t.Fatal(err)
	}
	close(old.release)
	if err = <-finished; err != nil {
		t.Fatal(err)
	}
	old.mu.Lock()
	closed = old.closed
	old.mu.Unlock()
	if !closed {
		t.Fatal("retired connection leaked")
	}
	source.set(nil, true)
	if err = tr.Refresh(ctx); err == nil {
		t.Fatal("expected registry failure")
	}
	if _, err = tr.Send(ctx, nil); err != nil {
		t.Fatal("stale window not honored")
	}
	time.Sleep(40 * time.Millisecond)
	_, err = tr.Send(ctx, nil)
	assertFailure(t, err, true)
	source.set(nil, false)
	if err = tr.Refresh(ctx); err != nil {
		t.Fatal(err)
	}
	_, err = tr.Send(ctx, nil)
	assertFailure(t, err, true)
	tr.Close()
	_, err = tr.Send(ctx, nil)
	assertFailure(t, err, false)
}
func TestRegistryRoundRobinAndFiltering(t *testing.T) {
	i := fixtureInstance()
	j := i
	j.ID = "node2"
	j.Port = 9092
	wrong := i
	wrong.ID = "wrong"
	wrong.Secure = true
	source := &controlledRegistry{rows: []ServiceInstance{i, j, wrong}}
	var ports []int
	d, _ := (DiscoveryOptions{Type: "CONSUL", ServerAddress: "http://localhost", Refresh: time.Minute}).normalized()
	tr, err := startRegistry("GRPC", Options{Plaintext: true}, d, source, func(o Options) (Transport, error) { ports = append(ports, o.Port); return &controlledTransport{}, nil })
	if err != nil {
		t.Fatal(err)
	}
	defer tr.Close()
	for n := 0; n < 4; n++ {
		if _, err = tr.Send(context.Background(), nil); err != nil {
			t.Fatal(err)
		}
	}
	if len(ports) != 2 || ports[0] != 9091 || ports[1] != 9092 || source.calls != 1 {
		t.Fatal("unexpected network or selection")
	}
	source.set(nil, true)
	_ = tr.Refresh(context.Background())
	_, err = tr.Send(context.Background(), nil)
	assertFailure(t, err, true)
}
func TestRegistryConfigurationValidation(t *testing.T) {
	for _, kind := range []string{"SOFA", "TARS", "UNKNOWN"} {
		if _, e := (DiscoveryOptions{Type: kind, ServerAddress: "http://localhost"}).normalized(); e == nil {
			t.Fatal("unsupported registry accepted")
		}
	}
	if _, e := (DiscoveryOptions{Type: "CONSUL", ServerAddress: "http://user:secret@localhost"}).normalized(); e == nil {
		t.Fatal("userinfo accepted")
	}
	for _, raw := range []string{`{"id":"x"}`, `{"id":"x","host":"0.0.0.0","port":1,"protocol":"GRPC","alias":"x","secure":false}`} {
		if _, e := parseInstance([]byte(raw)); e == nil {
			t.Fatal("invalid metadata accepted")
		}
	}
}
