// Package evidencerpc 为 Go SDK 提供可选 RPC 通道；规则计算仍由平台执行。
package evidencerpc

import (
	"context"
	"crypto/hmac"
	"crypto/sha256"
	"crypto/tls"
	"encoding/base64"
	"encoding/json"
	"errors"
	reconcile "io.reconcile/validation-sdk-go"
	"net"
	"regexp"
	"strconv"
	"strings"
	"time"
	"unicode/utf8"
)

const maxMessage = 2 * 1024 * 1024 // RPC 签名信封和协议消息的最大字节数。
// Options 是独立 RPC 配置；密钥不得写入日志或来自不可信业务事件。
type Options struct {
	Host          string            // 服务端主机，不能含 URL scheme、端口或注册中心表达式。
	Port          int               // 服务端实际 RPC 监听端口。
	Principal     string            // 平台授权的上报身份，与证据 appId 可以不同。
	Secret        string            // RPC HMAC 密钥，与 HTTP Bearer token 分开配置。
	Timeout       time.Duration     // 单次总时限；必须在 (0, 5min]。
	Plaintext     bool              // 显式允许明文，默认使用验证证书的 gRPC TLS。
	TLSConfig     *tls.Config       // gRPC 自定义 CA/客户端证书；Thrift 当前不支持。
	Discovery     *DiscoveryOptions // REGISTRY模式的注册配置；DIRECT必须为空。
	DiscoveryMode string            // 空或DIRECT走直连；REGISTRY走统一注册发现。
}

// Transport 兼容核心 SDK 上报接口，额外要求调用方关闭连接资源。
type Transport interface {
	reconcile.EvidenceTransport
	Close() error
}

// directFactories 统一直连构造能力，不把注册发现重复放进各协议实现。
func directFactories() map[string]func(Options) (Transport, error) {
	return map[string]func(Options) (Transport, error){
		"GRPC":   func(o Options) (Transport, error) { return NewGRPCTransport(o) },
		"THRIFT": func(o Options) (Transport, error) { return NewThriftTransport(o) },
	}
}

// New 根据协议与地址模式构造通道，不支持的组合在启动时拒绝。
func New(protocol string, o Options) (Transport, error) {
	if o.DiscoveryMode == "REGISTRY" {
		return NewRegistryTransport(protocol, o)
	}
	f, ok := directFactories()[protocol]
	if !ok {
		return nil, errors.New("unsupported RPC protocol")
	}
	return f(o)
}

// validate 在连接建立之前拦截不支持的寻址及安全配置。
func (o Options) validate() error {
	if o.Discovery != nil || o.DiscoveryMode != "" && o.DiscoveryMode != "DIRECT" {
		return errors.New("direct constructor requires DIRECT and no registry options")
	}
	if o.Host == "" || strings.ContainsAny(o.Host, " /?#@\t\r\n") || o.Port < 1 || o.Port > 65535 || o.Timeout <= 0 || o.Timeout > 5*time.Minute {
		return errors.New("invalid RPC endpoint or timeout")
	}
	if strings.Contains(o.Host, ":") && net.ParseIP(o.Host) == nil {
		return errors.New("host must not include a port")
	}
	if !regexp.MustCompile(`^[A-Za-z0-9_.:-]{1,128}$`).MatchString(o.Principal) || !utf8.ValidString(o.Secret) || len([]rune(o.Secret)) < 16 {
		return errors.New("invalid RPC identity or secret")
	}
	if o.Plaintext && o.TLSConfig != nil {
		return errors.New("TLS config conflicts with plaintext")
	}
	if o.TLSConfig != nil && o.TLSConfig.InsecureSkipVerify {
		return errors.New("TLS verification cannot be disabled")
	}
	return nil
}

// address 安全拼接 IPv4、DNS 和 IPv6 的显式直连地址。
func (o Options) address() string { return net.JoinHostPort(o.Host, strconv.Itoa(o.Port)) }

// envelope 使用已冻结事件原文签名；重试不改变事件身份、字段顺序或数字精度。
func (o Options) envelope(e *reconcile.Event) (string, error) {
	if e == nil {
		return "", failure("nil RPC event", 0, false)
	}
	body := string(e.Bytes())
	mac := hmac.New(sha256.New, []byte(o.Secret))
	mac.Write([]byte(o.Principal + "\n" + body))
	data, err := json.Marshal(struct {
		Principal string `json:"principal"`
		Body      string `json:"body"`
		Signature string `json:"signature"`
	}{o.Principal, body, base64.StdEncoding.EncodeToString(mac.Sum(nil))})
	if err != nil {
		return "", failure("invalid RPC event", 0, false)
	}
	if len(data) > maxMessage {
		return "", failure("RPC envelope too large", 413, false)
	}
	return string(data), nil
}

// parseReply 检查应用状态及接收回执；ACCEPTED 只代表接收，不代表最终对账一致。
func parseReply(raw string) (reconcile.Receipt, error) {
	value, err := reconcile.DecodeSnapshot([]byte(raw))
	if err != nil {
		return reconcile.Receipt{}, failure("invalid RPC reply", 0, false)
	}
	object, ok := value.(map[string]any)
	if !ok {
		return reconcile.Receipt{}, failure("invalid RPC reply", 0, false)
	}
	number, ok := object["code"].(json.Number)
	if !ok {
		return reconcile.Receipt{}, failure("invalid RPC code", 0, false)
	}
	code, err := strconv.Atoi(string(number))
	if err != nil {
		return reconcile.Receipt{}, failure("invalid RPC code", 0, false)
	}
	if code != 200 {
		if code < 400 || code > 599 {
			return reconcile.Receipt{}, failure("invalid RPC code", 0, false)
		}
		return reconcile.Receipt{}, failure("platform RPC rejected", code, code == 429 || code >= 500)
	}
	receipt, ok := object["receipt"].(map[string]any)
	if !ok {
		return reconcile.Receipt{}, failure("invalid RPC receipt", 0, false)
	}
	id, _ := receipt["id"].(string)
	status, _ := receipt["status"].(string)
	if id == "" || (status != "ACCEPTED" && status != "DUPLICATE") {
		return reconcile.Receipt{}, failure("invalid RPC receipt", 0, false)
	}
	return reconcile.Receipt{ID: id, Status: status}, nil
}

// failure 统一交给核心 Publisher 决定是否重试，不泄漏服务端错误正文及密钥。
func failure(reason string, status int, retry bool) error {
	return &reconcile.TransportError{Reason: reason, Status: status, Retryable: retry}
}

// boundedContext 同时遵守调用者取消信号和通道单次超时。
func boundedContext(ctx context.Context, timeout time.Duration) (context.Context, context.CancelFunc) {
	return context.WithTimeout(ctx, timeout)
}
