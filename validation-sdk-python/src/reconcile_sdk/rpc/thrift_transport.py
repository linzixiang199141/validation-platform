"""Apache Thrift binary/unframed 传输，直接匹配现有 evidence.thrift 的单字符串方法。"""
import threading
import time
from .common import SignedCodec, parse_reply, validate_timeout, validate_host_port, MAX_ENVELOPE
from ..errors import ConfigurationError, TransportError


class ThriftEvidenceTransport:
    """每次请求独立连接，支持多 worker 并发，避免共享 TProtocol 交错读写。"""
    def __init__(self, host: str, port: int, principal: str, secret: str, *,
                 timeout_seconds: float = 3.0, plaintext: bool = False):
        """当前 Java Thrift 入口仅提供明文 TCP；必须显式选择，否则构造期拒绝。"""
        validate_host_port(host, port)
        validate_timeout(timeout_seconds)
        if plaintext is not True:
            raise ConfigurationError("Current Thrift ingress requires explicit plaintext=True")
        self._codec = SignedCodec(principal, secret)
        try:
            from thrift.transport import TSocket, TTransport
            from thrift.protocol import TBinaryProtocol
            from thrift.Thrift import TMessageType, TType
        except ImportError:
            raise ConfigurationError("Install reconcile-evidence-sdk[thrift]") from None
        self._socket_type = TSocket.TSocket
        self._transport_error = TTransport.TTransportException
        self._protocol_type = TBinaryProtocol.TBinaryProtocol
        self._message_type, self._field_type = TMessageType, TType
        self._host, self._port, self._timeout = host, port, timeout_seconds
        self._lock = threading.Lock()  # 关闭时取消实例持有的在途 socket。
        self._active = set()
        self._closed = False

    def send(self, event):
        """严格校验方法名、序号、成功字段和大小，不执行无限 skip 未知嵌套结构。"""
        envelope = self._codec.envelope(event)
        sock = self._socket_type(self._host, self._port)
        sock.setTimeout(self._timeout * 1000)
        with self._lock:
            if self._closed:
                raise TransportError("Thrift transport closed")
            self._active.add(sock)
        deadline = time.monotonic() + self._timeout
        try:
            sock.open()
            with self._lock:
                if self._closed:
                    raise TransportError("Thrift transport closed")
            # 累积读写预算加总请求截止时间；DNS 阻塞仍受系统 resolver 约束。
            class BoundedIO:
                """适配官方 TBinaryProtocol 的有界读写接口，仅作用于本次连接。"""
                def __init__(self):
                    self.read_bytes = 0
                    self.write_bytes = 0
                def _remaining(self):
                    remaining = deadline - time.monotonic()
                    if remaining <= 0:
                        raise TimeoutError()
                    sock.setTimeout(remaining * 1000)
                def readAll(self, size):
                    if size < 0 or self.read_bytes + size > MAX_ENVELOPE:
                        raise TransportError("Thrift response exceeds size limit")
                    self.read_bytes += size
                    result = bytearray()
                    while len(result) < size:
                        self._remaining()
                        chunk = sock.read(size - len(result))
                        if not chunk:
                            raise OSError()
                        result.extend(chunk)
                    return bytes(result)
                def write(self, data):
                    self.write_bytes += len(data)
                    if self.write_bytes > MAX_ENVELOPE:
                        raise TransportError("Thrift request exceeds size limit", status=413)
                    self._remaining()
                    sock.write(data)
                def flush(self):
                    self._remaining()
                    sock.flush()
            wire = BoundedIO()
            protocol = self._protocol_type(wire, strictRead=True, strictWrite=True,
                string_length_limit=MAX_ENVELOPE, container_length_limit=10000)
            protocol.writeMessageBegin("submit", self._message_type.CALL, 1)
            protocol.writeStructBegin("submit_args")
            protocol.writeFieldBegin("envelope", self._field_type.STRING, 1)
            protocol.writeString(envelope)
            protocol.writeFieldEnd()
            protocol.writeFieldStop()
            protocol.writeStructEnd()
            protocol.writeMessageEnd()
            wire.flush()
            name, kind, sequence = protocol.readMessageBegin()
            if name != "submit" or sequence != 1 or kind != self._message_type.REPLY:
                raise TransportError("Invalid Thrift response header")
            protocol.readStructBegin()
            _, field_type, field_id = protocol.readFieldBegin()
            if field_type != self._field_type.STRING or field_id != 0:
                raise TransportError("Missing Thrift success field")
            reply = protocol.readString()
            protocol.readFieldEnd()
            _, field_type, _ = protocol.readFieldBegin()
            if field_type != self._field_type.STOP:
                raise TransportError("Unexpected Thrift result field")
            protocol.readStructEnd()
            protocol.readMessageEnd()
            return parse_reply(reply)
        except TransportError:
            raise
        except self._transport_error as error:
            with self._lock:
                retryable = not self._closed and error.type in (0, 1, 3, 4)
            raise TransportError("Thrift transport failed", retryable=retryable) from None
        except (OSError, TimeoutError):
            with self._lock:
                retryable = not self._closed
            raise TransportError("Thrift network unavailable", retryable=retryable) from None
        except Exception:
            raise TransportError("Invalid Thrift protocol response") from None
        finally:
            with self._lock:
                self._active.discard(sock)
            sock.close()

    def close(self):
        """关闭实例并取消在途连接；后续 send 立即拒绝。"""
        with self._lock:
            self._closed = True
            active = list(self._active)
        for sock in active:
            sock.close()

    def __enter__(self):
        """便于 with 语句装配。"""
        return self

    def __exit__(self, *args):
        """释放实例所有连接，不吞业务异常。"""
        self.close()
