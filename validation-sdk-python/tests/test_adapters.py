"""真实采集门面与模拟 ASGI 协议交互，验证采集不改变业务语义。"""
import asyncio
import json
from pathlib import Path
import tempfile
import unittest
from reconcile_sdk import ReconcileClient, DeliveryOptions, DeliveryMode, Receipt
from reconcile_sdk.adapters import observe, CaptureASGI, HttpRoute


class Transport:
    def __init__(self):
        self.events = []
    def send(self, event):
        self.events.append(event.to_dict())
        return Receipt("case", "ACCEPTED")


class AdapterTest(unittest.TestCase):
    def setUp(self):
        self.directory = tempfile.TemporaryDirectory()
        self.addCleanup(self.directory.cleanup)
        path = Path(self.directory.name) / "reconcile.json"
        path.write_text(json.dumps({"bindings": [{"bindingId": "limit", "appId": "trade-source",
            "sceneId": "LIMIT_CHECK", "planId": "limit-onboarding", "side": "CANDIDATE",
            "correlationMode": "RULE", "keyPaths": {"operation": "/args/0/id"}}]}))
        self.transport = Transport()
        self.client = ReconcileClient.from_config(path, transport=self.transport,
                                                  delivery=DeliveryOptions(mode=DeliveryMode.SYNC))
        self.addCleanup(self.client.close)

    def test_public_component_sync_async_and_errors(self):
        project = lambda args, kwargs, result: dict(args=[args[0]], result=result)
        @observe(self.client, "limit", project=project)
        def check(request):
            return {"pass": True}
        result = check({"id": "r1"})
        self.assertEqual({"pass": True}, result)
        self.assertEqual(result, self.transport.events[0]["result"])
        @observe(self.client, "limit", project=project)
        async def check_async(request):
            return {"pass": False}
        self.assertFalse(asyncio.run(check_async({"id": "r2"}))["pass"])
        error = ValueError("business failed")
        @observe(self.client, "limit", project=project)
        def broken(request):
            raise error
        with self.assertRaises(ValueError) as caught:
            broken({"id": "r3"})
        self.assertIs(error, caught.exception)
        self.assertEqual(2, len(self.transport.events))

    def test_projection_failure_does_not_change_return(self):
        @observe(self.client, "limit", project=lambda *args: 1/0)
        def check():
            return 42
        self.assertEqual(42, check())
        self.assertEqual(1, self.client.metrics.snapshot()["captureFailed"])

    def test_generator_rejected(self):
        def values():
            yield 1
        with self.assertRaises(ValueError):
            observe(self.client, "limit", project=lambda *args: {})(values)

    async def request(self, *, body=b'{"id":"r1"}', reply=b'{"pass":true}', limit=1024,
                      content=b'application/json', status=200, read=True, path='/limit', fail_send=False):
        sent, read_calls = [], []
        incoming = [{"type":"http.request", "body":body[:5], "more_body":True},
                    {"type":"http.request", "body":body[5:], "more_body":False}]
        async def receive():
            read_calls.append(1)
            return incoming.pop(0)
        async def send(message):
            if fail_send:
                raise ConnectionError("disconnected")
            sent.append(message)
        async def app(scope, receive, send):
            if read:
                while (await receive()).get("more_body", False):
                    pass
            await send({"type":"http.response.start", "status":status, "headers":[(b'content-type',content)]})
            await send({"type":"http.response.body", "body":reply[:3], "more_body":True})
            await send({"type":"http.response.body", "body":reply[3:], "more_body":False})
        wrapped = CaptureASGI(app, self.client, [HttpRoute('POST','/limit','limit')], max_body_bytes=limit)
        await wrapped({"type":"http", "path":path, "method":"POST", "headers":[(b'content-type',b'application/json')]}, receive, send)
        self.assertEqual(reply, b''.join(m.get('body', b'') for m in sent))
        self.assertEqual(2 if read else 0, len(read_calls))
        return sent

    def test_asgi_multichunk_captures_real_json(self):
        asyncio.run(self.request())
        self.assertTrue(self.transport.events[0]['result']['pass'])
        self.assertEqual(200, self.transport.events[0]['evidence']['http']['status'])

    def test_asgi_skip_and_reject_keep_original_response(self):
        for options in ({'limit':8}, {'read':False}, {'content':b'text/event-stream'},
                        {'status':500}, {'path':'/unconfigured'}, {'reply':b'{broken'}):
            asyncio.run(self.request(**options))
        self.assertEqual([], self.transport.events)
        self.assertEqual(2, self.client.metrics.snapshot()['adapterRejected'])
        self.assertEqual(2, self.client.metrics.snapshot()['adapterSkipped'])
        self.assertEqual(1, self.client.metrics.snapshot()['captureFailed'])

    def test_asgi_disconnect_propagates_and_does_not_report(self):
        with self.assertRaises(ConnectionError):
            asyncio.run(self.request(fail_send=True))
        self.assertEqual([], self.transport.events)
