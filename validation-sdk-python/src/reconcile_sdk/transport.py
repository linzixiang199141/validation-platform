"""标准库 HTTP/HTTPS 通道；应用固定地址、禁止重定向、响应限额与脱敏错误。"""
import socket
import http.client
import urllib.error
import urllib.parse
import urllib.request
from typing import Protocol
from .events import EvidenceEvent, Receipt
from .codec import strict_loads
from .batch import confirmed_prefix
from .errors import ConfigurationError, TransportError


class EvidenceTransport(Protocol):
    """可扩展通道边界；实现者必须设置网络超时并返回真实传输回执。"""
    def send(self, event: EvidenceEvent) -> Receipt:
        """发送固定事件，失败抛 TransportError，不得伪造成功。"""
        ...


class _NoRedirect(urllib.request.HTTPRedirectHandler):
    """拒绝所有重定向，防止认证头被带到其他地址。"""
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        """返回 None 让 urllib 将 3xx 交给调用者明确处理。"""
        return None


class HttpEvidenceTransport:
    """独立 HTTP 通道；同步 send 抛错，由 Publisher 负责隔离与有限重试。"""
    def __init__(self, base_url: str, token: str, *, timeout_seconds: float = 3.0):
        """固定可信平台根地址、应用令牌及 socket 超时；不接收事件中的目标 URL。"""
        parsed = urllib.parse.urlsplit(base_url)
        if parsed.scheme not in ("http", "https") or not parsed.hostname or parsed.username or parsed.password or parsed.query or parsed.fragment:
            raise ConfigurationError("Expected HTTP(S) base URL without credentials, query or fragment")
        if not isinstance(token, str) or len(token) < 16 or any(ord(c) < 33 or ord(c) > 126 for c in token):
            raise ConfigurationError("Expected printable application token of at least 16 characters")
        if not 0 < timeout_seconds <= 300:
            raise ConfigurationError("HTTP timeout must be in (0, 300] seconds")
        self._url = base_url.rstrip("/") + "/evidence"  # 唯一上报路径；可包含部署 context path。
        self._authorization = "Bearer " + token  # 认证信息只在内存使用，不输出 repr/日志。
        self._timeout = timeout_seconds  # 单次 socket 操作超时，不承诺强制中断系统 DNS。

    def send(self, event: EvidenceEvent) -> Receipt:
        """发送固定 JSON，严格检查 HTTP 和业务回执；不将未知响应状态当作成功。"""
        value = self._post(self._url, event.body)
        if not isinstance(value, dict) or not isinstance(value.get("id"), str) or not value["id"] or value.get("status") not in ("ACCEPTED", "DUPLICATE"):
            raise TransportError("Invalid platform receipt")
        return Receipt(value["id"], value["status"])

    def send_batch(self, events):
        """单次 HTTP 小批量发送，保留原始事件字节；验证整个响应后交给 Publisher 确认前缀。"""
        if not events or len(events) > 256:
            raise TransportError("Invalid batch size")
        body = b'{"events":[' + b','.join(event.body for event in events) + b']}'
        if len(body) > 2 * 1024 * 1024:
            raise TransportError("Batch exceeds size limit")
        response = self._post(self._url + "/batch", body)
        confirmed_prefix(events, response)
        return response

    def _post(self, url, body):
        """共用固定认证、禁止重定向、响应体积限制，不将 HTTP 200 当作逐条成功。"""
        request = urllib.request.Request(url, data=body, method="POST", headers={
            "Authorization": self._authorization, "Content-Type": "application/json; charset=utf-8",
            "Accept": "application/json"})
        try:
            # 每次调用独立 opener，避免多工作线程共享可变处理器；默认校验 HTTPS 证书。
            with urllib.request.build_opener(_NoRedirect()).open(request, timeout=self._timeout) as response:
                if response.status != 200:
                    raise TransportError("Unexpected HTTP status", status=response.status)
                body = response.read(2 * 1024 * 1024 + 1)
                if len(body) > 2 * 1024 * 1024:
                    raise TransportError("Receipt exceeds size limit")
                return strict_loads(body)
        except urllib.error.HTTPError as error:
            status = error.code
            error.close()
            raise TransportError("Platform HTTP rejected", status=status,
                                 retryable=status == 429 or 500 <= status <= 599) from None
        except (urllib.error.URLError, TimeoutError, socket.timeout, OSError, http.client.HTTPException):
            raise TransportError("Platform network unavailable", retryable=True) from None
        except ConfigurationError:
            raise TransportError("Invalid platform receipt") from None
