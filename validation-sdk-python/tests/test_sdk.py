"""真实本地HTTP、线程池边界与跨语言标准样例测试；不访问业务数据库。"""
import base64
import hashlib
import hmac
import json
import tempfile
import threading
import unittest
from decimal import Decimal
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
from reconcile_sdk import *
from reconcile_sdk.codec import json_bytes, pointer, strict_loads
from reconcile_sdk.correlation import sampled

ROOT = Path(__file__).resolve().parents[2]
CONTRACT = ROOT / "validation-contract/src/main/resources/reconcile-contract"


def event(**changes):
    """固定观测时间与ID，使测试能判断重试是否改写原始事件。"""
    data = dict(app_id="trade-source", scene_id="LIMIT_CHECK", plan_id="limit-plan", run_id="run",
                side="CANDIDATE", match_key="operation-1", result={"pass":True}, event_id="event-1", observed_at=1796810400000)
    data.update(changes)
    return EvidenceEvent.create(**data)


def binding():
    """与平台导出 bindings 同构，结果和业务键都来自真实采集根。"""
    return dict(bindingId="limit", appId="trade-source",sceneId="LIMIT_CHECK",planId="limit-plan",runId="run",
                side="CANDIDATE",correlationMode="RULE",keyPaths={"operation":"/args/0/requestId"},
                observedAtPath="/context/time")


class Successful:
    """无网络成功通道，仅用于测试采集和线程池行为。"""
    def __init__(self): self.events=[]
    def send(self,e): self.events.append(e); return Receipt("case", "ACCEPTED")


class ContractTest(unittest.TestCase):
    """用同一份样例断言Python与Java的关联与采样结果。"""
    def test_shared_keys_and_sampling(self):
        vectors=strict_loads((CONTRACT/"conformance-vectors.json").read_bytes())
        for v in vectors["keys"]:
            with self.subTest(v["name"]):
                key=rule_key(v["snapshot"],v["keyPaths"],v["keyTransforms"])
                self.assertEqual(v["expectedKey"],key)
                s=v["sampling"]
                self.assertEqual(s["expected"],sampled(s["appId"],s["sceneId"],key,float(s["rate"])))
        self.assertEqual(vectors["keys"][0]["expectedKey"],vectors["keys"][1]["expectedKey"])

    def test_shipped_sample_matches_java_baseline_configuration(self):
        """文档提供的双方配置必须能直接关联，防止运行批次或字段转换各写一套。"""
        baseline = json.loads((ROOT / "docs/examples/limit-onboarding/reconcile-baseline.json").read_text())["bindings"][0]
        candidate = json.loads((ROOT / "validation-sdk-python/docs/examples/reconcile.json").read_text())["bindings"][0]
        for field in ("appId", "sceneId", "planId", "runId", "stage"):
            self.assertEqual(baseline[field], candidate[field])
        left = {"args":[{"requestId":"request-1001", "limitRuleId":"daily"}]}
        right = {"args":[{"bizRequestNo":"request-1001", "ruleCode":"daily"}]}
        self.assertEqual(rule_key(left, baseline["keyPaths"], baseline["keyTransforms"]),
                         rule_key(right, candidate["keyPaths"], candidate["keyTransforms"]))

    def test_raw_signature_vector(self):
        v=json.loads((CONTRACT/"conformance-vectors.json").read_text())["signature"]
        actual=base64.b64encode(hmac.new(v["secret"].encode(),(v["principal"]+"\n"+v["body"]).encode(),hashlib.sha256).digest()).decode()
        self.assertEqual(v["expected"],actual)

    def test_decimal_does_not_round_large_values(self):
        a=rule_key({"d":"123456789012345678901234567890.00100"},{"d":"/d"},{"d":"DECIMAL"})
        b=rule_key({"d":"123456789012345678901234567890.001"},{"d":"/d"},{"d":"DECIMAL"})
        self.assertEqual(a,b)
        self.assertNotEqual(a,rule_key({"d":"123456789012345678901234567890.002"},{"d":"/d"},{"d":"DECIMAL"}))

    def test_ambiguous_and_missing_keys_are_rejected(self):
        for value in (None,[],{},"",1.25):
            with self.subTest(value=value),self.assertRaises(ConfigurationError):
                rule_key({"x":value},{"operation":"/x"})
        with self.assertRaises(ConfigurationError): rule_key({}, {"operation":"/missing"})
        with self.assertRaises(ConfigurationError): rule_key({"x":"1"},{"x":"/x"},{"x":"OTHER"})

    def test_literal_escape_text_is_not_rewritten(self):
        for value in (r"\u001f", r"\u000a", "\x1f", "\\", '"'):
            self.assertEqual(value, strict_loads(json_bytes(value)))

    def test_capture_rejects_float_key_even_with_decimal_transform(self):
        b = binding(); b["keyTransforms"] = {"operation":"DECIMAL"}
        with EvidencePublisher(Successful(), DeliveryOptions(mode=DeliveryMode.SYNC)) as publisher:
            collector = Collector([b], publisher)
            with self.assertRaises(ConfigurationError):
                collector.prepare("limit", args=[{"requestId":1.25}], result={}, context={"time":1})

    def test_pointer_nested_array_and_escaping(self):
        self.assertEqual("value",pointer({"a/b":{"~x":["value"]}},"/a~1b/~0x/0"))
        for path in ("/01","/-","/0/~3"):
            with self.assertRaises(ConfigurationError): pointer([{}],path)

    def test_strict_json_rejects_duplicate_nonfinite_and_cycles(self):
        for raw in ('{"a":1,"a":2}','NaN','Infinity','{} {}'):
            with self.assertRaises(ConfigurationError): strict_loads(raw)
        cycle=[]; cycle.append(cycle)
        for value in (cycle,float('nan'),object(), {1:"value"}):
            with self.assertRaises(ConfigurationError): json_bytes(value)

    def test_snapshot_limits(self):
        with self.assertRaises(ConfigurationError): json_bytes({"large":"x"*1024*1024})
        with self.assertRaises(ConfigurationError): json_bytes([0]*10001)
        value=0
        for i in range(66): value=[value]
        with self.assertRaises(ConfigurationError): json_bytes(value)

    def test_event_is_frozen_and_decimal_is_exact(self):
        value={"amount":Decimal("12345678901234567890.001"),"pass":True}
        e=event(result=value)
        value["pass"]=False
        copy=e.to_dict(); copy["result"]["pass"]=False
        self.assertTrue(e.to_dict()["result"]["pass"])
        self.assertEqual(Decimal("12345678901234567890.001"), e.to_dict()["result"]["amount"])
        self.assertNotIn("123456",repr(e))

    def test_event_invalid_fields(self):
        for changes in ({"observed_at":True},{"observed_at":0},{"side":""},{"match_key":"😀"*257},{"event_id":"bad id"}):
            with self.assertRaises(ConfigurationError): event(**changes)
        payload=event().to_dict();payload["typo"]=1
        with self.assertRaises(ConfigurationError): EvidenceEvent(payload)

    def test_schema_and_openapi_are_valid(self):
        # 测试依赖独立安装，运行期SDK保持零外部依赖。
        from jsonschema import Draft202012Validator
        from openapi_spec_validator import validate_spec
        schema=json.loads((CONTRACT/"evidence.schema.json").read_text())
        Draft202012Validator.check_schema(schema)
        Draft202012Validator(schema).validate(json.loads(event().body))
        invalid=json.loads(event().body); invalid["observedAt"]="now"
        self.assertTrue(list(Draft202012Validator(schema).iter_errors(invalid)))
        validate_spec(json.loads((CONTRACT/"openapi.json").read_text()))


class CollectorTest(unittest.TestCase):
    """采集路径、异常隔离、CONTEXT作用域及平台配置读取。"""
    def setUp(self):
        self.transport=Successful()
        self.publisher=EvidencePublisher(self.transport,DeliveryOptions(mode=DeliveryMode.SYNC))
    def tearDown(self): self.publisher.close()

    def test_rule_snapshot_and_missing_field_isolated(self):
        c=Collector([binding()],self.publisher)
        self.assertTrue(c.capture("limit",args=[{"requestId":"op"}],result={"pass":True},context={"time":123},event_id="fixed"))
        captured=self.transport.events[0].to_dict()
        self.assertEqual(123,captured["observedAt"])
        self.assertEqual("fixed",captured["eventId"])
        self.assertEqual({},captured["input"])
        self.assertFalse(c.capture("limit",args=[{}],result=True,context={"time":123}))
        self.assertEqual(1,self.publisher.metrics.snapshot()["captureFailed"])

    def test_context_restores_after_exception(self):
        b=binding();b["correlationMode"]="CONTEXT";b.pop("observedAtPath")
        c=Collector([b],self.publisher)
        with correlation_scope("LIMIT_CHECK","outer"):
            with self.assertRaises(RuntimeError):
                with correlation_scope("LIMIT_CHECK","inner"):
                    raise RuntimeError("business")
            self.assertEqual("outer",c.prepare("limit",args=[],result=True).to_dict()["matchKey"])
        self.assertFalse(c.capture("limit",args=[],result=True))

    def test_sampling_and_business_error(self):
        b=binding(); b["sampleRate"]=0
        c=Collector([b],self.publisher)
        self.assertTrue(c.capture("limit",args=[],result=True))
        self.assertEqual(1,self.publisher.metrics.snapshot()["sampledOut"])
        self.assertEqual([],self.transport.events)
        c=Collector([binding()],self.publisher)
        e=c.prepare("limit",args=[{"requestId":"op"}],result=None,context={"time":123},error=ValueError("secret"))
        self.assertEqual("builtins.ValueError",e.to_dict()["executionError"])
        self.assertNotIn("secret",e.body.decode())

    def test_config_loader_rejects_java_interceptors(self):
        with tempfile.TemporaryDirectory() as temp:
            p=Path(temp)/"reconcile.json"
            p.write_text(json.dumps({"bindings":[binding()],"methods":{},"scopes":{}}))
            self.assertIsInstance(Collector.from_config(p,self.publisher),Collector)
            p.write_text(json.dumps({"bindings":[binding()],"methods":{"a":"b"}}))
            with self.assertRaises(ConfigurationError): Collector.from_config(p,self.publisher)


class PublisherTest(unittest.TestCase):
    """通过同步屏障稳定复现队列满和关闭，不依赖线程调度运气。"""
    def test_overflow_policy_and_shutdown(self):
        for policy in OverflowPolicy:
            entered=threading.Event();release=threading.Event();calls=[]
            class Blocking:
                def send(self,e):
                    calls.append(e)
                    if threading.current_thread().name.startswith("reconcile-python"):
                        entered.set();release.wait(3)
                    return Receipt("case","ACCEPTED")
            p=EvidencePublisher(Blocking(),DeliveryOptions(workers=1,capacity=1,overflow=policy))
            try:
                self.assertTrue(p.publish(event()))
                self.assertTrue(entered.wait(1))
                self.assertTrue(p.publish(event(event_id="second")))
                self.assertEqual(policy==OverflowPolicy.CALLER_RUNS,p.publish(event(event_id="third")))
                self.assertFalse(p.flush(0))
                release.set()
                self.assertTrue(p.flush(2))
                stats=p.metrics.snapshot()
                self.assertEqual(1,stats["callerRuns"] if policy==OverflowPolicy.CALLER_RUNS else stats["dropped"])
                self.assertTrue(p.close())
                self.assertFalse(p.publish(event()))
                self.assertEqual(1,p.metrics.snapshot()["closedRejected"])
            finally:
                release.set();p.close()

    def test_bounded_close_counts_unsent(self):
        entered=threading.Event();release=threading.Event()
        class Blocking:
            def send(self,e): entered.set();release.wait(3);return Receipt("case","ACCEPTED")
        p=EvidencePublisher(Blocking(),DeliveryOptions(workers=1,capacity=2))
        try:
            p.publish(event());self.assertTrue(entered.wait(1));p.publish(event(event_id="pending"))
            self.assertFalse(p.close(0))
            self.assertEqual(1,p.metrics.snapshot()["shutdownDropped"])
        finally:
            release.set();self.assertTrue(p.flush(2))

    def test_unexpected_transport_exception_does_not_escape(self):
        class Broken:
            def send(self,e): raise RuntimeError("sensitive")
        with EvidencePublisher(Broken(),DeliveryOptions(mode=DeliveryMode.SYNC)) as p:
            self.assertFalse(p.publish(event()))
            self.assertEqual(1,p.metrics.snapshot()["failed"])
            self.assertEqual(0,p.metrics.snapshot()["retried"])

    def test_bad_options_fail_early(self):
        for kwargs in ({"capacity":0},{"workers":0},{"attempts":100},{"mode":"ASYNC"},{"overflow":"DISCARD"}):
            with self.assertRaises(ConfigurationError):DeliveryOptions(**kwargs)


class HttpTest(unittest.TestCase):
    """本地真实HTTP服务验证认证、重试字节稳定和永久错误，不替换SDK网络实现。"""
    def setUp(self):
        self.statuses=[];self.received=[];self.response={"id":"case","status":"ACCEPTED"};self.location=None
        owner=self
        class Handler(BaseHTTPRequestHandler):
            def do_POST(self):
                body=self.rfile.read(int(self.headers.get("Content-Length",0)))
                owner.received.append((self.path,self.headers.get("Authorization"),body))
                status=owner.statuses.pop(0) if owner.statuses else 200
                self.send_response(status)
                if owner.location:self.send_header("Location",owner.location)
                self.end_headers();self.wfile.write(json.dumps(owner.response).encode())
            def log_message(self,*args):pass
        self.server=ThreadingHTTPServer(("127.0.0.1",0),Handler)
        self.thread=threading.Thread(target=self.server.serve_forever,daemon=True);self.thread.start()
        self.url=f"http://127.0.0.1:{self.server.server_port}"
        self.transport=HttpEvidenceTransport(self.url,"application-test-token")
    def tearDown(self): self.server.shutdown();self.server.server_close();self.thread.join()

    def test_real_http_and_retry_same_bytes(self):
        self.statuses=[503,429,200]
        with EvidencePublisher(self.transport,DeliveryOptions(mode=DeliveryMode.SYNC,backoff_seconds=0)) as p:
            self.assertTrue(p.publish(event()))
            self.assertEqual(2,p.metrics.snapshot()["retried"])
        self.assertEqual(3,len(self.received))
        self.assertEqual(1,len({x[2] for x in self.received}))
        self.assertTrue(all(x[:2]==("/evidence","Bearer application-test-token") for x in self.received))

    def test_permanent_errors_are_not_retried(self):
        for status in (401,403,404,409,413,422):
            self.statuses=[status]
            with EvidencePublisher(self.transport,DeliveryOptions(mode=DeliveryMode.SYNC)) as p:
                before=len(self.received)
                self.assertFalse(p.publish(event()))
                self.assertEqual(before+1,len(self.received))
                self.assertEqual(0,p.metrics.snapshot()["retried"])

    def test_redirect_is_not_followed(self):
        self.statuses=[302];self.location=self.url+"/other"
        with self.assertRaises(TransportError) as caught:self.transport.send(event())
        self.assertEqual(302,caught.exception.status)
        self.assertFalse(caught.exception.retryable)
        self.assertEqual(1,len(self.received))

    def test_unknown_receipt_is_not_success(self):
        self.response={"id":"case","status":"PASS"}
        with self.assertRaises(TransportError):self.transport.send(event())

    def test_network_error_is_retryable(self):
        import socket
        with socket.socket() as s:
            s.bind(("127.0.0.1",0));port=s.getsockname()[1]
        transport=HttpEvidenceTransport(f"http://127.0.0.1:{port}","application-test-token",timeout_seconds=.2)
        with self.assertRaises(TransportError) as caught:transport.send(event())
        self.assertTrue(caught.exception.retryable)

if __name__ == "__main__": unittest.main()
