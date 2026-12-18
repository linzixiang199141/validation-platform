#!/usr/bin/env python3
"""受控文件补传对照。仅使用临时目录与模拟通道，不连接外部平台，不代表生产压测。"""
from dataclasses import replace
import json
from pathlib import Path
import sys
import tempfile
import threading
import time
sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "validation-sdk-python/src"))
from reconcile_sdk import EvidenceEvent, EvidencePublisher, DeliveryOptions, FileBufferOptions, Receipt, TransportError


class Offline:
    """预先制造已持久化积压，让各方案从相同状态开始补传。"""
    def send(self, event):
        raise TransportError("offline", retryable=True)


class SimulatedTransport:
    """每次通道调用固定 20ms，线程安全统计调用次数与并发峰值。"""
    def __init__(self):
        self.lock = threading.Lock()  # 保护并发计数，不包含等待时间。
        self.calls = 0  # 模拟网络调用次数，不是事件数。
        self.active = 0  # 当前在途调用。
        self.peak = 0  # 最大在途调用。

    def delay(self):
        """固定延迟模拟网络往返，不模拟服务器事务/数据库负载。"""
        with self.lock:
            self.calls += 1
            self.active += 1
            self.peak = max(self.peak, self.active)
        time.sleep(.02)
        with self.lock:
            self.active -= 1

    def send(self, event):
        """单条模式一个事件一次调用。"""
        self.delay()
        return Receipt("case", "ACCEPTED")

    def send_batch(self, events):
        """批量模式一次调用确认多条，保留各事件 ID。"""
        self.delay()
        return {"items": [{"index": i, "eventId": e.to_dict()["eventId"], "errorCode": 0,
            "receipt": {"id": "case", "status": "ACCEPTED"}, "retryable": False}
            for i,e in enumerate(events)]}


def measure(batch, workers):
    """每轮重新持久化相同数量与大小数据；计时仅覆盖重启恢复至全确认删除。"""
    with tempfile.TemporaryDirectory() as directory:
        file = FileBufferOptions(directory, "local.batch.benchmark", min_free_bytes=0,
            segment_roll_interval=60, flush_interval=.001, batch_enabled=batch, send_workers=workers)
        options = DeliveryOptions(attempts=1, file_buffer=file)
        producer = EvidencePublisher(Offline(), options)
        try:
            for index in range(256):
                event = EvidenceEvent.create(app_id="trade", scene_id="LIMIT_"+str(index%4),
                    plan_id="limit", run_id="run", side="CANDIDATE", match_key=str(index),
                    result={"allowed": True}, event_id="event-"+str(index), observed_at=1796810400000)
                if not producer.publish(event):
                    raise RuntimeError("seed persistence failed")
        finally:
            producer.close(2)
        transport = SimulatedTransport()
        started = time.monotonic()
        consumer = EvidencePublisher(transport, options)
        try:
            if not consumer.flush(15):
                raise RuntimeError("buffer did not drain")
            elapsed = time.monotonic()-started
            metrics = consumer.metrics.snapshot()
            if metrics["fileAcknowledged"] != 256 or metrics["fileRetainedFiles"] != 0:
                raise RuntimeError("acknowledgement/reclaim mismatch")
            return {"batch":batch,"workers":workers,"events":256,"calls":transport.calls,
                "peak_in_flight":transport.peak,"seconds":round(elapsed,3)}
        finally:
            consumer.close(2)


if __name__ == "__main__":
    print(json.dumps([measure(False,1),measure(True,1),measure(True,2)],indent=2))
