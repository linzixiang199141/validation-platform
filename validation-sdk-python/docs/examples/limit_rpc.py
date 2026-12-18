"""限额限次显式采集演示；真实接入时用业务已经计算出的结果替换样例数据。"""
import argparse
import os
from pathlib import Path
from reconcile_sdk.rpc import create_rpc_transport
from reconcile_sdk import Collector, DeliveryMode, DeliveryOptions, EvidencePublisher


def main():
    """从环境取认证，读取同目录配置，输出投递指标；不发布平台规则、不输出敏感正文。"""
    parser = argparse.ArgumentParser(description="限额限次 Python 采集演示")
    parser.add_argument("--request-id", required=True, help="与另一侧一致的业务请求号")
    parser.add_argument("--rule-code", default="daily", help="与另一侧一致的限额规则标识")
    parser.add_argument("--denied", action="store_true", help="演示实际结果 pass=false")
    parser.add_argument("--protocol", choices=["GRPC", "THRIFT"], required=True)
    parser.add_argument("--host", default="127.0.0.1")
    parser.add_argument("--port", type=int, required=True)
    parser.add_argument("--plaintext", action="store_true")
    parser.add_argument("--principal", default="trade-target")
    args = parser.parse_args()
    transport = create_rpc_transport(args.protocol, host=args.host, port=args.port,
        principal=args.principal, secret=os.environ["RECONCILE_RPC_SECRET"], plaintext=args.plaintext)
    with transport, EvidencePublisher(transport, DeliveryOptions(mode=DeliveryMode.SYNC)) as publisher:
        collector = Collector.from_config(Path(__file__).with_name("reconcile.json"), publisher)
        accepted = collector.capture("limit-candidate",
            args=[{"bizRequestNo": args.request_id, "ruleCode": args.rule_code}],
            result={"pass": not args.denied}, context={"usedCount": 2, "limitCount": 3})
        print({"platformAccepted": accepted, "metrics": publisher.metrics.snapshot()})
        if not accepted:
            raise SystemExit(1)


if __name__ == "__main__":
    main()
