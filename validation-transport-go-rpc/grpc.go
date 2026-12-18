package evidencerpc

import (
	"context"
	"crypto/tls"
	"google.golang.org/grpc"
	"google.golang.org/grpc/codes"
	"google.golang.org/grpc/credentials"
	"google.golang.org/grpc/credentials/insecure"
	"google.golang.org/grpc/status"
	"google.golang.org/protobuf/proto"
	"google.golang.org/protobuf/types/known/wrapperspb"
	reconcile "io.reconcile/validation-sdk-go"
	"sync"
)

// GRPCTransport 共享并发安全 ClientConn；不启用框架内额外重试。
type GRPCTransport struct {
	options Options          // 构造时冻结的地址、身份和超时。
	conn    *grpc.ClientConn // 底层连接，由 Close 释放。
	once    sync.Once        // 保证关闭幂等。
}

// NewGRPCTransport 创建延迟连接，网络错误在 Send 中返回；默认验证 TLS 证书。
func NewGRPCTransport(o Options) (*GRPCTransport, error) {
	if err := o.validate(); err != nil {
		return nil, err
	}
	cfg := &tls.Config{MinVersion: tls.VersionTLS12, ServerName: o.Host}
	if o.TLSConfig != nil {
		cfg = o.TLSConfig.Clone()
		if cfg.MinVersion < tls.VersionTLS12 {
			cfg.MinVersion = tls.VersionTLS12
		}
		if cfg.ServerName == "" {
			cfg.ServerName = o.Host
		}
	}
	var cred credentials.TransportCredentials = credentials.NewTLS(cfg)
	if o.Plaintext {
		cred = insecure.NewCredentials()
	}
	conn, err := grpc.NewClient("passthrough:///"+o.address(), grpc.WithTransportCredentials(cred), grpc.WithDisableRetry(), grpc.WithDefaultCallOptions(grpc.MaxCallRecvMsgSize(maxMessage), grpc.MaxCallSendMsgSize(maxMessage)))
	if err != nil {
		return nil, err
	}
	return &GRPCTransport{options: o, conn: conn}, nil
}

// Send 调用平台固定 protobuf 方法，处理网络状态与应用回执两层错误。
func (t *GRPCTransport) Send(ctx context.Context, event *reconcile.Event) (reconcile.Receipt, error) {
	if ctx == nil {
		return reconcile.Receipt{}, failure("nil send context", 0, false)
	}
	body, err := t.options.envelope(event)
	if err != nil {
		return reconcile.Receipt{}, err
	}
	req := wrapperspb.String(body)
	if proto.Size(req) > maxMessage {
		return reconcile.Receipt{}, failure("gRPC message too large", 413, false)
	}
	bounded, cancel := boundedContext(ctx, t.options.Timeout)
	defer cancel()
	response := new(wrapperspb.StringValue)
	err = t.conn.Invoke(bounded, "/reconcile.v1.Evidence/Submit", req, response)
	if err != nil {
		code := status.Code(err)
		retry := ctx.Err() == nil && (code == codes.Unavailable || code == codes.DeadlineExceeded || code == codes.ResourceExhausted)
		return reconcile.Receipt{}, failure("gRPC transport failed", 0, retry)
	}
	return parseReply(response.Value)
}

// Close 取消在途 RPC 并关闭通道；调用方应先排空 Publisher。
func (t *GRPCTransport) Close() error {
	var err error
	t.once.Do(func() { err = t.conn.Close() })
	return err
}
