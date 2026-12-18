"""标准 gRPC unary 传输；可选依赖延迟导入，HTTP 用户不需要安装 grpcio。"""
import threading
from .common import SignedCodec, parse_reply, validate_timeout, validate_host_port, MAX_ENVELOPE
from ..errors import ConfigurationError, TransportError


class GrpcEvidenceTransport:
    """调用 reconcile.v1.Evidence/Submit，protobuf StringValue 包装共同签名信封。"""
    def __init__(self, host: str, port: int, principal: str, secret: str, *,
                 timeout_seconds: float = 3.0, plaintext: bool = False,
                 root_certificates: bytes | None = None,
                 private_key: bytes | None = None, certificate_chain: bytes | None = None):
        """默认 TLS；现有 Java 默认监听为明文，连接它时必须显式 plaintext=True。

        自定义 CA 和客户端证书只用于 TLS，不能关闭证书验证或隐式降级。
        """
        validate_host_port(host, port)
        validate_timeout(timeout_seconds)
        self._codec = SignedCodec(principal, secret)
        if type(plaintext) is not bool or plaintext and any(x is not None for x in (root_certificates, private_key, certificate_chain)):
            raise ConfigurationError("TLS credentials cannot be used with plaintext")
        if (private_key is None) != (certificate_chain is None):
            raise ConfigurationError("Client certificate and key must be supplied together")
        try:
            import grpc
            from google.protobuf.wrappers_pb2 import StringValue
        except ImportError:
            raise ConfigurationError("Install reconcile-evidence-sdk[grpc]") from None
        self._grpc = grpc  # 通道库句柄，不暴露为全局可变配置。
        self._message = StringValue  # 官方包装消息，无需业务生成额外 stub。
        self._timeout = timeout_seconds  # 每个 unary 请求的 deadline。
        self._lock = threading.Lock()  # 仅保护关闭标记，不串行化网络调用。
        self._closed = False
        address = ("[" + host + "]" if ":" in host else host) + ":" + str(port)
        options = (("grpc.enable_retries", 0), ("grpc.max_send_message_length", MAX_ENVELOPE),
                   ("grpc.max_receive_message_length", MAX_ENVELOPE))
        if plaintext:
            self._channel = grpc.insecure_channel(address, options=options)
        else:
            credentials = grpc.ssl_channel_credentials(root_certificates, private_key, certificate_chain)
            self._channel = grpc.secure_channel(address, credentials, options=options)
        self._submit = self._channel.unary_unary(
            "/reconcile.v1.Evidence/Submit", request_serializer=StringValue.SerializeToString,
            response_deserializer=StringValue.FromString)

    def send(self, event):
        """只发送一次，由 Publisher 决定重试；不把 gRPC 状态当 RpcReply 状态。"""
        with self._lock:
            if self._closed:
                raise TransportError("gRPC transport closed")
        request = self._message(value=self._codec.envelope(event))
        if request.ByteSize() > MAX_ENVELOPE:
            raise TransportError("gRPC message exceeds size limit", status=413)
        try:
            response = self._submit(request, timeout=self._timeout, wait_for_ready=False)
        except self._grpc.RpcError as error:
            retryable = error.code() in (self._grpc.StatusCode.UNAVAILABLE,
                self._grpc.StatusCode.DEADLINE_EXCEEDED, self._grpc.StatusCode.RESOURCE_EXHAUSTED)
            raise TransportError("gRPC transport failed", retryable=retryable) from None
        except ValueError:
            raise TransportError("gRPC transport closed") from None
        return parse_reply(response.value)

    def close(self):
        """停止通道并取消在途调用；先关闭 Publisher，再关闭通道。"""
        with self._lock:
            if self._closed:
                return
            self._closed = True
        self._channel.close()

    def __enter__(self):
        """允许显式管理资源生命周期。"""
        return self

    def __exit__(self, *args):
        """不吞掉业务异常。"""
        self.close()
