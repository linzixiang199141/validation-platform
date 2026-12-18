package reconcile

import (
	"context"
	"crypto/hmac"
	"crypto/sha256"
	"encoding/base64"
	"encoding/json"
	"errors"
	"io"
	"io.reconcile/validation-sdk-go/internal/jsonvalue"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"reflect"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"
)

// transportFunc 将测试闭包适配为传输接口，生产通道仍由真实 HTTP 测试覆盖。
type transportFunc func(context.Context, *Event) (Receipt, error)

func (f transportFunc) Send(c context.Context, e *Event) (Receipt, error) { return f(c, e) }

// eventFor 固定观测身份与时间，所有重试必须保留它们。
func eventFor(t *testing.T) *Event {
	t.Helper()
	e, err := NewEvent(Evidence{EventID: "go-event", AppID: "trade-source", SceneID: "LIMIT_CHECK", PlanID: "plan", RunID: "run", Side: "CANDIDATE", MatchKey: "request-1", ObservedAt: 1796810400000, Result: map[string]any{"pass": true}})
	if err != nil {
		t.Fatal(err)
	}
	return e
}

// publisherFor 注册清理，测试失败也不遗留 worker。
func publisherFor(t *testing.T, tr EvidenceTransport, o DeliveryOptions) *Publisher {
	t.Helper()
	p, e := NewPublisher(tr, o)
	if e != nil {
		t.Fatal(e)
	}
	t.Cleanup(func() {
		ctx, cancel := context.WithTimeout(context.Background(), time.Second)
		defer cancel()
		p.Close(ctx)
	})
	return p
}

// bindingFor 与平台配置共用同一个采集根形态。
func bindingFor() Binding {
	return Binding{BindingID: "limit", AppID: "trade-source", SceneID: "LIMIT_CHECK", PlanID: "plan", RunID: "run", Side: "CANDIDATE", CorrelationMode: "RULE", KeyPaths: map[string]string{"operation": "/args/0/requestId"}}
}

// okTransport 不保存可变引用，用于采集和并发测试。
func okTransport(context.Context, *Event) (Receipt, error) { return Receipt{"case", "ACCEPTED"}, nil }

// await 给并发测试显式截止时间，失败不无限阻塞。
func await(t *testing.T, ch <-chan struct{}) {
	t.Helper()
	select {
	case <-ch:
	case <-time.After(2 * time.Second):
		t.Fatal("channel wait timeout")
	}
}

func TestSharedConformance(t *testing.T) {
	raw, e := os.ReadFile("../validation-contract/src/main/resources/reconcile-contract/conformance-vectors.json")
	if e != nil {
		t.Fatal(e)
	}
	var vectors struct {
		Keys []struct {
			Name                    string
			Snapshot                any
			KeyPaths, KeyTransforms map[string]string
			ExpectedKey             string
			Sampling                struct {
				AppID, SceneID string
				Rate           float64
				Expected       bool
			}
		}
		Signature struct{ Principal, Secret, Body, Expected string }
	}
	d := json.NewDecoder(strings.NewReader(string(raw)))
	d.UseNumber()
	if e = d.Decode(&vectors); e != nil {
		t.Fatal(e)
	}
	for _, v := range vectors.Keys {
		t.Run(v.Name, func(t *testing.T) {
			key, e := RuleKey(v.Snapshot, v.KeyPaths, v.KeyTransforms)
			if e != nil || key != v.ExpectedKey {
				t.Fatalf("key=%s error=%v", key, e)
			}
			hit, e := Sampled(v.Sampling.AppID, v.Sampling.SceneID, key, v.Sampling.Rate)
			if e != nil || hit != v.Sampling.Expected {
				t.Fatal("sampling mismatch", e)
			}
		})
	}
	v := vectors.Signature
	mac := hmac.New(sha256.New, []byte(v.Secret))
	mac.Write([]byte(v.Principal + "\n" + v.Body))
	if base64.StdEncoding.EncodeToString(mac.Sum(nil)) != v.Expected {
		t.Fatal("signature vector mismatch")
	}
}
func TestPreciseKeys(t *testing.T) {
	for _, pair := range [][2]string{{"001.2300", "1.23"}, {"-0.000", "0"}, {"1e-7", "0.0000001"}, {"1E+7", "10000000"}, {"123456789012345678901234567890.00100", "123456789012345678901234567890.001"}} {
		a, e := RuleKey(map[string]any{"v": pair[0]}, map[string]string{"v": "/v"}, map[string]string{"v": "DECIMAL"})
		if e != nil {
			t.Fatal(e)
		}
		b, e := RuleKey(map[string]any{"v": pair[1]}, map[string]string{"v": "/v"}, map[string]string{"v": "DECIMAL"})
		if e != nil || a != b {
			t.Fatal(pair, e)
		}
	}
	for _, v := range []any{nil, "", 1.25, float64(1), []any{}, map[string]any{}, json.Number("1.0")} {
		if _, e := RuleKey(map[string]any{"v": v}, map[string]string{"v": "/v"}, nil); e == nil {
			t.Fatalf("ambiguous key accepted: %T", v)
		}
	}
	raw, e := DecodeSnapshot([]byte(`{"v":9007199254740993}`))
	if e != nil {
		t.Fatal(e)
	}
	a, e := RuleKey(raw, map[string]string{"v": "/v"}, nil)
	b, _ := RuleKey(map[string]any{"v": int64(9007199254740993)}, map[string]string{"v": "/v"}, nil)
	if e != nil || a != b {
		t.Fatal("large integer precision lost")
	}
}
func TestStrictSnapshots(t *testing.T) {
	for _, raw := range []string{`{"a":1,"a":2}`, `NaN`, `{} {}`, `"\ud800"`, `"\udc00"`, `"\ud800a"`, string([]byte{'"', 255, '"'})} {
		if _, e := DecodeSnapshot([]byte(raw)); e == nil {
			t.Fatalf("invalid JSON accepted: %q", raw)
		}
	}
	for _, s := range []string{"<>&\u2028中文😀\n\x0b", `\u000a`, "\"\\"} {
		raw, e := jsonvalue.Encode(s)
		if e != nil {
			t.Fatal(e)
		}
		v, e := DecodeSnapshot(raw)
		if e != nil || v != s {
			t.Fatal("string changed", e)
		}
	}
	v, e := DecodeSnapshot([]byte(`"\ud83d\ude00"`))
	if e != nil || v != "😀" {
		t.Fatal("valid surrogate pair rejected")
	}
	cycle := map[string]any{}
	cycle["self"] = cycle
	for _, v := range []any{cycle, strings.Repeat("x", 1024*1024+1), make([]int, 10001), struct{ X int }{1}, json.Number("true")} {
		if _, e := jsonvalue.Encode(v); e == nil {
			t.Fatalf("unbounded/non-JSON input accepted: %T", v)
		}
	}
}
func TestNestedPointer(t *testing.T) {
	root, _ := DecodeSnapshot([]byte(`{"a/b":{"~x":[{"v":"ok"}]}}`))
	v, e := jsonvalue.Pointer(root, "/a~1b/~0x/0/v")
	if e != nil || v != "ok" {
		t.Fatal(v, e)
	}
	for _, path := range []string{"/a~1b/~0x/01/v", "/a~3b", "/missing"} {
		if _, e = jsonvalue.Pointer(root, path); e == nil {
			t.Fatal("invalid pointer accepted")
		}
	}
}
func TestFrozenEventAndValidation(t *testing.T) {
	result := map[string]any{"pass": true}
	e, err := NewEvent(Evidence{AppID: "app", SceneID: "scene", PlanID: "plan", RunID: "run", Side: "CANDIDATE", MatchKey: "k", Result: result})
	if err != nil {
		t.Fatal(err)
	}
	original := string(e.Bytes())
	result["pass"] = false
	raw := e.Bytes()
	raw[0] = '!'
	snapshot, _ := e.Snapshot()
	snapshot["result"] = false
	if string(e.Bytes()) != original {
		t.Fatal("mutable event")
	}
	raw, err = json.Marshal(e)
	if err != nil || !json.Valid(raw) {
		t.Fatal("MarshalJSON failed")
	}
	if _, err = NewEvent(Evidence{}); err == nil {
		t.Fatal("invalid identifiers accepted")
	}
	if validKey(strings.Repeat("😀", 257)) {
		t.Fatal("UTF16 length not enforced")
	}
}
func TestCollectorAndConfigIsolation(t *testing.T) {
	var captured *Event
	p := publisherFor(t, transportFunc(func(_ context.Context, e *Event) (Receipt, error) {
		captured = e
		return Receipt{"case", "ACCEPTED"}, nil
	}), DeliveryOptions{Mode: Sync})
	b := bindingFor()
	c, err := NewCollector([]Binding{b}, p)
	if err != nil {
		t.Fatal(err)
	}
	b.KeyPaths["operation"] = "/missing"
	o := Observation{Args: []any{map[string]any{"requestId": "r"}}, Result: map[string]any{"pass": true}, Context: map[string]any{"usedCount": 2}, Error: errors.New("sensitive value")}
	if !c.Capture(context.Background(), "limit", o) {
		t.Fatal("capture failed")
	}
	if strings.Contains(string(captured.Bytes()), "sensitive value") {
		t.Fatal("error text leaked")
	}
	if c.Capture(context.Background(), "missing", o) || c.Capture(context.Background(), "limit", Observation{}) {
		t.Fatal("bad capture accepted")
	}
	if p.Metrics().CaptureFailed != 2 {
		t.Fatal(p.Metrics())
	}
	ctx, cancel := context.WithCancel(context.Background())
	cancel()
	if c.Capture(ctx, "limit", o) {
		t.Fatal("canceled capture accepted")
	}
}
func TestContextAndSampling(t *testing.T) {
	p := publisherFor(t, transportFunc(okTransport), DeliveryOptions{Mode: Sync})
	b := bindingFor()
	b.CorrelationMode = "CONTEXT"
	c, _ := NewCollector([]Binding{b}, p)
	outer, e := WithCorrelation(context.Background(), "LIMIT_CHECK", "outer")
	if e != nil {
		t.Fatal(e)
	}
	inner, _ := WithCorrelation(outer, "LIMIT_CHECK", "inner")
	for _, item := range []struct {
		ctx context.Context
		key string
	}{{outer, "outer"}, {inner, "inner"}} {
		ev, e := c.Prepare(item.ctx, "limit", Observation{Result: true})
		if e != nil {
			t.Fatal(e)
		}
		m, _ := ev.Snapshot()
		if m["matchKey"] != item.key {
			t.Fatal("context changed")
		}
	}
	done := make(chan struct{})
	go func() {
		defer close(done)
		if !c.Capture(inner, "limit", Observation{Result: true}) {
			t.Error("explicit goroutine context failed")
		}
	}()
	await(t, done)
	wrong, _ := WithCorrelation(context.Background(), "OTHER", "key")
	if _, e = c.Prepare(wrong, "limit", Observation{}); e == nil {
		t.Fatal("scene mismatch accepted")
	}
	zero := 0.0
	b.SampleRate = &zero
	c, _ = NewCollector([]Binding{b}, p)
	if !c.Capture(context.Background(), "limit", Observation{}) || p.Metrics().SampledOut != 1 {
		t.Fatal("zero sampling")
	}
}
func TestStableObservedTimeAndFloatRejection(t *testing.T) {
	p := publisherFor(t, transportFunc(okTransport), DeliveryOptions{Mode: Sync})
	b := bindingFor()
	path := "/context/time"
	b.ObservedAtPath = &path
	b.KeyTransforms = map[string]string{"operation": "DECIMAL"}
	c, _ := NewCollector([]Binding{b}, p)
	for _, key := range []any{float64(1), "1.0"} {
		e, err := c.Prepare(context.Background(), "limit", Observation{Args: []any{map[string]any{"requestId": key}}, Context: map[string]any{"time": int64(123)}, Result: true})
		if _, ok := key.(float64); ok {
			if err == nil {
				t.Fatal("float key accepted")
			}
		} else {
			if err != nil {
				t.Fatal(err)
			}
			m, _ := e.Snapshot()
			if m["observedAt"] != json.Number("123") {
				t.Fatal(m)
			}
		}
	}
}
func TestPublishedConfigMatchesJava(t *testing.T) {
	p := publisherFor(t, transportFunc(okTransport), DeliveryOptions{Mode: Sync})
	c, e := LoadCollector("docs/examples/reconcile-go.json", p)
	if e != nil {
		t.Fatal(e)
	}
	raw, e := os.ReadFile("../docs/examples/limit-onboarding/reconcile-baseline.json")
	if e != nil {
		t.Fatal(e)
	}
	var data struct{ Bindings []Binding }
	if e = json.Unmarshal(raw, &data); e != nil {
		t.Fatal(e)
	}
	java := data.Bindings[0]
	goBinding := c.bindings["limit-candidate"]
	if java.AppID != goBinding.AppID || java.SceneID != goBinding.SceneID || java.PlanID != goBinding.PlanID || java.RunID != goBinding.RunID || java.Stage != goBinding.Stage {
		t.Fatal("sample scope mismatch")
	}
	left, _ := RuleKey(map[string]any{"args": []any{map[string]any{"requestId": "r", "limitRuleId": "daily"}}}, java.KeyPaths, java.KeyTransforms)
	event, e := c.Prepare(context.Background(), "limit-candidate", Observation{Args: []any{map[string]any{"bizRequestNo": "r", "ruleCode": "daily"}}, Result: true})
	if e != nil {
		t.Fatal(e)
	}
	m, _ := event.Snapshot()
	if m["matchKey"] != left {
		t.Fatal("sample key mismatch")
	}
}
func TestBadConfigRejected(t *testing.T) {
	p := publisherFor(t, transportFunc(okTransport), DeliveryOptions{Mode: Sync})
	for _, raw := range []string{`{"bindings":[],"methods":{"x":{}}}`, `{"bindings":[],"bindings":[]}`, `{"bindings":[{"unknown":true}]}`, `{"bindings":null}`} {
		path := filepath.Join(t.TempDir(), "reconcile.json")
		os.WriteFile(path, []byte(raw), 0600)
		if _, e := LoadCollector(path, p); e == nil {
			t.Fatal("invalid config accepted")
		}
	}
	b := bindingFor()
	b.KeyTransforms = map[string]string{"other": "STRING"}
	if _, e := NewCollector([]Binding{b}, p); e == nil {
		t.Fatal("invalid transform accepted")
	}
	b = bindingFor()
	if _, e := NewCollector([]Binding{b, b}, p); e == nil {
		t.Fatal("duplicate binding accepted")
	}
}
func TestHTTPRetryIdenticalBody(t *testing.T) {
	var bodies [][]byte
	var mu sync.Mutex
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if r.URL.Path != "/evidence" || r.Header.Get("Authorization") != "Bearer application-test-token" {
			t.Error("request contract")
		}
		raw, _ := io.ReadAll(r.Body)
		mu.Lock()
		bodies = append(bodies, raw)
		n := len(bodies)
		mu.Unlock()
		if n == 1 {
			w.WriteHeader(503)
		} else if n == 2 {
			w.WriteHeader(429)
		} else {
			io.WriteString(w, `{"id":"case","status":"ACCEPTED"}`)
		}
	}))
	defer server.Close()
	transport, e := NewHTTPTransport(server.URL, "application-test-token", time.Second)
	if e != nil {
		t.Fatal(e)
	}
	defer transport.CloseIdleConnections()
	p := publisherFor(t, transport, DeliveryOptions{Mode: Sync, Attempts: 3})
	if !p.Publish(context.Background(), eventFor(t)) {
		t.Fatal("retry failed")
	}
	if p.Metrics().Retried != 2 {
		t.Fatal(p.Metrics())
	}
	mu.Lock()
	defer mu.Unlock()
	if len(bodies) != 3 || !reflect.DeepEqual(bodies[0], bodies[1]) || !reflect.DeepEqual(bodies[1], bodies[2]) {
		t.Fatal("retry mutated evidence")
	}
}
func TestHTTPPermanentErrorsAndRedirect(t *testing.T) {
	for _, status := range []int{401, 403, 404, 409, 413, 422, 302} {
		t.Run(http.StatusText(status), func(t *testing.T) {
			var calls atomic.Int32
			server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
				calls.Add(1)
				w.Header().Set("Location", "/other")
				w.WriteHeader(status)
			}))
			defer server.Close()
			tr, _ := NewHTTPTransport(server.URL, "application-test-token", time.Second)
			defer tr.CloseIdleConnections()
			p := publisherFor(t, tr, DeliveryOptions{Mode: Sync})
			if p.Publish(context.Background(), eventFor(t)) || calls.Load() != 1 || p.Metrics().Retried != 0 {
				t.Fatal("permanent error retried or redirected")
			}
		})
	}
}
func TestHTTPReceiptAndTimeout(t *testing.T) {
	for _, body := range []string{`{"id":"case","status":"PASS"}`, `{"id":"case","status":"ACCEPTED","status":"DUPLICATE"}`, `null`, strings.Repeat("x", 1024*1024+1)} {
		server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) { io.WriteString(w, body) }))
		tr, _ := NewHTTPTransport(server.URL, "application-test-token", time.Second)
		_, e := tr.Send(context.Background(), eventFor(t))
		tr.CloseIdleConnections()
		server.Close()
		if e == nil {
			t.Fatal("invalid receipt accepted")
		}
	}
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) { io.Copy(io.Discard, r.Body); <-r.Context().Done() }))
	defer server.Close()
	tr, _ := NewHTTPTransport(server.URL, "application-test-token", 20*time.Millisecond)
	defer tr.CloseIdleConnections()
	start := time.Now()
	_, e := tr.Send(context.Background(), eventFor(t))
	var failure *TransportError
	if !errors.As(e, &failure) || !failure.Retryable || time.Since(start) > time.Second {
		t.Fatal("HTTP timeout not enforced", e)
	}
}
func TestOverflowPolicies(t *testing.T) {
	for _, policy := range []OverflowPolicy{DropAndCount, CallerRuns} {
		t.Run(string(policy), func(t *testing.T) {
			started, release := make(chan struct{}), make(chan struct{})
			var calls atomic.Int32
			tr := transportFunc(func(ctx context.Context, _ *Event) (Receipt, error) {
				if calls.Add(1) == 1 {
					close(started)
					select {
					case <-release:
					case <-ctx.Done():
						return Receipt{}, ctx.Err()
					}
				}
				return Receipt{"case", "ACCEPTED"}, nil
			})
			p := publisherFor(t, tr, DeliveryOptions{Workers: 1, Capacity: 1, Overflow: policy})
			defer close(release)
			event := eventFor(t)
			if !p.Publish(context.Background(), event) {
				t.Fatal("initial")
			}
			await(t, started)
			if !p.Publish(context.Background(), event) {
				t.Fatal("queued")
			}
			accepted := p.Publish(context.Background(), event)
			if policy == DropAndCount && (accepted || p.Metrics().Dropped != 1) {
				t.Fatal("drop policy")
			}
			if policy == CallerRuns && (!accepted || p.Metrics().CallerRuns != 1) {
				t.Fatal("caller runs policy")
			}
		})
	}
}
func TestAsyncRequestCancellationDetached(t *testing.T) {
	started, release := make(chan struct{}), make(chan struct{})
	p := publisherFor(t, transportFunc(func(ctx context.Context, _ *Event) (Receipt, error) {
		close(started)
		select {
		case <-release:
			return Receipt{"case", "ACCEPTED"}, nil
		case <-ctx.Done():
			return Receipt{}, ctx.Err()
		}
	}), DeliveryOptions{Workers: 1})
	ctx, cancel := context.WithCancel(context.Background())
	if !p.Publish(ctx, eventFor(t)) {
		t.Fatal("publish")
	}
	await(t, started)
	cancel()
	close(release)
	deadline, end := context.WithTimeout(context.Background(), time.Second)
	defer end()
	if !p.Flush(deadline) || p.Metrics().Delivered != 1 {
		t.Fatal("business cancellation discarded queued event")
	}
}
func TestCloseCancelsAndCounts(t *testing.T) {
	started := make(chan struct{})
	p := publisherFor(t, transportFunc(func(ctx context.Context, _ *Event) (Receipt, error) {
		close(started)
		<-ctx.Done()
		return Receipt{}, ctx.Err()
	}), DeliveryOptions{Workers: 1, Capacity: 2, AttemptTimeout: time.Minute})
	event := eventFor(t)
	p.Publish(context.Background(), event)
	await(t, started)
	p.Publish(context.Background(), event)
	p.Publish(context.Background(), event)
	deadline, cancel := context.WithTimeout(context.Background(), 20*time.Millisecond)
	defer cancel()
	if p.Close(deadline) {
		t.Fatal("expected close deadline")
	}
	finish, end := context.WithTimeout(context.Background(), time.Second)
	defer end()
	if !p.Flush(finish) {
		t.Fatal("inflight not canceled")
	}
	m := p.Metrics()
	if m.ShutdownDropped != 2 || m.Failed != 3 {
		t.Fatal(m)
	}
	if p.Publish(context.Background(), event) || p.Metrics().ClosedRejected != 1 {
		t.Fatal("closed publisher accepted")
	}
}
func TestConcurrentPublishClose(t *testing.T) {
	p := publisherFor(t, transportFunc(okTransport), DeliveryOptions{Workers: 4, Capacity: 8, Overflow: CallerRuns})
	e := eventFor(t)
	var wg sync.WaitGroup
	for i := 0; i < 16; i++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			for n := 0; n < 100; n++ {
				p.Publish(context.Background(), e)
			}
		}()
	}
	deadline, cancel := context.WithTimeout(context.Background(), 2*time.Second)
	defer cancel()
	p.Close(deadline)
	wg.Wait()
	if !p.Flush(deadline) {
		t.Fatal("pending leaked")
	}
	m := p.Metrics()
	if m.Delivered+m.Failed != 1600 {
		t.Fatal(m)
	}
}
func TestTransportPanicAndUnknownReceiptIsolated(t *testing.T) {
	for _, tr := range []transportFunc{func(context.Context, *Event) (Receipt, error) { panic("sensitive") }, func(context.Context, *Event) (Receipt, error) { return Receipt{"case", "UNKNOWN"}, nil }} {
		p := publisherFor(t, tr, DeliveryOptions{Mode: Sync})
		if p.Publish(context.Background(), eventFor(t)) || p.Metrics().Failed != 1 {
			t.Fatal("invalid transport escaped")
		}
	}
}
func TestBadOptions(t *testing.T) {
	for _, o := range []DeliveryOptions{{Capacity: -1}, {Workers: 65}, {Attempts: 11}, {Mode: "UNKNOWN"}, {Overflow: "UNKNOWN"}, {AttemptTimeout: -1}} {
		if _, e := NewPublisher(transportFunc(okTransport), o); e == nil {
			t.Fatal("bad options accepted")
		}
	}
	for _, base := range []string{"ftp://localhost", "http://user:pass@localhost", "http://localhost?token=x"} {
		if _, e := NewHTTPTransport(base, "application-test-token", time.Second); e == nil {
			t.Fatal("bad URL accepted")
		}
	}
}
