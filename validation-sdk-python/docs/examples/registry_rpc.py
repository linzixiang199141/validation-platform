"""通过注册发现上报限额观测；凭据只从环境读取，示例使用同步便于联调。"""
import argparse
import os
from pathlib import Path
from reconcile_sdk import Collector, EvidencePublisher, DeliveryOptions, DeliveryMode
from reconcile_sdk.rpc import DiscoveryOptions, create_rpc_transport


def main():
    """初始化一次发现与投递器，真实业务服务应在应用生命周期内复用。"""
    parser=argparse.ArgumentParser()
    parser.add_argument("--protocol",choices=["GRPC","THRIFT"],default="GRPC")
    parser.add_argument("--plaintext",action="store_true")
    parser.add_argument("--request-id",required=True)
    args=parser.parse_args()
    discovery=DiscoveryOptions(
        type=os.environ["RECONCILE_REGISTRY_TYPE"],
        server_address=os.environ["RECONCILE_REGISTRY_ADDRESS"],
        username=os.getenv("RECONCILE_REGISTRY_USERNAME"),password=os.getenv("RECONCILE_REGISTRY_PASSWORD"),
        token=os.getenv("RECONCILE_REGISTRY_TOKEN"),max_stale_seconds=30,
    )
    with create_rpc_transport(args.protocol,mode="REGISTRY",discovery=discovery,
        principal="trade-target",secret=os.environ["RECONCILE_RPC_SECRET"],plaintext=args.plaintext) as transport:
        with EvidencePublisher(transport,DeliveryOptions(mode=DeliveryMode.SYNC)) as publisher:
            collector=Collector.from_config(Path(__file__).with_name("reconcile.json"),publisher)
            ok=collector.capture("limit-candidate",args=[{"bizRequestNo":args.request_id,"ruleCode":"daily"}],result={"pass":True})
            print({"platformAccepted":ok,"discovery":transport.discovery_status(),"delivery":publisher.metrics.snapshot()})
            if not ok:raise SystemExit(1)

if __name__=="__main__":main()
