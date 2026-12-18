"""业务采集门面：统一装配与生命周期，比较和规则执行始终留在平台。"""
import os
import threading
from pathlib import Path
from .collector import Collector
from .errors import ConfigurationError
from .publisher import DeliveryOptions, EvidencePublisher
from .transport import EvidenceTransport, HttpEvidenceTransport


class ReconcileClient:
    """每个应用进程复用一个实例；fork 后创建，不保存凭据到采集配置或本地数据库。

    使用 from_config 或 from_rpc_config 创建。普通采集失败返回 False 并计数；
    配置错误在启动时暴露。异步 True 表示入队、本地落盘或未采样，不能当作比对通过。
    """

    def __init__(self, collector: Collector, publisher: EvidencePublisher,
                 transport: EvidenceTransport, owns_transport: bool, shutdown_timeout: float):
        """保存工厂已校验的组件；借用的通道默认仍由宿主管理生命周期。"""
        self._collector = collector  # 复用原有快照、关联与采样语义。
        self._publisher = publisher  # 本客户端独占的有界队列和计数。
        self._transport = transport  # 不在 repr、指标或错误中暴露凭据。
        self._owns_transport = owns_transport  # 只有显式转交所有权才关闭外部通道。
        self._shutdown_timeout = shutdown_timeout  # 自动退出时排空的秒数上限。
        self._close_lock = threading.Lock()  # 串行关闭，避免重复销毁共享网络资源。
        self._closed = False  # 关闭后不允许重新启用采集。
        self._drained = False  # 首次关闭是否在时限内处理完已接受事件。

    @classmethod
    def from_config(cls, path: str | Path, *, transport: EvidenceTransport | None = None,
                    delivery: DeliveryOptions | None = None, own_transport: bool = False,
                    shutdown_timeout: float = 5.0):
        """加载平台导出的 bindings 并自动装配采集器和投递器。

        不传 transport 时，从 RECONCILE_URL、RECONCILE_TOKEN 构造原生 HTTP 通道。
        显式通道默认借用；own_transport=True 表示成功或失败均由本工厂接管关闭。
        投递选项仍使用 Python DeliveryOptions；不会静默套用 Java 专用配置。
        """
        owned = transport is None or own_transport
        publisher = None
        try:
            if isinstance(shutdown_timeout, bool) or not 0 <= shutdown_timeout <= 300:
                raise ConfigurationError('Shutdown timeout must be in [0, 300] seconds')
            if delivery is not None and not isinstance(delivery, DeliveryOptions):
                raise ConfigurationError('Expected DeliveryOptions')
            if transport is None:
                url, token = os.environ.get('RECONCILE_URL'), os.environ.get('RECONCILE_TOKEN')
                if not url or not token:
                    raise ConfigurationError('Set RECONCILE_URL and RECONCILE_TOKEN or pass transport')
                transport = HttpEvidenceTransport(url, token)
            if not callable(getattr(transport, 'send', None)):
                raise ConfigurationError('Transport must implement send')
            publisher = EvidencePublisher(transport, delivery)
            collector = Collector.from_config(path, publisher)
            return cls(collector, publisher, transport, owned, shutdown_timeout)
        except BaseException:
            # 构造失败也回收已启动 worker；清理错误不得覆盖最初的配置错误。
            if publisher is not None:
                publisher.close(0)
            if owned:
                cls._cleanup_transport(transport, suppress=True)
            raise

    @classmethod
    def from_rpc_config(cls, path: str | Path, protocol: str, *,
                        delivery: DeliveryOptions | None = None,
                        shutdown_timeout: float = 5.0, **rpc_options):
        """自动创建并管理 gRPC/Thrift 通道；直连、注册发现及 TLS 参数沿用 RPC 工厂。

        RPC 依赖按需导入，纯 HTTP 用户无需安装 grpcio、thrift 或注册中心依赖。
        密钥由部署环境传入 rpc_options，不写入 reconcile.json。
        """
        from .rpc import create_rpc_transport
        transport = create_rpc_transport(protocol, **rpc_options)
        return cls.from_config(path, transport=transport, own_transport=True,
                               delivery=delivery, shutdown_timeout=shutdown_timeout)

    @staticmethod
    def _cleanup_transport(transport, *, suppress: bool = False):
        """关闭拥有的可关闭通道；纯 HTTP 标准库通道没有持久资源，允许无 close。"""
        close = getattr(transport, 'close', None)
        if callable(close):
            try:
                close()
            except Exception:
                if not suppress:
                    raise

    @property
    def metrics(self):
        """返回现有线程安全指标，可调用 metrics.snapshot() 接入宿主监控。"""
        return self._publisher.metrics

    def capture(self, binding: str, *, args: list, result, context: dict | None = None,
                event_id: str | None = None, observed_at: int | None = None,
                error: Exception | None = None) -> bool:
        """采集真实结果；重投可传原始 event_id/observed_at，不在客户端计算预期值。"""
        if self._closed:
            self.metrics.increment('closedRejected')
            self.metrics.increment('failed')
            return False
        return self._collector.capture(binding, args=args, result=result, context=context,
                                       event_id=event_id, observed_at=observed_at, error=error)

    def flush(self, timeout: float = 5.0) -> bool:
        """有界等待处理完成；True 不保证全部发送成功，需同时检查 delivered/failed。"""
        return self._publisher.flush(timeout)

    def close(self) -> bool:
        """幂等关闭：先停止采集并排空，再关闭拥有的通道；超时允许取消在途 RPC。

        内存模式超时可能丢弃；文件模式停止补传并保留未确认文件，返回 False 表示未排空。
        自定义通道 close 应遵守宿主时限，重新启动相同目录恢复补传。
        """
        with self._close_lock:
            if not self._closed:
                self._closed = True
                try:
                    self._drained = self._publisher.close(self._shutdown_timeout)
                finally:
                    if self._owns_transport:
                        self._cleanup_transport(self._transport)
            return self._drained

    def __enter__(self):
        """支持应用或脚本级 with；禁止复用已关闭客户端。"""
        if self._closed:
            raise ConfigurationError('Client already closed')
        return self

    def __exit__(self, exc_type, exc_value, traceback):
        """退出时关闭资源；已有业务异常时不让清理异常覆盖它。"""
        try:
            self.close()
        except Exception:
            if exc_type is None:
                raise
