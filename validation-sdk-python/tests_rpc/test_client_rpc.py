"""可选 RPC 门面复用原工厂；核心 HTTP 测试无需安装这些依赖。"""
from pathlib import Path
import unittest
from unittest.mock import patch
from reconcile_sdk import ReconcileClient, Receipt, DeliveryOptions, DeliveryMode


class RpcClientTest(unittest.TestCase):
    def test_rpc_factory_passes_registry_options_and_owns_channel(self):
        """门面不改变注册发现选项、协议和重试层级。"""
        path = Path(__file__).resolve().parents[1] / 'docs/examples/reconcile.json'
        class Channel:
            closed = False
            def send(self, event): return Receipt('case', 'ACCEPTED')
            def close(self): self.closed = True
        channel = Channel()
        marker = object()
        with patch('reconcile_sdk.rpc.create_rpc_transport', return_value=channel) as factory:
            with ReconcileClient.from_rpc_config(path, 'GRPC', mode='REGISTRY', discovery=marker,
                    principal='trade-target', secret='not-a-real-secret-123',
                    delivery=DeliveryOptions(mode=DeliveryMode.SYNC)) as client:
                self.assertTrue(client.capture('limit-candidate', args=[{'bizRequestNo':'r1','ruleCode':'daily'}], result={'pass':True}))
            self.assertEqual('REGISTRY', factory.call_args.kwargs['mode'])
            self.assertIs(marker, factory.call_args.kwargs['discovery'])
            self.assertNotIn('delivery', factory.call_args.kwargs)
        self.assertTrue(channel.closed)
