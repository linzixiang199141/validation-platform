"""门面契约：真实采集、资源所有权、失败隔离与关闭顺序。"""
import json
from pathlib import Path
import tempfile
import threading
import unittest
from unittest.mock import patch
from reconcile_sdk import ReconcileClient, DeliveryOptions, DeliveryMode, Receipt, ConfigurationError


class RecordingTransport:
    """记录固定事件并检查排空发生在关闭之前。"""
    def __init__(self):
        self.events = []
        self.closed = 0

    def send(self, event):
        if self.closed:
            raise AssertionError('closed before delivery')
        self.events.append(event)
        return Receipt('case-1', 'ACCEPTED')

    def close(self):
        self.closed += 1


class ClientTest(unittest.TestCase):
    """测试使用实际 Collector 和 Publisher，不复刻内部算法。"""
    def setUp(self):
        self.directory = tempfile.TemporaryDirectory()
        self.addCleanup(self.directory.cleanup)
        self.path = Path(self.directory.name) / 'reconcile.json'
        self.path.write_text(json.dumps({'bindings': [{
            'bindingId': 'limit', 'appId': 'trade-source', 'sceneId': 'LIMIT_CHECK',
            'planId': 'plan', 'side': 'CANDIDATE', 'correlationMode': 'RULE',
            'keyPaths': {'operation': '/args/0/id'}, 'sampleRate': 1,
        }]}))

    def test_owned_async_drains_before_close_and_freezes_values(self):
        transport = RecordingTransport()
        result = {'pass': True}
        with ReconcileClient.from_config(self.path, transport=transport, own_transport=True) as client:
            self.assertTrue(client.capture('limit', args=[{'id': 'r1'}], result=result))
            result['pass'] = False
        self.assertTrue(transport.events[0].to_dict()['result']['pass'])
        self.assertEqual(1, client.metrics.snapshot()['delivered'])
        self.assertEqual(1, transport.closed)
        self.assertTrue(client.close())
        self.assertEqual(1, transport.closed)
        self.assertFalse(client.capture('limit', args=[{'id': 'r1'}], result={}))

    def test_borrowed_channel_and_bad_capture(self):
        transport = RecordingTransport()
        with ReconcileClient.from_config(self.path, transport=transport,
                delivery=DeliveryOptions(mode=DeliveryMode.SYNC)) as client:
            self.assertFalse(client.capture('limit', args=[{}], result={}))
            self.assertEqual(1, client.metrics.snapshot()['captureFailed'])
            self.assertTrue(client.capture('limit', args=[{'id': 'r1'}], result=True,
                                           event_id='stable-id', observed_at=123))
        self.assertEqual(0, transport.closed)
        self.assertEqual('stable-id', transport.events[0].to_dict()['eventId'])

    def test_invalid_file_releases_owned_but_not_borrowed_channel(self):
        self.path.write_text('{bad')
        for owned in (False, True):
            transport = RecordingTransport()
            with self.assertRaises(ConfigurationError):
                ReconcileClient.from_config(self.path, transport=transport, own_transport=owned)
            self.assertEqual(int(owned), transport.closed)

    def test_http_environment_and_explicit_dependency(self):
        transport = RecordingTransport()
        with patch.dict('os.environ', {'RECONCILE_URL': 'http://localhost:9080', 'RECONCILE_TOKEN': 'not-a-real-token-123'}), \
                patch('reconcile_sdk.client.HttpEvidenceTransport', return_value=transport) as constructor:
            with ReconcileClient.from_config(self.path) as client:
                self.assertTrue(client.capture('limit', args=[{'id': 'r1'}], result=True))
            constructor.assert_called_once_with('http://localhost:9080', 'not-a-real-token-123')
        self.assertEqual(1, transport.closed)

    def test_missing_environment_and_invalid_options_fail_at_startup(self):
        with patch.dict('os.environ', {}, clear=True), self.assertRaises(ConfigurationError):
            ReconcileClient.from_config(self.path)
        for timeout in (-1, 301, float('nan'), True):
            transport = RecordingTransport()
            with self.assertRaises(ConfigurationError):
                ReconcileClient.from_config(self.path, transport=transport, own_transport=True, shutdown_timeout=timeout)
            self.assertEqual(1, transport.closed)

    def test_owned_close_failure_does_not_mask_business_error(self):
        class Broken(RecordingTransport):
            def close(self):
                raise RuntimeError('close failed')
        with self.assertRaisesRegex(ValueError, 'business failed'):
            with ReconcileClient.from_config(self.path, transport=Broken(), own_transport=True):
                raise ValueError('business failed')

    def test_shutdown_timeout_is_not_success(self):
        entered, release = threading.Event(), threading.Event()
        class Blocking(RecordingTransport):
            def send(self, event):
                entered.set()
                release.wait(2)
                return Receipt('case', 'ACCEPTED')
            def close(self):
                super().close()
                release.set()
        transport = Blocking()
        client = ReconcileClient.from_config(self.path, transport=transport, own_transport=True, shutdown_timeout=0)
        self.addCleanup(release.set)
        client.capture('limit', args=[{'id': 'r1'}], result=True)
        self.assertTrue(entered.wait(1))
        self.assertFalse(client.close())
        self.assertFalse(client.close())
        self.assertEqual(1, transport.closed)
