"""真实文件持久化测试：覆盖故障恢复、崩溃、独占、配额和冻结快照。"""
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import threading
import time
import unittest
import uuid
from reconcile_sdk import (EvidenceEvent, Receipt, EvidencePublisher, DeliveryOptions,
    FileBufferOptions, FileOverflowPolicy, OverflowPolicy, DeliveryMode, TransportError, ConfigurationError)


class Transport:
    """把测试闭包适配成通道，避免访问外部网络。"""
    def __init__(self, send):
        self.send = send  # 每次发送使用已冻结事件。


def offline(event):
    """模拟网络故障，事件应保留。"""
    raise TransportError("offline", retryable=True)


def event(name="event"):
    """固定 ID/时间，便于验证重启没有重新采集。"""
    return EvidenceEvent.create(app_id="trade",scene_id="LIMIT_CHECK",plan_id="limit",run_id="run",
        side="CANDIDATE",match_key="request1",result={"used":2},event_id=name,observed_at=1796810400000)


class FileBufferTest(unittest.TestCase):
    """所有操作都限定在 TemporaryDirectory。"""
    def setUp(self):
        self.directory = tempfile.TemporaryDirectory()  # 独立目录防止互相补传。
        self.publishers = []  # 失败也按顺序关闭后台线程。

    def tearDown(self):
        for p in self.publishers:
            p.close(1)
        self.directory.cleanup()

    def publisher(self, send=offline, **options):
        """创建可短时间观察重试的文件 Publisher。"""
        file = FileBufferOptions(self.directory.name,"local.platform.trade.instance1",min_free_bytes=0,
                                 retry_interval=0.1,segment_roll_interval=.1,**options)
        p = EvidencePublisher(Transport(send),DeliveryOptions(attempts=1,file_buffer=file))
        self.publishers.append(p)
        return p

    def until(self, check):
        """有界等待状态变化，防止测试无限挂起。"""
        deadline = time.monotonic()+3
        while not check() and time.monotonic()<deadline:
            time.sleep(.01)
        self.assertTrue(check())

    def test_restart_preserves_event_bytes(self):
        p=self.publisher(); original=event()
        self.assertTrue(p.publish(original)); self.until(lambda:p.metrics.snapshot()["fileRetries"]>0)
        self.assertFalse(p.close(1))
        received=[]
        p=self.publisher(lambda e:(received.append(e.body) or Receipt("case","DUPLICATE")))
        self.assertTrue(p.flush(2)); self.assertEqual([original.body],received)
        self.assertEqual(1,p.metrics.snapshot()["fileRecovered"])
        self.assertEqual(0,p.metrics.snapshot()["fileBufferedBytes"])

    def test_quota_and_direct_send(self):
        p=self.publisher(max_files=1)
        self.assertTrue(p.publish(event("one"))); time.sleep(.15); self.assertFalse(p.publish(event("two")))
        self.assertEqual(1,p.metrics.snapshot()["fileRetainedFiles"]); p.close(1)
        seen=[]
        def send(e):
            if e.to_dict()["eventId"]=="one":
                return offline(e)
            seen.append(e); return Receipt("case","ACCEPTED")
        p=self.publisher(send,max_files=1,overflow=FileOverflowPolicy.DIRECT_SEND)
        self.assertTrue(p.publish(event("direct"))); self.until(lambda:len(seen)==1)
        self.assertEqual(1,p.metrics.snapshot()["fileDirectQueued"])
        self.assertEqual(0,p.metrics.snapshot()["callerRuns"])

    def test_exclusive_lock_and_identity(self):
        p=self.publisher()
        with self.assertRaises(ConfigurationError): self.publisher()
        p.close(1)
        with self.assertRaises(ConfigurationError):
            EvidencePublisher(Transport(offline),DeliveryOptions(file_buffer=FileBufferOptions(self.directory.name,"wrong")))

    def test_bad_and_partial_records_retained(self):
        p=self.publisher(); self.assertTrue(p.publish(event())); p.close(1)
        for path in Path(self.directory.name).glob("*.sealed"): path.write_bytes(b"bad")
        (Path(self.directory.name)/("0"*64+"-"+str(uuid.uuid4())+".bad")).write_bytes(b"x")
        p=self.publisher(lambda e:Receipt("case","ACCEPTED"))
        self.until(lambda:p.metrics.snapshot()["fileQuarantined"]==2)
        self.assertTrue(p.publish(event("healthy")))
        self.until(lambda:p.metrics.snapshot()["fileAcknowledged"]==1)
        self.assertFalse(p.flush(.05)); self.assertEqual(4,p.metrics.snapshot()["fileBufferedBytes"])

    def test_slow_sender_keeps_lock_until_exit(self):
        entered=threading.Event(); release=threading.Event()
        def send(e):
            entered.set(); release.wait(2); return Receipt("case","ACCEPTED")
        p=self.publisher(send)
        try:
            self.assertTrue(p.publish(event())); self.assertTrue(entered.wait(1))
            self.assertFalse(p.close(0))
            with self.assertRaises(ConfigurationError): self.publisher()
        finally:
            release.set(); p.close(2)
        self.publisher()

    def test_disk_reserve_and_invalid_options(self):
        opts=FileBufferOptions(self.directory.name,"local.platform.trade.instance1",min_free_bytes=2**63-1)
        p=EvidencePublisher(Transport(offline),DeliveryOptions(file_buffer=opts));self.publishers.append(p)
        self.assertFalse(p.publish(event())); self.assertEqual(1,p.metrics.snapshot()["fileRejected"])
        with self.assertRaises(ConfigurationError): DeliveryOptions(mode=DeliveryMode.SYNC,file_buffer=opts)

    def test_invalid_receipt_does_not_delete_or_starve(self):
        p=self.publisher(lambda e:Receipt("","ACCEPTED") if e.to_dict()["eventId"]=="poison" else Receipt("case","ACCEPTED"))
        p.publish(event("poison")); time.sleep(.15); p.publish(event("healthy"))
        self.until(lambda:p.metrics.snapshot()["fileAcknowledged"]==1 and p.metrics.snapshot()["fileRetainedFiles"]==1)
        self.assertEqual(1,p.metrics.snapshot()["fileRetainedFiles"])

    def test_process_crash_recovery(self):
        code="""import os,sys
from reconcile_sdk import *
class T:
 def send(self,event): raise TransportError('offline',retryable=True)
o=FileBufferOptions(sys.argv[1],'local.platform.trade.instance1',min_free_bytes=0)
p=EvidencePublisher(T(),DeliveryOptions(file_buffer=o))
e=EvidenceEvent.create(app_id='trade',scene_id='LIMIT_CHECK',plan_id='limit',run_id='run',side='CANDIDATE',match_key='key',result=True,event_id='crash',observed_at=1796810400000)
os._exit(0 if p.publish(e) else 2)
"""
        child=subprocess.run([sys.executable,"-c",code,self.directory.name],timeout=10)
        self.assertEqual(0,child.returncode)
        p=self.publisher(lambda e:Receipt("case","ACCEPTED"))
        self.assertTrue(p.flush(2));self.assertEqual(1,p.metrics.snapshot()["fileRecovered"])

    def test_concurrent_append_respects_quota(self):
        """并发写入被串行保护，额度内事件可在重启后完整回收。"""
        from concurrent.futures import ThreadPoolExecutor
        p=self.publisher(max_files=10,max_bytes=4096)
        with ThreadPoolExecutor(max_workers=8) as pool:
            accepted=list(pool.map(lambda i:p.publish(event("concurrent"+str(i))),range(50)))
        count=sum(accepted)
        self.assertGreater(count,1);self.assertLess(count,50)
        self.assertEqual(50-count,p.metrics.snapshot()["fileRejected"])
        self.assertLessEqual(p.metrics.snapshot()["fileBufferedBytes"],4096)
        p.close(1);p=self.publisher(lambda e:Receipt("case","ACCEPTED"))
        self.assertTrue(p.flush(2));self.assertEqual(count,p.metrics.snapshot()["fileRecovered"])

    def test_many_events_share_segment_and_rotate_at_boundary(self):
        """按大小切割，100 条事件只产生少量段；同一段里的记录没有跨文件拆分。"""
        p=self.publisher(segment_max_bytes=4096)
        from concurrent.futures import ThreadPoolExecutor
        with ThreadPoolExecutor(max_workers=16) as pool:
            self.assertTrue(all(pool.map(lambda i:p.publish(event(str(i))),range(100))))
        self.assertLess(p.metrics.snapshot()["fileRetainedFiles"],20)
        self.assertGreater(p.metrics.snapshot()["fileRetainedFiles"],1)
        paths=list(Path(self.directory.name).glob("*.sealed"))+list(Path(self.directory.name).glob("*.active"))
        self.assertTrue(all(path.stat().st_size<=4096 for path in paths))
        p.close(1)
        received=[]
        p=self.publisher(lambda e:(received.append(e.to_dict()["eventId"]) or Receipt("case","ACCEPTED")))
        self.assertTrue(p.flush(3));self.assertEqual(100,len(set(received)))
        self.assertFalse(list(Path(self.directory.name).glob("*.sealed")))
        self.assertFalse(list(Path(self.directory.name).glob("*.ack")))

    def test_checkpoint_resume_and_failure_does_not_advance(self):
        """确认位置持久化后只恢复剩余事件，失败不能跳过同段后面的事件。"""
        seen=[]
        def send(e):
            name=e.to_dict()["eventId"];seen.append(name)
            if name=="second": return offline(e)
            return Receipt("case","ACCEPTED")
        p=self.publisher(send,checkpoint_records=1)
        for name in ("first","second","third"): self.assertTrue(p.publish(event(name)))
        self.until(lambda:p.metrics.snapshot()["fileRetries"]>0)
        self.assertNotIn("third",seen);p.close(1)
        recovered=[]
        p=self.publisher(lambda e:(recovered.append(e.to_dict()["eventId"]) or Receipt("case","ACCEPTED")))
        self.assertTrue(p.flush(2));self.assertEqual(["second","third"],recovered)
        self.assertEqual(2,p.metrics.snapshot()["fileRecovered"])

    def test_scene_isolation_and_open_handle_limit(self):
        """相同 sceneId 的不同租户独立分组；最多打开一个追加句柄。"""
        p=self.publisher(max_open_files=1)
        for tenant in ("tenantA","tenantB"):
            value=event(tenant).to_dict();value["tenantId"]=tenant
            self.assertTrue(p.publish(EvidenceEvent(value)))
        paths=list(Path(self.directory.name).glob("*.active"))
        self.assertEqual(1,len(paths));self.assertEqual(2,p.metrics.snapshot()["fileRetainedFiles"])
        self.assertEqual(2,len({path.name[:64] for path in Path(self.directory.name).iterdir() if not path.name.startswith(".")}))

    def test_legacy_directory_rejected_without_deletion(self):
        """格式不兼容不能静默忽略旧 pending 数据。"""
        root=Path(self.directory.name)
        (root/".identity").write_text("reconcile-python-file-v1\nlocal.platform.trade.instance1")
        original=root/(str(uuid.uuid4())+".pending");original.write_bytes(b"original")
        with self.assertRaises(ConfigurationError):self.publisher()
        self.assertEqual(b"original",original.read_bytes())

    def test_group_fsync_and_send_before_roll(self):
        """并发采集共享 fsync；活动段未封口时已经持续上报，不能等待写满。"""
        from unittest.mock import patch
        from concurrent.futures import ThreadPoolExecutor
        p=self.publisher(segment_max_bytes=100*1024*1024)
        p.close(1)
        received=[]
        opts=FileBufferOptions(self.directory.name,"local.platform.trade.instance1",min_free_bytes=0,
            flush_interval=.05,segment_roll_interval=60)
        p=EvidencePublisher(Transport(lambda e:(received.append(e.body) or Receipt("case","ACCEPTED"))),DeliveryOptions(file_buffer=opts))
        self.publishers.append(p)
        real_sync=os.fsync
        with patch("reconcile_sdk.file_buffer.os.fsync",wraps=real_sync) as sync:
            with ThreadPoolExecutor(max_workers=20) as pool:
                self.assertTrue(all(pool.map(lambda i:p.publish(event(str(i))),range(100))))
            self.until(lambda:len(received)==100)
            self.assertLess(sync.call_count,30)
        self.assertEqual(1,len(list(Path(self.directory.name).glob("*.active"))))
        self.assertEqual(1,p.metrics.snapshot()["fileRetainedFiles"])
        self.assertTrue(p.flush(2))
        self.assertEqual(0,p.metrics.snapshot()["fileRetainedFiles"])

    def test_append_waits_for_disk_confirmation_and_fsync_error_is_not_success(self):
        """force 失败绝不能给调用者虚假持久成功，残留段不能直接删除。"""
        from unittest.mock import patch
        p=self.publisher()
        with patch("reconcile_sdk.file_buffer.os.fsync",side_effect=OSError("disk failure")):
            self.assertFalse(p.publish(event()))
        self.assertEqual(0,p.metrics.snapshot()["filePersisted"])
        self.assertGreater(p.metrics.snapshot()["fileIoErrors"],0)
        self.assertFalse(p.publish(event("later")))

    def test_partial_tail_retained_and_other_scene_continues(self):
        """截断段完整保留为 bad，其他场景仍发送；不能忽略不完整尾部当清空。"""
        p=self.publisher();self.assertTrue(p.publish(event("kept")));p.close(1)
        path=next(Path(self.directory.name).glob("*.sealed"))
        with path.open("ab") as out:out.write(b"\x00\x00")
        p=self.publisher(lambda e:Receipt("case","ACCEPTED"))
        self.assertEqual(1,p.metrics.snapshot()["fileQuarantined"])
        value=event("other").to_dict();value["sceneId"]="OTHER_SCENE"
        self.assertTrue(p.publish(EvidenceEvent(value)))
        self.until(lambda:p.metrics.snapshot()["fileAcknowledged"]==1)
        self.assertFalse(p.flush(.2));self.assertTrue(list(Path(self.directory.name).glob("*.bad")))

    def test_corrupted_checkpoint_replays_without_skipping(self):
        """确认文件损坏只增加重复，不能跳过未发送数据。"""
        def send(e):
            return Receipt("case","ACCEPTED") if e.to_dict()["eventId"]=="first" else offline(e)
        p=self.publisher(send,checkpoint_records=1)
        self.assertTrue(p.publish(event("first")));self.assertTrue(p.publish(event("second")))
        self.until(lambda:p.metrics.snapshot()["fileRetries"]>0);p.close(1)
        for path in Path(self.directory.name).glob("*.ack"):path.write_bytes(b"broken")
        seen=[]
        p=self.publisher(lambda e:(seen.append(e.to_dict()["eventId"]) or Receipt("case","ACCEPTED")))
        self.assertTrue(p.flush(2));self.assertEqual(["first","second"],seen)

    def test_delete_failure_preserves_confirmed_segment_until_retry(self):
        """删除失败时保留分段，重试回收不伪造丢失，也不重复推进确认计数。"""
        from unittest.mock import patch
        p=self.publisher();self.assertTrue(p.publish(event()));p.close(1)
        unlink=Path.unlink
        def fail_segment(path,*args,**kwargs):
            if path.suffix==".sealed":raise OSError("delete denied")
            return unlink(path,*args,**kwargs)
        with patch.object(Path,"unlink",fail_segment):
            p=self.publisher(lambda e:Receipt("case","ACCEPTED"))
            self.until(lambda:p.metrics.snapshot()["fileAcknowledged"]==1)
            self.assertFalse(p.flush(.15));self.assertTrue(list(Path(self.directory.name).glob("*.sealed")))
        self.assertTrue(p.flush(2));self.assertEqual(1,p.metrics.snapshot()["fileAcknowledged"])

    def test_partial_append_io_error_does_not_reclaim_uncertain_tail(self):
        """发生短写后即使前面的事件全部成功，也不能按旧长度删除包含不确定尾部的段。"""
        p=self.publisher();self.assertTrue(p.publish(event("first")))
        segment=next(iter(p._file._active.values()))
        original=segment.stream
        class PartialWrite:
            """只写部分正文再报 IO 错误，模拟磁盘故障。"""
            def write(self,data):
                original.write(data[:3]);raise OSError("partial disk write")
            def close(self):original.close()
            def fileno(self):return original.fileno()
        with p._file._condition:segment.stream=PartialWrite()
        self.assertFalse(p.publish(event("partial")))
        self.assertFalse(p.close(1))
        self.assertTrue(segment.path.exists())
        p=self.publisher(lambda e:Receipt("case","ACCEPTED"))
        self.assertEqual(1,p.metrics.snapshot()["fileQuarantined"])
        self.assertFalse(p.flush(.05))
