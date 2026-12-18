"""可选有界内存或文件持久投递；不使用本地数据库，文件模式支持重启补传。"""
from dataclasses import dataclass
from enum import Enum
import queue
import random
import threading
import time
from .events import EvidenceEvent
from .errors import ConfigurationError, TransportError
from .transport import EvidenceTransport
from .file_buffer import FileBufferOptions, FileOverflowPolicy, FileEvidenceBuffer


class DeliveryMode(str, Enum):
    """SYNC 在调用线程等待结果；ASYNC 提交到有界内存队列。"""
    ASYNC = "ASYNC"
    SYNC = "SYNC"


class OverflowPolicy(str, Enum):
    """队列满策略：默认丢弃计数，或调用线程发送并等待。"""
    DROP_AND_COUNT = "DROP_AND_COUNT"
    CALLER_RUNS = "CALLER_RUNS"


@dataclass(frozen=True)
class DeliveryOptions:
    """投递实例的固定配置；配置错误启动失败，不在运行期静默修正。"""
    mode: DeliveryMode = DeliveryMode.ASYNC  # 默认不在采集调用线程等待网络。
    overflow: OverflowPolicy = OverflowPolicy.DROP_AND_COUNT  # 溢出行为由接入方显式选择。
    capacity: int = 1024  # 等待队列的事件数上限，另有固定工作线程占用。
    workers: int = 2  # 每个 Publisher 独立工作线程数。
    attempts: int = 3  # 包含首次发送；仅网络错误、429、5xx 重试。
    backoff_seconds: float = 0.05  # 指数退避基数，加随机扰动，上限两秒。

    file_buffer: FileBufferOptions | None = None  # None 关闭；开启后先同步落盘再后台发送。

    def __post_init__(self):
        """拒绝无界队列、无限重试和未知策略。"""
        if self.file_buffer is not None and (not isinstance(self.file_buffer, FileBufferOptions) or self.mode != DeliveryMode.ASYNC):
            raise ConfigurationError("File buffering requires ASYNC and FileBufferOptions")
        if not isinstance(self.mode, DeliveryMode) or not isinstance(self.overflow, OverflowPolicy):
            raise ConfigurationError("Use DeliveryMode/OverflowPolicy enum values")
        for value, maximum in ((self.capacity,100000), (self.workers,64), (self.attempts,10)):
            if type(value) is not int or not 1 <= value <= maximum:
                raise ConfigurationError("Invalid queue, worker or attempt limit")
        if not 0 <= self.backoff_seconds <= 2:
            raise ConfigurationError("Invalid backoff")


class DeliveryMetrics:
    """线程安全指标；区分采集失败、队列接受、发送确认、重试及丢弃。"""
    def __init__(self):
        """初始化累计计数；不保存业务字段或凭据。"""
        self._lock = threading.Lock()
        self._counts = {key: 0 for key in ("queued", "delivered", "failed", "dropped", "retried",
                       "captureFailed", "sampledOut", "callerRuns", "closedRejected", "shutdownDropped",
                       "adapterSkipped", "adapterRejected", "filePersisted", "fileRecovered", "fileAcknowledged",
                       "fileRetries", "fileRejected", "fileDirectQueued", "fileIoErrors", "filePending",
                       "fileQuarantined", "fileBufferedBytes", "fileRetainedFiles")}

    def increment(self, name: str, amount: int = 1):
        """原子累加；由 Collector 和 Publisher 共用一份统计。"""
        with self._lock:
            self._counts[name] += amount

    def set_gauge(self, name: str, value: int):
        """设置当前占用量；只用于文件缓冲 gauge，不重置累计计数。"""
        with self._lock:
            self._counts[name] = value

    def snapshot(self) -> dict[str, int]:
        """返回计数副本供宿主接入监控，不强制绑定某种指标框架。"""
        with self._lock:
            return dict(self._counts)


class EvidencePublisher:
    """统一同步/异步投递入口；publish 捕获普通异常，不覆盖业务返回值或异常。"""
    def __init__(self, transport: EvidenceTransport, options: DeliveryOptions | None = None):
        """为实例分配独立队列和工作线程，不自动创建全局共享线程池。"""
        self.transport = transport  # 可插拔通道，必须遵守超时约定。
        self.options = options or DeliveryOptions()  # 创建后固定，不支持无同步的热改。
        self.metrics = DeliveryMetrics()  # 本实例采集/投递计数。
        self._queue = queue.Queue(self.options.capacity)  # 仅存不可变 EvidenceEvent。
        self._condition = threading.Condition()  # 保护关闭状态与未完成事件计数。
        self._pending = 0  # 等待队列、工作线程和同步调用中的事件总数。
        self._closed = False  # 一旦关闭就拒绝后续提交。
        self._stop = threading.Event()  # 有界关闭超时后停止后续重试。
        self._threads = []  # 守护线程不阻止业务进程退出。
        self._file = (FileEvidenceBuffer(self.options.file_buffer, self.metrics, self._deliver, self._deliver_batch)
                      if self.options.file_buffer else None)  # 启动失败时不遗留内存线程。
        if self.options.mode == DeliveryMode.ASYNC:
            for index in range(self.options.workers):
                thread = threading.Thread(target=self._worker, name=f"reconcile-python-{index}", daemon=True)
                self._threads.append(thread)
                thread.start()

    def publish(self, event: EvidenceEvent) -> bool:
        """ASYNC true 表示内存入队或本地落盘；直发降级只保证内存接收，均不等于对账通过。"""
        if self._file is not None:
            return self._publish_file(event)
        with self._condition:
            if self._closed:
                self.metrics.increment("closedRejected"); self.metrics.increment("failed")
                return False
            if not isinstance(event, EvidenceEvent):
                self.metrics.increment("captureFailed"); self.metrics.increment("failed")
                return False
            self._pending += 1
            if self.options.mode == DeliveryMode.ASYNC:
                try:
                    self._queue.put_nowait(event)
                    self.metrics.increment("queued")
                    return True
                except queue.Full:
                    if self.options.overflow == OverflowPolicy.DROP_AND_COUNT:
                        self._pending -= 1
                        self.metrics.increment("dropped"); self.metrics.increment("failed")
                        self._condition.notify_all()
                        return False
                    self.metrics.increment("callerRuns")
        try:
            return self._deliver(event)
        finally:
            self._complete()

    def _publish_file(self, event: EvidenceEvent) -> bool:
        """文件追加不持 Publisher 锁，使并发提交可以合并刷盘；关闭后不再内存降级。"""
        with self._condition:
            if self._closed:
                self.metrics.increment("closedRejected"); self.metrics.increment("failed")
                return False
            if not isinstance(event,EvidenceEvent):
                self.metrics.increment("captureFailed"); self.metrics.increment("failed")
                return False
        if self._file.append(event):
            return True
        with self._condition:
            if self._closed:
                self.metrics.increment("closedRejected"); self.metrics.increment("failed")
                return False
            if self.options.file_buffer.overflow != FileOverflowPolicy.DIRECT_SEND:
                self.metrics.increment("failed")
                return False
            self._pending += 1
            try:
                self._queue.put_nowait(event)
                self.metrics.increment("queued"); self.metrics.increment("fileDirectQueued")
                return True
            except queue.Full:
                self._pending -= 1
                self.metrics.increment("dropped"); self.metrics.increment("failed")
                return False

    def _deliver(self, event: EvidenceEvent) -> bool:
        """有限重试，重用同一个冻结事件；失败计数一次，不输出正文或错误响应。"""
        for attempt in range(self.options.attempts):
            if self._stop.is_set():
                break
            try:
                receipt = self.transport.send(event)
                if receipt.status not in ("ACCEPTED", "DUPLICATE") or not receipt.id:
                    raise TransportError("Invalid transport receipt")
                self.metrics.increment("delivered")
                return True
            except TransportError as error:
                if not error.retryable:
                    break
            except Exception:
                break  # 自定义通道未知异常不无限重试，也不向业务抛出。
            if attempt + 1 < self.options.attempts:
                delay = min(2.0, self.options.backoff_seconds * 2**attempt) * random.uniform(0.5, 1.0)
                if self._stop.wait(delay):
                    break
                self.metrics.increment("retried")
        self.metrics.increment("failed")
        return False

    def _deliver_batch(self, events):
        """原生批量失败时有限重试；部分成功立即交回文件层，只补传尚未确认的后缀。"""
        from .batch import confirmed_prefix
        send_batch = getattr(self.transport, "send_batch", None)
        if not callable(send_batch):
            count = 0
            for event in events:
                if not self._deliver(event):
                    break
                count += 1
            return count
        count = 0
        for attempt in range(self.options.attempts):
            if self._stop.is_set():
                break
            try:
                count = confirmed_prefix(events, send_batch(events))
                break
            except TransportError as error:
                if not error.retryable:
                    break
            except Exception:
                break
            if attempt + 1 < self.options.attempts:
                delay = min(2.0, self.options.backoff_seconds * 2**attempt) * random.uniform(0.5, 1.0)
                if self._stop.wait(delay):
                    break
                self.metrics.increment("retried")
        self.metrics.increment("delivered", count)
        self.metrics.increment("failed", len(events)-count)
        return count

    def _complete(self):
        """结束一次已接收事件并唤醒 flush/close 等待者。"""
        with self._condition:
            self._pending -= 1
            self._condition.notify_all()

    def _worker(self):
        """处理队列并在关闭且队列排空时退出；不执行任何规则校验。"""
        while True:
            try:
                event = self._queue.get(timeout=0.05)
            except queue.Empty:
                with self._condition:
                    if self._closed:
                        return
                continue
            try:
                self._deliver(event)
            finally:
                self._queue.task_done()
                self._complete()

    def flush(self, timeout: float = 5.0) -> bool:
        """有界等待已接收事件处理完；true 代表已处理完，成功率需查看 delivered/failed。"""
        if not 0 <= timeout <= 300:
            raise ConfigurationError("Invalid flush timeout")
        deadline = time.monotonic() + timeout
        with self._condition:
            while self._pending:
                remaining = deadline - time.monotonic()
                if remaining <= 0:
                    return False
                self._condition.wait(remaining)
        return self._file.flush(max(0, deadline-time.monotonic())) if self._file else True

    def close(self, timeout: float = 5.0) -> bool:
        """停止接受并有界排空；超时丢弃未开始事件，正在执行的调用不能被 Python 强杀。"""
        if not 0 <= timeout <= 300:
            raise ConfigurationError("Invalid close timeout")
        with self._condition:
            self._closed = True
        if self._file:
            self._stop.set()
            file_drained = self._file.close(timeout)
            # 文件模式关闭立即停止补传；直发降级遗留的内存任务仍会计数处理。
            with self._condition:
                return file_drained and self._pending == 0
        drained = self.flush(timeout)
        if not drained:
            self._stop.set()
            while True:
                try:
                    self._queue.get_nowait()
                except queue.Empty:
                    break
                self.metrics.increment("shutdownDropped"); self.metrics.increment("failed")
                self._queue.task_done(); self._complete()
        return drained

    def __enter__(self):
        """允许 with 块明确 Publisher 生命周期。"""
        return self

    def __exit__(self, *args):
        """退出时有界排空，不吞掉 with 块内业务异常。"""
        self.close()
