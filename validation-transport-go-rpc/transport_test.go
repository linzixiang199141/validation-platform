package evidencerpc

import (
	"context"
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/hmac"
	"crypto/rand"
	"crypto/sha256"
	"crypto/tls"
	"crypto/x509"
	"crypto/x509/pkix"
	"encoding/base64"
	"encoding/json"
	"errors"
	"github.com/apache/thrift/lib/go/thrift"
	"google.golang.org/grpc"
	"google.golang.org/grpc/credentials"
	"google.golang.org/protobuf/types/known/wrapperspb"
	reconcile "io.reconcile/validation-sdk-go"
	"math/big"
	"net"
	"sync"
	"testing"
	"time"
)

const success = `{"code":200,"receipt":{"id":"case1","status":"ACCEPTED"}}`

// testEvent 包含 Unicode 与大整数，检查冻结正文不被重新序列化。
func testEvent(t *testing.T) *reconcile.Event {
	t.Helper()
	e, err := reconcile.NewEvent(reconcile.Evidence{AppID: "trade", SceneID: "limit", PlanID: "plan", RunID: "run", Side: "CANDIDATE", MatchKey: "订单1", Result: map[string]any{"count": int64(9007199254740993)}})
	if err != nil {
		t.Fatal(err)
	}
	return e
}

// options 为随机本机监听器构造固定身份，不使用真实凭据。
func options(addr net.Addr) Options {
	a := addr.(*net.TCPAddr)
	return Options{Host: "127.0.0.1", Port: a.Port, Principal: "trade", Secret: "rpc-unit-test-secret", Timeout: time.Second, Plaintext: true}
}

// assertFailure 验证统一错误分类，禁止错误触发永久重试。
func assertFailure(t *testing.T, err error, retry bool) {
	t.Helper()
	var e *reconcile.TransportError
	if !errors.As(err, &e) || e.Retryable != retry {
		t.Fatalf("unexpected failure: %#v", err)
	}
}
func TestSignedEnvelopeAndReply(t *testing.T) {
	o := Options{Principal: "trade", Secret: "rpc-unit-test-secret"}
	event := testEvent(t)
	raw, err := o.envelope(event)
	if err != nil {
		t.Fatal(err)
	}
	var v map[string]string
	if err = json.Unmarshal([]byte(raw), &v); err != nil {
		t.Fatal(err)
	}
	if v["body"] != string(event.Bytes()) {
		t.Fatal("body changed")
	}
	mac := hmac.New(sha256.New, []byte(o.Secret))
	mac.Write([]byte(o.Principal + "\n" + v["body"]))
	if v["signature"] != base64.StdEncoding.EncodeToString(mac.Sum(nil)) {
		t.Fatal("signature mismatch")
	}
	for _, code := range []int{400, 401, 403, 409, 413, 429, 500, 503} {
		b, _ := json.Marshal(map[string]any{"code": code})
		_, err = parseReply(string(b))
		assertFailure(t, err, code == 429 || code >= 500)
	}
	for _, raw := range []string{`{}`, `{"code":200,"code":200}`, `{"code":true}`, `{"code":200,"receipt":{"id":"x","status":"MATCH"}}`} {
		_, err = parseReply(raw)
		assertFailure(t, err, false)
	}
	if r, err := parseReply(success); err != nil || r.Status != "ACCEPTED" {
		t.Fatalf("%v %v", r, err)
	}
}
func TestUnsupportedConfiguration(t *testing.T) {
	o := Options{Host: "localhost", Port: 1, Principal: "trade", Secret: "rpc-unit-test-secret", Timeout: time.Second, Plaintext: true}
	for _, p := range []string{"DUBBO", "BRPC", "TARS", "SOFARPC"} {
		if _, err := New(p, o); err == nil {
			t.Fatal("unsupported accepted")
		}
	}
	o.DiscoveryMode = "NACOS"
	if _, err := New("GRPC", o); err == nil {
		t.Fatal("discovery accepted")
	}
	o.DiscoveryMode = ""
	o.TLSConfig = &tls.Config{InsecureSkipVerify: true}
	if _, err := New("GRPC", o); err == nil {
		t.Fatal("unsafe TLS accepted")
	}
}

// testService 为真实 gRPC 服务注册固定方法，用来验证取消和 TLS。
type testService interface{}

func grpcFixture(t *testing.T, handler func(context.Context, *wrapperspb.StringValue) (any, error), opts ...grpc.ServerOption) net.Addr {
	t.Helper()
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	server := grpc.NewServer(opts...)
	server.RegisterService(&grpc.ServiceDesc{ServiceName: "reconcile.v1.Evidence", HandlerType: (*testService)(nil), Methods: []grpc.MethodDesc{{MethodName: "Submit", Handler: func(_ any, ctx context.Context, dec func(any) error, _ grpc.UnaryServerInterceptor) (any, error) {
		req := new(wrapperspb.StringValue)
		if err := dec(req); err != nil {
			return nil, err
		}
		return handler(ctx, req)
	}}}}, struct{}{})
	go server.Serve(ln)
	t.Cleanup(func() { server.Stop(); ln.Close() })
	return ln.Addr()
}
func TestGRPCConcurrentCloseAndCancel(t *testing.T) {
	addr := grpcFixture(t, func(ctx context.Context, v *wrapperspb.StringValue) (any, error) {
		return wrapperspb.String(success), nil
	})
	tr, err := NewGRPCTransport(options(addr))
	if err != nil {
		t.Fatal(err)
	}
	defer tr.Close()
	event := testEvent(t)
	var wg sync.WaitGroup
	for i := 0; i < 12; i++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			if _, e := tr.Send(context.Background(), event); e != nil {
				t.Error(e)
			}
		}()
	}
	wg.Wait()
	ctx, cancel := context.WithCancel(context.Background())
	cancel()
	_, err = tr.Send(ctx, event)
	assertFailure(t, err, false)
	tr.Close()
	_, err = tr.Send(context.Background(), event)
	assertFailure(t, err, false)
}
func TestGRPCDeadline(t *testing.T) {
	addr := grpcFixture(t, func(ctx context.Context, v *wrapperspb.StringValue) (any, error) { <-ctx.Done(); return nil, ctx.Err() })
	o := options(addr)
	o.Timeout = 40 * time.Millisecond
	tr, _ := NewGRPCTransport(o)
	defer tr.Close()
	_, err := tr.Send(context.Background(), testEvent(t))
	assertFailure(t, err, true)
}

// certificates 生成只用于本次测试的 localhost 证书和独立根池。
func certificates(t *testing.T) (tls.Certificate, *x509.CertPool) {
	t.Helper()
	key, err := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	if err != nil {
		t.Fatal(err)
	}
	cert := &x509.Certificate{SerialNumber: big.NewInt(1), Subject: pkix.Name{CommonName: "localhost"}, NotBefore: time.Now().Add(-time.Minute), NotAfter: time.Now().Add(time.Hour), KeyUsage: x509.KeyUsageDigitalSignature | x509.KeyUsageCertSign, ExtKeyUsage: []x509.ExtKeyUsage{x509.ExtKeyUsageServerAuth}, IPAddresses: []net.IP{net.ParseIP("127.0.0.1")}, IsCA: true, BasicConstraintsValid: true}
	der, err := x509.CreateCertificate(rand.Reader, cert, cert, &key.PublicKey, key)
	if err != nil {
		t.Fatal(err)
	}
	parsed, err := x509.ParseCertificate(der)
	if err != nil {
		t.Fatal(err)
	}
	pool := x509.NewCertPool()
	pool.AddCert(parsed)
	return tls.Certificate{Certificate: [][]byte{der}, PrivateKey: key}, pool
}
func TestGRPCTLS(t *testing.T) {
	cert, pool := certificates(t)
	addr := grpcFixture(t, func(context.Context, *wrapperspb.StringValue) (any, error) { return wrapperspb.String(success), nil }, grpc.Creds(credentials.NewTLS(&tls.Config{Certificates: []tls.Certificate{cert}})))
	o := options(addr)
	o.Plaintext = false
	o.TLSConfig = &tls.Config{RootCAs: pool}
	tr, err := NewGRPCTransport(o)
	if err != nil {
		t.Fatal(err)
	}
	defer tr.Close()
	if _, err = tr.Send(context.Background(), testEvent(t)); err != nil {
		t.Fatal(err)
	}
	o.TLSConfig = &tls.Config{RootCAs: x509.NewCertPool()}
	bad, _ := NewGRPCTransport(o)
	defer bad.Close()
	if _, err = bad.Send(context.Background(), testEvent(t)); err == nil {
		t.Fatal("untrusted cert accepted")
	}
}

// thriftFixture 建立真实 TCP，按官方二进制协议回复，支持故意阻塞或错序号。
func thriftFixture(t *testing.T, mode string) net.Addr {
	t.Helper()
	ln, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	done := make(chan struct{})
	var wg sync.WaitGroup
	go func() {
		defer close(done)
		for {
			c, e := ln.Accept()
			if e != nil {
				return
			}
			wg.Add(1)
			go func() {
				defer wg.Done()
				defer c.Close()
				c.SetDeadline(time.Now().Add(time.Second))
				ctx := context.Background()
				p := thrift.NewTBinaryProtocolConf(&boundedWire{Conn: c}, &thrift.TConfiguration{MaxMessageSize: maxMessage})
				if _, _, _, e := p.ReadMessageBegin(ctx); e != nil {
					return
				}
				p.ReadStructBegin(ctx)
				p.ReadFieldBegin(ctx)
				p.ReadString(ctx)
				p.ReadFieldEnd(ctx)
				p.ReadFieldBegin(ctx)
				p.ReadStructEnd(ctx)
				p.ReadMessageEnd(ctx)
				if mode == "timeout" {
					time.Sleep(150 * time.Millisecond)
					return
				}
				seq := int32(1)
				if mode == "header" {
					seq = 2
				}
				p.WriteMessageBegin(ctx, "submit", thrift.REPLY, seq)
				p.WriteStructBegin(ctx, "result")
				p.WriteFieldBegin(ctx, "success", thrift.STRING, 0)
				p.WriteString(ctx, success)
				p.WriteFieldEnd(ctx)
				p.WriteFieldStop(ctx)
				p.WriteStructEnd(ctx)
				p.WriteMessageEnd(ctx)
				p.Flush(ctx)
			}()
		}
	}()
	t.Cleanup(func() { ln.Close(); <-done; wg.Wait() })
	return ln.Addr()
}
func TestThriftConcurrentAndClose(t *testing.T) {
	tr, err := NewThriftTransport(options(thriftFixture(t, "ok")))
	if err != nil {
		t.Fatal(err)
	}
	defer tr.Close()
	event := testEvent(t)
	var wg sync.WaitGroup
	for i := 0; i < 12; i++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			if _, e := tr.Send(context.Background(), event); e != nil {
				t.Error(e)
			}
		}()
	}
	wg.Wait()
	tr.Close()
	tr.Close()
	_, err = tr.Send(context.Background(), event)
	assertFailure(t, err, false)
}
func TestThriftDeadlineAndHeader(t *testing.T) {
	for _, mode := range []string{"timeout", "header"} {
		t.Run(mode, func(t *testing.T) {
			o := options(thriftFixture(t, mode))
			o.Timeout = 40 * time.Millisecond
			tr, _ := NewThriftTransport(o)
			defer tr.Close()
			_, err := tr.Send(context.Background(), testEvent(t))
			assertFailure(t, err, mode == "timeout")
		})
	}
}
func TestThriftContextCancellation(t *testing.T) {
	tr, _ := NewThriftTransport(options(thriftFixture(t, "timeout")))
	defer tr.Close()
	ctx, cancel := context.WithCancel(context.Background())
	cancel()
	_, err := tr.Send(ctx, testEvent(t))
	assertFailure(t, err, false)
}
