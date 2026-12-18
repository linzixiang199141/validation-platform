"""RPC 共同签名与回执；使用事件冻结字节，不依赖 Java 对象序列化。"""
import base64
import hashlib
import hmac
import json
import ipaddress
from ..codec import strict_loads
from ..errors import ConfigurationError, TransportError
from ..events import EvidenceEvent, Receipt, validate_id

MAX_ENVELOPE = 2 * 1024 * 1024  # 与现有 Java RPC 入口上限一致。


class SignedCodec:
    """不可变身份配置；签名 principal + 换行 + 原始正文，不二次重排事件字段。"""
    def __init__(self, principal: str, secret: str):
        """固定来源主体与独立 RPC 密钥；HTTP Bearer 令牌不会自动用于签名。"""
        validate_id(principal)
        if not isinstance(secret, str) or len(secret) < 16:
            raise ConfigurationError("RPC secret must contain at least 16 characters")
        try:
            self._secret = secret.encode("utf-8")  # 仅内存持有，不输出 repr/日志。
        except UnicodeError:
            raise ConfigurationError("Invalid RPC secret encoding") from None
        self._principal = principal  # 平台配置授权主体，不能从业务事件读取。

    def envelope(self, event: EvidenceEvent) -> str:
        """创建签名信封；重复发送同一 Event 得到相同正文和签名。"""
        if not isinstance(event, EvidenceEvent):
            raise TransportError("Invalid RPC event")
        body = event.body.decode("utf-8")
        signature = base64.b64encode(hmac.new(
            self._secret, (self._principal + "\n" + body).encode("utf-8"), hashlib.sha256
        ).digest()).decode("ascii")
        envelope = json.dumps({"principal": self._principal, "body": body, "signature": signature},
                              ensure_ascii=False, separators=(",", ":"))
        if len(envelope.encode("utf-8")) > MAX_ENVELOPE:
            raise TransportError("RPC envelope exceeds size limit", status=413)
        return envelope


def parse_reply(raw: str) -> Receipt:
    """检查应用状态及 Receipt；RPC 调用成功不代表平台已经接收。"""
    try:
        if not isinstance(raw, str) or len(raw.encode("utf-8")) > MAX_ENVELOPE:
            raise ConfigurationError("Invalid RPC reply")
        reply = strict_loads(raw)
        if not isinstance(reply, dict) or type(reply.get("code")) is not int:
            raise ConfigurationError("Invalid RPC reply")
        code = reply["code"]
        if code != 200:
            if not 400 <= code <= 599:
                raise ConfigurationError("Invalid RPC reply code")
            raise TransportError("Platform RPC rejected", status=code,
                                 retryable=code == 429 or 500 <= code <= 599)
        receipt = reply.get("receipt")
        if not isinstance(receipt, dict) or not isinstance(receipt.get("id"), str) or not receipt["id"] or receipt.get("status") not in ("ACCEPTED", "DUPLICATE"):
            raise ConfigurationError("Invalid RPC receipt")
        return Receipt(receipt["id"], receipt["status"])
    except (ConfigurationError, UnicodeError):
        raise TransportError("Invalid RPC reply") from None


def validate_timeout(seconds: float):
    """构造期拒绝无限等待、非数值与布尔配置。"""
    if isinstance(seconds, bool) or not isinstance(seconds, (int, float)) or not 0 < seconds <= 300:
        raise ConfigurationError("RPC timeout must be in (0, 300] seconds")


def validate_host_port(host: str, port: int):
    """仅接收明确主机和端口，不将 URL 或服务发现表达式误当直连地址。"""
    if not isinstance(host, str) or not host or any(c.isspace() for c in host) or any(c in host for c in "/?#@") or type(port) is not int or not 1 <= port <= 65535:
        raise ConfigurationError("RPC requires host and port")
    if ":" in host:
        try:
            ipaddress.IPv6Address(host)
        except ValueError:
            raise ConfigurationError("Host must not include a port") from None

