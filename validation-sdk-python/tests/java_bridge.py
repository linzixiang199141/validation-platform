"""由Java集成测试启动的Python进程；真实SDK采集并通过HTTP提交，输出脱敏回执供断言。"""
import json
from pathlib import Path
import sys
from reconcile_sdk import Collector, DeliveryMode, DeliveryOptions, EvidenceEvent, EvidencePublisher, HttpEvidenceTransport, TransportError


def main(job_path: str, output_path: str):
    """从临时文件读取测试配置；认证信息不放命令行，结果文件不包含令牌。"""
    job=json.loads(Path(job_path).read_text())
    transport=HttpEvidenceTransport(job["url"],job["token"])
    results=[]
    with EvidencePublisher(transport,DeliveryOptions(mode=DeliveryMode.SYNC)) as publisher:
        collector=Collector(job["bindings"],publisher)
        for task in job["tasks"]:
            event=collector.prepare(task["binding"],args=[task["args"]],result=task["result"],context=task["context"],event_id=task["eventId"])
            receipt=transport.send(event)
            record={"name":task["name"],"id":receipt.id,"status":receipt.status,"matchKey":event.to_dict()["matchKey"]}
            if task.get("duplicate"):
                record["duplicate"]=transport.send(event).status
                altered=event.to_dict();altered["result"]={"pass":False}
                try:transport.send(EvidenceEvent(altered))
                except TransportError as error:record["conflictStatus"]=error.status
                else:raise AssertionError("Changed duplicate accepted")
            results.append(record)
        # 正常请求字节已校验；认证失败也经过同一个真实HTTP接收入口。
        try:HttpEvidenceTransport(job["url"],"invalid-application-token").send(event)
        except TransportError as error:
            if error.status!=401:raise
        else:raise AssertionError("Invalid credential accepted")
    Path(output_path).write_text(json.dumps(results,ensure_ascii=False))

if __name__ == "__main__":main(*sys.argv[1:])
