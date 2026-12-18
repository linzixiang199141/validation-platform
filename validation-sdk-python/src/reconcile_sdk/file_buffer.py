"""按租户/应用/场景顺序追加的持久分段缓冲，不创建业务数据库表。

每段默认 100 MiB 或 60 秒封口；后台边写边发送，整段确认并保存确认位置后删除。
append 等待批量 fsync 后才返回 True。损坏段保留为 bad，重启仍使用原 eventId 补传。
"""
from dataclasses import dataclass
from enum import Enum
from collections import deque, OrderedDict
import hashlib
import json
import os
from pathlib import Path
import re
import struct
import threading
import time
import uuid
from .codec import strict_loads
from .events import EvidenceEvent
from .errors import ConfigurationError


class FileOverflowPolicy(str, Enum):
    """无法落盘时处理新事件，绝不覆盖已有积压。"""
    REJECT = "REJECT"  # 拒绝本次采集。
    DIRECT_SEND = "DIRECT_SEND"  # 转有界内存队列，弱化持久保证。


@dataclass(frozen=True)
class FileBufferOptions:
    """实例部署配置，不由平台规则热更新；Linux/macOS 本地持久目录。"""
    directory: str  # 每实例独占绝对路径，父目录预先准备。
    queue_identity: str  # 稳定的环境、平台、租户、应用、实例归属，不含密钥。
    max_bytes: int = 256 * 1024 * 1024  # 全部段的内容配额，含隔离段，不含磁盘块开销。
    max_files: int = 10000  # 数据段上限，非事件数；管理文件不计。
    min_free_bytes: int = 512 * 1024 * 1024  # 写后磁盘保护阈值，非空间预分配。
    retry_interval: float = 5.0  # 发送失败延后该段的秒数，不自动过期删除。
    overflow: FileOverflowPolicy = FileOverflowPolicy.REJECT  # 新数据不能落盘的处理策略。
    segment_max_bytes: int = 100 * 1024 * 1024  # 默认 100 MiB，记录不跨段拆分。
    segment_roll_interval: float = 60.0  # 从创建起最多等待秒数，低流量也封口回收。
    flush_interval: float = 0.01  # 批量 fsync 间隔秒数，提交等待所在批次落盘。
    max_unflushed_records: int = 1024  # 有界刷盘等待事件数。
    max_open_files: int = 64  # 活动段句柄上限，超出时封口最早活动段。
    max_scene_bytes: int = 256 * 1024 * 1024  # 每个租户/应用/场景的累计段配额。
    checkpoint_records: int = 256  # 连续成功达到此条数保存确认位置。
    checkpoint_interval: float = 1.0  # 持续发送时确认位置保存间隔；空闲段在封口回收时保存。

    send_workers: int = 2  # 固定补传线程数 1..16，只并行不同文件。
    batch_enabled: bool = True  # 使用通道原生批量能力；旧 HTTP 服务端设 False。
    batch_max_records: int = 64  # 每轮同段最多 1..256 条，不等待凑满。
    batch_max_bytes: int = 256 * 1024  # 正文目标 1 KiB..1 MiB，较大单条独立发送。

    def __post_init__(self):
        """验证范围，零配额不表示无限。"""
        if not isinstance(self.directory,str) or not os.path.isabs(self.directory):
            raise ConfigurationError("File buffer requires an absolute directory")
        if not isinstance(self.queue_identity,str) or not re.fullmatch(r"[A-Za-z0-9_.:-]{1,200}",self.queue_identity):
            raise ConfigurationError("Invalid buffer identity")
        bounds = ((self.max_bytes,1024,1024**4),(self.max_files,1,100000),
                  (self.min_free_bytes,0,2**63-1),(self.segment_max_bytes,1024,1024**3),
                  (self.max_unflushed_records,1,100000),(self.max_open_files,1,1024),
                  (self.max_scene_bytes,1024,1024**4),(self.checkpoint_records,1,100000),
                  (self.send_workers,1,16),(self.batch_max_records,1,256),(self.batch_max_bytes,1024,1024**2))
        intervals = ((self.retry_interval,.1,3600),(self.segment_roll_interval,.1,86400),
                     (self.flush_interval,.001,1),(self.checkpoint_interval,.1,60))
        if (any(type(v) is not int or not lo<=v<=hi for v,lo,hi in bounds)
                or any(type(v) not in (int,float) or not lo<=v<=hi for v,lo,hi in intervals)
                or type(self.batch_enabled) is not bool
                or not isinstance(self.overflow,FileOverflowPolicy)):
            raise ConfigurationError("Invalid file buffer limits")


class _Segment:
    """只保存分段元数据，不为每条事件建立常驻内存索引。"""
    def __init__(self, path):
        """创建新段或恢复段的状态，恢复阶段填充位置与剩余记录数。"""
        self.path = path  # active/sealed 当前路径。
        self.base = path.stem  # 安全场景摘要加随机段 ID。
        self.key = self.base[:64]  # 场景组合摘要。
        self.stream = None  # 活动段无缓冲追加句柄，封口关闭。
        self.created = time.monotonic()  # 从创建起计算滚动时间。
        self.size = 0  # 已写入内容字节数。
        self.committed = 0  # 完成 fsync 的可发送边界。
        self.ack = 0  # 连续确认位置，不越过失败记录。
        self.saved_ack = 0  # 已持久化确认位置。
        self.remaining = 0  # 本段尚未确认记录数。
        self.unsynced = 0  # 等待刷盘的记录数。
        self.checkpoint_count = 0  # 自上次确认位置保存起的成功条数。
        self.checkpoint_at = time.monotonic()  # 上次确认位置保存时间。
        self.due = 0  # 下次重试时刻，重启立即尝试。
        self.sealed = False  # 封口后不可追加。
        self.queued = False  # 防止重复进入调度队列。
        self.sending = False  # 网络在途时禁止重复调度。
        self.quarantined = False  # 隔离后结束未刷盘提交者的等待。


class FileEvidenceBuffer:
    """每目录固定刷盘、协调线程与可配置数量发送线程；所有场景共享。"""
    def __init__(self, options: FileBufferOptions, metrics, sender, batch_sender=None):
        """校验目录与锁，恢复分段；初始化失败不会静默退回内存模式。"""
        self.options = options  # 不可变本地部署选项。
        self.metrics = metrics  # 与 Publisher 共享计数。
        self._sender = sender  # 原传输通道及回执校验。
        self._batch_sender = batch_sender  # 可选批量回调，返回连续成功条数。
        self._directory = Path(options.directory)  # 实例独占目录。
        self._condition = threading.Condition()  # 保护追加、确认和队列状态。
        self._active = OrderedDict()  # 场景到活动段，按创建顺序限制打开句柄。
        self._segments = set()  # 正常段集合，不含隔离段。
        self._dirty = set()  # 待 fsync 的活动段。
        self._ready = deque()  # 按段轮询，一次发送一个有界批次。
        self._scene_bytes = {}  # 场景内容占用，含隔离文件。
        self._bytes = 0  # 全部段的内容字节数。
        self._files = 0  # 全部数据段数，含 bad。
        self._pending = 0  # 未确认事件数，非文件数。
        self._unflushed = 0  # 有界刷盘等待事件总数。
        self._healthy = True  # IO 不确定时拒绝新追加。
        self._stopped = False  # 停止开始新的发送。
        self._lock_file = None  # 发送与刷盘线程结束后才释放。
        try:
            self._initialize()
        except Exception as error:
            self._release()
            raise ConfigurationError("Cannot initialize exclusive segment buffer: "+str(error)) from error
        self._flusher = threading.Thread(target=self._flush_loop,name="reconcile-segment-flush",daemon=True)
        self._thread = threading.Thread(target=self._coordinate,name="reconcile-segment-coordinator",daemon=True)
        self._flusher.start()
        self._thread.start()

    def _initialize(self):
        """只在启动扫描目录并恢复元数据，运行期间不逐次遍历文件。

        先持有 flock，再核对 .identity；按分段记录和确认位置恢复，bad 只计占用不重发。下调配额不会删除旧积压，新增数据会被拒绝；
        未识别的目录内容、跨语言格式或身份冲突会阻止启动。"""
        import fcntl
        if not self._directory.exists():
            self._directory.mkdir(mode=0o700)  # 挂载点和父目录由部署预先准备。
            parent = os.open(self._directory.parent, os.O_RDONLY)
            try:
                os.fsync(parent)
            finally:
                os.close(parent)
        if self._directory.is_symlink() or not self._directory.is_dir():
            raise OSError("Invalid directory")
        lock_path = self._directory / ".lock"
        if lock_path.is_symlink():
            raise OSError("Invalid lock file")
        fd = os.open(lock_path, os.O_CREAT | os.O_RDWR, 0o600)
        self._lock_file = os.fdopen(fd, "r+b")
        fcntl.flock(fd, fcntl.LOCK_EX | fcntl.LOCK_NB)
        identity = self._directory / ".identity"
        owner = ("reconcile-python-segment-v2\n" + self.options.queue_identity).encode()
        if identity.exists() or identity.is_symlink():
            if identity.is_symlink() or identity.stat().st_size > 512 or identity.read_bytes() != owner:
                raise OSError("Buffer identity/format mismatch; drain legacy files with the previous SDK before upgrading")
        else:
            if any(p.name != ".lock" for p in self._directory.iterdir()):
                raise OSError("Nonempty buffer without identity")
            tmp = self._directory / ".identity.tmp"
            self._write(tmp, owner)
            os.replace(tmp, identity)
        self._sync_directory()
        self._recover()
        self._usage()

    def _write(self, path, data):
        """以仅当前账户可读写的权限创建新文件，不覆盖同名文件。

        先写全部字节，再 flush Python 缓冲、fsync 文件。此处未同步目录，
        调用者在创建或改名后仍需 _sync_directory；失败保留原段，不伪报持久成功。"""
        fd = os.open(path, os.O_CREAT | os.O_EXCL | os.O_WRONLY, 0o600)
        with os.fdopen(fd, "wb") as stream:
            stream.write(data)
            stream.flush()
            os.fsync(stream.fileno())

    def _sync_directory(self):
        """同步文件名创建、改名或删除所在的目录项。

        原子改名保证可见切换，不能替代持久同步；不支持的文件系统在初始化时失败。"""
        fd = os.open(self._directory, os.O_RDONLY)
        try:
            os.fsync(fd)
        finally:
            os.close(fd)


    def _recover(self):
        """流式校验记录与确认边界；旧活动段封口，截断或损坏段完整保留为 bad。"""
        metadata = []
        for path in self._directory.iterdir():
            if path.name in (".lock", ".identity"):
                continue
            if path.is_symlink() or not path.is_file() or not re.fullmatch(r"[a-f0-9]{64}-[a-f0-9-]{36}\.(active|sealed|bad|ack|acktmp)",path.name):
                raise OSError("Unrecognized segment entry")
            if path.suffix in (".ack", ".acktmp"):
                metadata.append(path)
                continue
            self._files += 1
            if self._files > 100000:
                raise OSError("Recovery segment limit exceeded")
            s = _Segment(path)
            s.size = path.stat().st_size
            self._bytes += s.size
            self._add_scene(s.key,s.size)
            if path.suffix == ".bad":
                self.metrics.increment("fileQuarantined")
                continue
            try:
                checkpoint = self._read_checkpoint(s)
                offset = 0
                boundary = checkpoint == 0
                with path.open("rb",buffering=0) as stream:
                    while offset < s.size:
                        body = self._frame(stream,offset,s.size)
                        offset += 36+len(body)
                        boundary = boundary or offset == checkpoint
                        if offset > checkpoint:
                            s.remaining += 1
                if not boundary:
                    raise ValueError("Checkpoint is not a frame boundary")
                s.ack = s.saved_ack = checkpoint
                s.committed = s.size
                if path.suffix == ".active":
                    os.replace(path,path.with_suffix(".sealed"))
                    s.path = path.with_suffix(".sealed")
                s.sealed = True
                self._segments.add(s)
                self._pending += s.remaining
                self.metrics.increment("fileRecovered",s.remaining)
                self._schedule(s)
            except Exception:
                os.replace(path,path.with_suffix(".bad"))
                self.metrics.increment("fileQuarantined")
                self.metrics.increment("fileIoErrors")
        for path in metadata:
            if path.suffix == ".acktmp" or not any(path.with_suffix(ext).exists() for ext in (".active",".sealed",".bad")):
                path.unlink(missing_ok=True)
        self._sync_directory()

    def _add_scene(self, key, delta):
        """修改场景累计配额，空场景立即释放元数据。"""
        value = self._scene_bytes.get(key,0)+delta
        if value:
            self._scene_bytes[key] = value
        else:
            self._scene_bytes.pop(key,None)

    def _usage(self):
        """占用指标按段，pending 按未确认事件；不包含文件系统块与确认元数据。"""
        self.metrics.set_gauge("fileBufferedBytes",self._bytes)
        self.metrics.set_gauge("fileRetainedFiles",self._files)
        self.metrics.set_gauge("filePending",self._pending)

    def _schedule(self, s):
        """活动段仅发送完整刷盘记录；同段网络在途时不能重复入队。"""
        if not s.queued and not s.sending and (s.ack<s.committed or s.sealed):
            s.queued = True
            self._ready.append(s)

    def append(self, event: EvidenceEvent) -> bool:
        """顺序追加完整帧并等待所在批次 fsync；等待释放锁，其他请求可合并刷盘。"""
        with self._condition:
            if self._stopped:
                return False
            try:
                body = event.body
                value = event.to_dict()
                key = hashlib.sha256(json.dumps([value.get("tenantId"),value.get("appId"),value.get("sceneId")],separators=(",",":"),ensure_ascii=False).encode()).hexdigest()
                data = struct.pack(">I",len(body))+hashlib.sha256(body).digest()+body
                stat = os.statvfs(self._directory)
                if (not self._healthy or len(body)>1024*1024 or len(data)>self.options.segment_max_bytes
                        or self._unflushed>=self.options.max_unflushed_records
                        or len(data)>self.options.max_bytes-self._bytes
                        or len(data)>self.options.max_scene_bytes-self._scene_bytes.get(key,0)
                        or stat.f_bavail*stat.f_frsize-len(data)-4096<self.options.min_free_bytes):
                    self.metrics.increment("fileRejected")
                    return False
                s = self._active.get(key)
                if s and s.size+len(data)>self.options.segment_max_bytes:
                    self._seal(s)
                    s = None
                if s is None:
                    if self._files>=self.options.max_files:
                        self.metrics.increment("fileRejected")
                        return False
                    if len(self._active)>=self.options.max_open_files:
                        self._seal(next(iter(self._active.values())))
                    s = _Segment(self._directory/(key+"-"+str(uuid.uuid4())+".active"))
                    fd = os.open(s.path,os.O_CREAT|os.O_EXCL|os.O_WRONLY,0o600)
                    s.stream = os.fdopen(fd,"wb",buffering=0)
                    self._active[key] = s
                    self._segments.add(s)
                    self._files += 1
                    self._sync_directory()
                view = memoryview(data)
                while view:
                    written = s.stream.write(view)
                    if not written:
                        raise OSError("Incomplete segment write")
                    view = view[written:]
                s.size += len(data)
                self._bytes += len(data)
                self._add_scene(key,len(data))
                s.remaining += 1
                s.unsynced += 1
                self._unflushed += 1
                self._pending += 1
                self._dirty.add(s)
                self._usage()
                target = s.size
                while s.committed<target and self._healthy and not self._stopped and not s.quarantined:
                    self._condition.wait()
                if s.committed>=target:
                    self.metrics.increment("filePersisted")
                    return True
                self.metrics.increment("fileRejected")
                return False
            except Exception:
                self._healthy = False
                self.metrics.increment("fileIoErrors")
                self.metrics.increment("fileRejected")
                self._condition.notify_all()
                return False

    def _force(self, s):
        """fsync 成功才发布可发送位置，唤醒等待本地持久化的提交者。"""
        if s.unsynced:
            os.fsync(s.stream.fileno())
            s.committed = s.size
            self._unflushed -= s.unsynced
            s.unsynced = 0
            self._dirty.discard(s)
            self._schedule(s)
            self._condition.notify_all()

    def _seal(self, s):
        """完整刷盘后封口并关闭追加句柄，目录项也持久化。"""
        if s.sealed:
            return
        if not self._healthy:
            raise OSError("Storage state uncertain; preserve original segment")
        self._force(s)
        s.stream.close()
        s.stream = None
        target = s.path.with_suffix(".sealed")
        os.replace(s.path,target)
        s.path = target
        s.sealed = True
        self._active.pop(s.key,None)
        self._sync_directory()
        self._schedule(s)

    def _flush_loop(self):
        """固定周期批量刷盘与时间滚动，不受网络发送速度影响。"""
        while True:
            time.sleep(self.options.flush_interval)
            with self._condition:
                if self._stopped:
                    return
                if not self._healthy:
                    continue
                try:
                    for s in list(self._dirty):
                        self._force(s)
                    now = time.monotonic()
                    for s in list(self._active.values()):
                        if now-s.created>=self.options.segment_roll_interval:
                            self._seal(s)
                except Exception:
                    self._healthy = False
                    self.metrics.increment("fileIoErrors")
                    self._condition.notify_all()

    @staticmethod
    def _frame(stream, offset, limit):
        """一帧是 4 字节大端长度、32 字节摘要、JSON；限制分配大小并校验短读。"""
        if limit-offset<36:
            raise ValueError("Incomplete frame")
        stream.seek(offset)
        header = stream.read(36)
        if len(header)!=36:
            raise ValueError("Incomplete header")
        size = struct.unpack(">I",header[:4])[0]
        if not 1<=size<=1024*1024 or size>limit-offset-36:
            raise ValueError("Invalid frame length")
        body = stream.read(size)
        if len(body)!=size or hashlib.sha256(body).digest()!=header[4:]:
            raise ValueError("Frame checksum mismatch")
        return body

    def _read_checkpoint(self, s):
        """确认文件损坏则从头重投，不猜测向前跳过数据。"""
        path = s.path.with_suffix(".ack")
        if not path.exists():
            return 0
        try:
            if path.is_symlink() or path.stat().st_size!=40:
                raise ValueError("Invalid checkpoint")
            raw = path.read_bytes()
            offset = struct.unpack(">Q",raw[:8])[0]
            if offset>s.size or hashlib.sha256(raw[:8]).digest()!=raw[8:]:
                raise ValueError("Invalid checkpoint")
            return offset
        except Exception:
            self.metrics.increment("fileIoErrors")
            return 0

    def _checkpoint(self, s):
        """批量保存连续确认位置；删除整段前强制保存并同步目录。"""
        if s.ack==s.saved_ack:
            return
        raw = struct.pack(">Q",s.ack)
        tmp = s.path.with_suffix(".acktmp")
        tmp.unlink(missing_ok=True)
        self._write(tmp,raw+hashlib.sha256(raw).digest())
        os.replace(tmp,s.path.with_suffix(".ack"))
        self._sync_directory()
        s.saved_ack = s.ack
        s.checkpoint_count = 0
        s.checkpoint_at = time.monotonic()

    def _reclaim(self, s):
        """只删除全部确认的封口段。先删数据并同步，再删确认文件，重启可识别中间状态。"""
        if not self._healthy:
            raise OSError("Storage state uncertain; restart required")
        self._checkpoint(s)
        s.path.unlink(missing_ok=True)
        self._sync_directory()
        s.path.with_suffix(".ack").unlink(missing_ok=True)
        self._sync_directory()
        self._segments.discard(s)
        self._files -= 1
        self._bytes -= s.size
        self._add_scene(s.key,-s.size)
        self._condition.notify_all()

    def _retry(self, s):
        """失败延后本段，其他段继续；本段内不越过失败事件。"""
        s.due = time.monotonic()+self.options.retry_interval
        self.metrics.increment("fileRetries")
        self._schedule(s)

    def _quarantine(self, s):
        """损坏段整体隔离保留，不删除、不再向后跳过；已接收数据需人工排查。"""
        s.quarantined = True
        if s.stream:
            s.stream.close()
            s.stream = None
        if self._active.get(s.key) is s:
            self._active.pop(s.key)
        self._dirty.discard(s)
        self._unflushed -= s.unsynced
        s.unsynced = 0
        os.replace(s.path,s.path.with_suffix(".bad"))
        self._sync_directory()
        self._segments.discard(s)
        self._pending -= s.remaining
        self.metrics.increment("fileQuarantined")
        self._condition.notify_all()

    def _coordinate(self):
        """全部发送者与刷盘线程退出后才释放目录；关闭超时仍保留独占锁。"""
        workers = []
        try:
            for index in range(self.options.send_workers):
                worker = threading.Thread(target=self._run, name=f"reconcile-segment-send-{index}", daemon=True)
                worker.start()
                workers.append(worker)
            for worker in workers:
                worker.join()
        finally:
            with self._condition:
                self._stopped = True
                self._condition.notify_all()
            for worker in workers:
                worker.join()
            self._flusher.join()
            with self._condition:
                for s in self._segments:
                    if s.stream:
                        s.stream.close()
            self._release()

    def _send_batch(self, events):
        """按整批回调或兼容单条发送返回成功前缀；一条失败即停，不吞掉后续记录。"""
        if self.options.batch_enabled and self._batch_sender is not None:
            count = self._batch_sender(events)
            return count if type(count) is int and 0 <= count <= len(events) else 0
        count = 0
        for event in events:
            if not self._sender(event):
                break
            count += 1
        return count

    def _run(self):
        """持续发送完整刷盘的记录，收到回执推进连续位置，封口且全确认才回收。"""
        try:
            while True:
                with self._condition:
                    if self._stopped:
                        return
                    if not self._healthy:
                        self._condition.wait(.02)
                        continue
                    s = None
                    for _ in range(len(self._ready)):
                        candidate = self._ready.popleft()
                        candidate.queued = False
                        if candidate.due>time.monotonic():
                            self._schedule(candidate)
                            continue
                        s = candidate
                        break
                    if s is None:
                        self._condition.wait(.02)
                        continue
                    if s.sealed and s.ack==s.committed:
                        try:
                            self._reclaim(s)
                        except Exception:
                            self.metrics.increment("fileIoErrors")
                            self._retry(s)
                        self._usage()
                        continue
                    try:
                        events, lengths = [], []
                        offset, body_bytes = s.ack, 0
                        limit = self.options.batch_max_records if self.options.batch_enabled else 1
                        with s.path.open("rb",buffering=0) as stream:
                            while offset < s.committed and len(events) < limit:
                                body = self._frame(stream,offset,s.committed)
                                if events and body_bytes + len(body) > self.options.batch_max_bytes:
                                    break
                                event = EvidenceEvent(strict_loads(body))
                                object.__setattr__(event,"_body",body)
                                events.append(event)
                                lengths.append(36+len(body))
                                body_bytes += len(body)
                                offset += 36+len(body)
                        s.sending = True
                    except Exception:
                        self.metrics.increment("fileIoErrors")
                        try:
                            self._quarantine(s)
                        except Exception:
                            self._healthy = False
                            self._condition.notify_all()
                        self._usage()
                        continue
                try:
                    confirmed = self._send_batch(events)
                except Exception:
                    confirmed = 0
                with self._condition:
                    s.sending = False
                    if not self._healthy:
                        continue  # 不确定的追加可能有未计入长度的尾部，禁止回收。
                    if confirmed:
                        s.ack += sum(lengths[:confirmed])
                        s.remaining -= confirmed
                        s.checkpoint_count += confirmed
                        self._pending -= confirmed
                        self.metrics.increment("fileAcknowledged", confirmed)
                        try:
                            if s.sealed and s.ack==s.committed:
                                self._reclaim(s)
                            else:
                                if s.checkpoint_count>=self.options.checkpoint_records or time.monotonic()-s.checkpoint_at>=self.options.checkpoint_interval:
                                    self._checkpoint(s)
                                if confirmed < len(events):
                                    self._retry(s)
                                else:
                                    s.due = 0
                                    self._schedule(s)
                        except Exception:
                            self.metrics.increment("fileIoErrors")
                            self._retry(s)
                    else:
                        self._retry(s)
                    self._usage()
                    self._condition.notify_all()
        finally:
            with self._condition:
                self._stopped = True
                self._condition.notify_all()


    def flush(self, timeout):
        """主动封口低流量段并等待清空；bad 不能被当作成功。"""
        deadline = time.monotonic()+timeout
        with self._condition:
            try:
                for s in list(self._active.values()):
                    self._seal(s)
            except Exception:
                self.metrics.increment("fileIoErrors")
                return False
            while self._files:
                left = deadline-time.monotonic()
                if left<=0 or self._stopped:
                    return False
                self._condition.wait(left)
            return True

    def close(self, timeout):
        """关闭前刷盘封口，未发送数据保留；超时不提前释放仍在使用的目录锁。"""
        with self._condition:
            if not self._stopped:
                try:
                    for s in list(self._active.values()):
                        self._seal(s)
                except Exception:
                    self._healthy = False
                    self.metrics.increment("fileIoErrors")
                self._stopped = True
                self._condition.notify_all()
        self._thread.join(timeout)
        with self._condition:
            return self._files==0 and not self._thread.is_alive()

    def _release(self):
        """关闭锁文件，管理归属文件保留供重启使用。"""
        if self._lock_file is not None:
            self._lock_file.close()
