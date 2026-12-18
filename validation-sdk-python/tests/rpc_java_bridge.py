"""由Java集成测试启动的Python进程；真实SDK采集并通过RPC提交，输出脱敏回执供断言。"""
import json
from pathlib import Path
import sys
from tempfile import TemporaryDirectory
from reconcile_sdk import ReconcileClient
from reconcile_sdk.rpc import create_rpc_transport, DiscoveryOptions
from reconcile_sdk import Collector, DeliveryMode, DeliveryOptions, EvidenceEvent, EvidencePublisher, HttpEvidenceTransport, TransportError


def main(job_path: str, output_path: str):
    """从临时文件读取测试配置；认证信息不放命令行，结果文件不包含令牌。"""
    job=json.loads(Path(job_path).read_text())
    def transport_for(secret):
        options=dict(principal=job["principal"],secret=secret,plaintext=True)
        if job.get("registryType"):
            options.update(mode="REGISTRY",discovery=DiscoveryOptions(type=job["registryType"],server_address=job["registryAddress"]))
        else:
            options.update(host=job["host"],port=job["port"])
        return create_rpc_transport(job["protocol"],**options)
    # 新门面通过独立生命周期的真实RPC通道提交；后续底层重发必须得到DUPLICATE。
    with TemporaryDirectory() as directory:
        config=Path(directory)/"reconcile.json"
        config.write_text(json.dumps({"bindings":job["bindings"]}))
        options=dict(principal=job["principal"],secret=job["secret"],plaintext=True)
        if job.get("registryType"):
            options.update(mode="REGISTRY",discovery=DiscoveryOptions(type=job["registryType"],server_address=job["registryAddress"]))
        else:
            options.update(host=job["host"],port=job["port"])
        with ReconcileClient.from_rpc_config(config,job["protocol"],delivery=DeliveryOptions(mode=DeliveryMode.SYNC),**options) as client:
            for task in job["tasks"]:
                if not client.capture(task["binding"],args=[task["args"]],result=task["result"],context=task["context"],event_id=task["eventId"]):
                    raise AssertionError("Facade capture failed")
            if client.metrics.snapshot()["delivered"]!=len(job["tasks"]):
                raise AssertionError("Facade receipt mismatch")
    transport=transport_for(job["secret"])
    results=[]
    with EvidencePublisher(transport,DeliveryOptions(mode=DeliveryMode.SYNC)) as publisher:
        collector=Collector(job["bindings"],publisher)
        for task in job["tasks"]:
            event=collector.prepare(task["binding"],args=[task["args"]],result=task["result"],context=task["context"],event_id=task["eventId"])
            receipt=transport.send(event)
            if receipt.status != "DUPLICATE": raise AssertionError("Facade did not persist the same event")
            record={"name":task["name"],"id":receipt.id,"status":receipt.status,"matchKey":event.to_dict()["matchKey"]}
            if task.get("duplicate"):
                record["duplicate"]=transport.send(event).status
                altered=event.to_dict();altered["result"]={"pass":False}
                try:transport.send(EvidenceEvent(altered))
                except TransportError as error:record["conflictStatus"]=error.status
                else:raise AssertionError("Changed duplicate accepted")
            results.append(record)
        # 正常请求字节已校验；认证失败也经过同一个真实RPC接收入口。
        try:
            with transport_for("invalid-rpc-signature-secret") as invalid:
                invalid.send(event)
        except TransportError as error:
            if error.status!=401:raise
        else:raise AssertionError("Invalid credential accepted")
    transport.close()
    Path(output_path).write_text(json.dumps(results,ensure_ascii=False))

if __name__ == "__main__":main(*sys.argv[1:])
