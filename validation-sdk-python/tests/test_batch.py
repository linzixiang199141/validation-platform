"""批量线协议与文件补传边界；本地模拟 HTTP 不连接真实平台。"""
import copy
import json
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import tempfile
import threading
import time
import unittest
from pathlib import Path
from reconcile_sdk import EvidencePublisher, DeliveryOptions, FileBufferOptions, Receipt, TransportError
from reconcile_sdk.transport import HttpEvidenceTransport
from reconcile_sdk.batch import confirmed_prefix
from test_file_buffer import event, Transport, offline


def response(events, prefix=None):
    """构造有序回执；prefix 后第一项失败，其余未尝试。"""
    prefix = len(events) if prefix is None else prefix
    return {"items": [{"index": i, "eventId": e.to_dict()["eventId"],
        "errorCode": 0 if i < prefix else 503 if i == prefix else 424,
        "receipt": {"id": "case", "status": "ACCEPTED"} if i < prefix else None,
        "retryable": i >= prefix} for i,e in enumerate(events)]}


class BatchTest(unittest.TestCase):
    """不依赖真实 MQ/数据库，确认每条回执、并发上限和重启位置。"""
    def test_partial_batch_checkpoint_and_recovery(self):
        with tempfile.TemporaryDirectory() as directory:
            options = DeliveryOptions(attempts=1, file_buffer=FileBufferOptions(directory,"batch.test",
                min_free_bytes=0, segment_roll_interval=60, checkpoint_records=1, retry_interval=3600))
            p = EvidencePublisher(Transport(offline), options)
            try:
                for i in range(8): self.assertTrue(p.publish(event("batch-"+str(i))))
            finally: p.close(1)
            class Partial:
                """首次批次确认三条，后缀保留。"""
                calls = []
                def send(self, e): raise AssertionError("native batch expected")
                def send_batch(self, events):
                    self.calls.append(events)
                    return response(events,3)
            transport = Partial()
            p = EvidencePublisher(transport, options)
            try:
                deadline=time.monotonic()+2
                while p.metrics.snapshot()["fileAcknowledged"]!=3 and time.monotonic()<deadline: time.sleep(.01)
                self.assertEqual(3,p.metrics.snapshot()["fileAcknowledged"])
                self.assertEqual(5,p.metrics.snapshot()["filePending"])
                self.assertEqual(1,p.metrics.snapshot()["fileRetainedFiles"])
                self.assertEqual(8,len(transport.calls[0]))
            finally: p.close(1)
            seen=[]
            p=EvidencePublisher(Transport(lambda e: (seen.append(e.to_dict()["eventId"]) or Receipt("case","DUPLICATE"))),options)
            try:
                self.assertTrue(p.flush(2))
                self.assertEqual(["batch-"+str(i) for i in range(3,8)],seen)
            finally: p.close(1)

    def test_receipt_requires_all_indices_ids_and_statuses(self):
        events=[event("same"),event("same")]
        self.assertEqual(2,confirmed_prefix(events,response(events)))
        self.assertEqual(1,confirmed_prefix(events,response(events,1)))
        bad=[]
        value=response(events); value["items"].pop(); bad.append(value)
        value=response(events); value["items"][0].pop("index"); bad.append(value)
        value=response(events); value["items"][1]["eventId"]="wrong"; bad.append(value)
        value=response(events); value["items"][1]["errorCode"]=False; bad.append(value)
        value=response(events,0); value["items"][1]=response(events)["items"][1]; bad.append(value)
        for value in bad:
            with self.assertRaises(TransportError): confirmed_prefix(events,value)

    def test_native_http_batch_request_and_invalid_tail(self):
        expected=[event("one"),event("two")]
        seen=[]; invalid=threading.Event()
        class Handler(BaseHTTPRequestHandler):
            """模拟逐条回执，不输出凭据或正文。"""
            def do_POST(self):
                seen.append((self.path,self.headers.get("Authorization"),json.loads(self.rfile.read(int(self.headers["Content-Length"])))))
                value=response(expected)
                if invalid.is_set(): value["items"].pop()
                body=json.dumps(value).encode()
                self.send_response(200); self.send_header("Content-Length",str(len(body))); self.end_headers(); self.wfile.write(body)
            def log_message(self,*args): pass
        server=ThreadingHTTPServer(("127.0.0.1",0),Handler)
        thread=threading.Thread(target=server.serve_forever,daemon=True); thread.start()
        try:
            transport=HttpEvidenceTransport("http://127.0.0.1:"+str(server.server_port),"batch-test-token-123")
            self.assertEqual(2,confirmed_prefix(expected,transport.send_batch(expected)))
            self.assertEqual("/evidence/batch",seen[0][0])
            self.assertEqual("Bearer batch-test-token-123",seen[0][1])
            self.assertEqual([e.to_dict() for e in expected],seen[0][2]["events"])
            invalid.set()
            with self.assertRaises(TransportError): transport.send_batch(expected)
        finally: server.shutdown(); server.server_close(); thread.join()

    def test_fixed_concurrency_and_same_segment_exclusion(self):
        with tempfile.TemporaryDirectory() as directory:
            options=DeliveryOptions(attempts=1,file_buffer=FileBufferOptions(directory,"batch.parallel",min_free_bytes=0,
                segment_roll_interval=60,send_workers=2,batch_max_records=2))
            p=EvidencePublisher(Transport(offline),options)
            try:
                for i in range(12):
                    from reconcile_sdk import EvidenceEvent
                    raw=event(str(i)).to_dict(); raw["sceneId"]="scene"+str(i%3)
                    self.assertTrue(p.publish(EvidenceEvent(raw)))
            finally: p.close(1)
            release=threading.Event(); entered=threading.Event(); lock=threading.Lock()
            active=set(); peak=[0]; overlap=[]; batches=[]
            class Parallel:
                """每个文件只有一个在途批次，阻塞以观察并发峰值。"""
                def send(self,e): raise AssertionError("native expected")
                def send_batch(self,events):
                    scene=events[0].to_dict()["sceneId"]
                    with lock:
                        if scene in active: overlap.append(scene)
                        active.add(scene); peak[0]=max(peak[0],len(active)); batches.append(len(events))
                        if len(active)==2: entered.set()
                    release.wait(2)
                    with lock: active.remove(scene)
                    return response(events)
            p=EvidencePublisher(Parallel(),options)
            try:
                self.assertTrue(entered.wait(1)); self.assertEqual(2,peak[0]); release.set()
                self.assertTrue(p.flush(2)); self.assertEqual([],overlap)
                self.assertEqual([2]*6,sorted(batches))
            finally: release.set(); p.close(1)

    def test_byte_cap_and_oversized_single(self):
        with tempfile.TemporaryDirectory() as directory:
            options=DeliveryOptions(attempts=1,file_buffer=FileBufferOptions(directory,"batch.bytes",min_free_bytes=0,
                segment_roll_interval=60,batch_max_bytes=1024))
            from reconcile_sdk import EvidenceEvent
            events=[]
            for i in range(3):
                raw=event(str(i)).to_dict(); raw["result"]={"payload":"x"*(1500 if i==1 else 100)}
                events.append(EvidenceEvent(raw))
            p=EvidencePublisher(Transport(offline),options)
            try:
                for e in events: self.assertTrue(p.publish(e))
            finally: p.close(1)
            sizes=[]
            class Receiver:
                def send(self,e): raise AssertionError()
                def send_batch(self,events): sizes.append((len(events),sum(len(e.body) for e in events))); return response(events)
            p=EvidencePublisher(Receiver(),options)
            try:
                self.assertTrue(p.flush(2)); self.assertEqual(3,len(sizes))
                self.assertTrue(all(count==1 or size<=1024 for count,size in sizes))
            finally: p.close(1)

    def test_close_retains_lock_until_every_sender_exits(self):
        from reconcile_sdk import EvidenceEvent, ConfigurationError
        with tempfile.TemporaryDirectory() as directory:
            options=DeliveryOptions(attempts=1,file_buffer=FileBufferOptions(directory,"batch.lock",min_free_bytes=0,
                segment_roll_interval=60,send_workers=2))
            p=EvidencePublisher(Transport(offline),options)
            try:
                for scene in ("one","two"):
                    raw=event(scene).to_dict();raw["sceneId"]=scene
                    self.assertTrue(p.publish(EvidenceEvent(raw)))
            finally: p.close(1)
            entered=[threading.Event(),threading.Event()]
            release=[threading.Event(),threading.Event()]
            def send(e):
                index=0 if e.to_dict()["sceneId"]=="one" else 1
                entered[index].set();release[index].wait(3)
                return Receipt("case","ACCEPTED")
            p=EvidencePublisher(Transport(send),options)
            try:
                self.assertTrue(all(item.wait(1) for item in entered))
                self.assertFalse(p.close(.01))
                release[0].set()
                time.sleep(.05)
                with self.assertRaises(ConfigurationError):
                    EvidencePublisher(Transport(offline),options)
                release[1].set()
                p._file._thread.join(2)
                self.assertFalse(p._file._thread.is_alive())
                replacement=EvidencePublisher(Transport(offline),options)
                replacement.close(1)
            finally:
                for item in release: item.set()
                p._file._thread.join(2)

    def test_disabled_batch_uses_original_single_protocol(self):
        with tempfile.TemporaryDirectory() as directory:
            options=DeliveryOptions(attempts=1,file_buffer=FileBufferOptions(directory,"batch.disabled",min_free_bytes=0,
                batch_enabled=False))
            seen=[]
            class Receiver:
                """兼容旧服务端时，即使通道支持批量也只能调用单条入口。"""
                def send(self,e): seen.append(e.body); return Receipt("case","ACCEPTED")
                def send_batch(self,events): raise AssertionError("batch must be disabled")
            p=EvidencePublisher(Receiver(),options)
            try:
                self.assertTrue(p.publish(event()));self.assertTrue(p.flush(2));self.assertEqual(1,len(seen))
            finally: p.close(1)
