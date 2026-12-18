"""真实 gRPC 回环验证服务端采集拦截器；不调用外部平台。"""
from concurrent.futures import ThreadPoolExecutor
import grpc
from google.protobuf.wrappers_pb2 import StringValue
from pathlib import Path
import tempfile
import json
import unittest
from reconcile_sdk import ReconcileClient, DeliveryOptions, DeliveryMode, Receipt
from reconcile_sdk.rpc.capture import UnaryCaptureInterceptor, RpcRoute


class CaptureTest(unittest.TestCase):
    def test_real_grpc_success_failure_and_projection_isolation(self):
        with tempfile.TemporaryDirectory() as directory:
            path=Path(directory)/'reconcile.json'
            path.write_text(json.dumps({'bindings':[{'bindingId':'limit','appId':'trade','sceneId':'limit','planId':'plan','side':'CANDIDATE','correlationMode':'RULE','keyPaths':{'operation':'/args/0/id'}}]}))
            events=[]
            class Transport:
                def send(self,event):
                    events.append(event.to_dict())
                    return Receipt('case','ACCEPTED')
            client=ReconcileClient.from_config(path,transport=Transport(),delivery=DeliveryOptions(mode=DeliveryMode.SYNC))
            self.addCleanup(client.close)
            def project(req,resp):
                if req.value=='bad-project':
                    raise ValueError('project')
                return dict(args=[{'id':req.value}],result={'pass':resp.value=='true'})
            intercept=UnaryCaptureInterceptor(client,{'/limit.Check/Run':RpcRoute('limit',project)})
            with ThreadPoolExecutor(max_workers=2) as pool:
                server=grpc.server(pool,interceptors=[intercept])
                def check(req,ctx):
                    if req.value=='fail':
                        ctx.abort(grpc.StatusCode.INVALID_ARGUMENT,'business')
                    if req.value=='status':
                        ctx.set_code(grpc.StatusCode.INVALID_ARGUMENT)
                    return StringValue(value='true')
                server.add_generic_rpc_handlers((grpc.method_handlers_generic_handler('limit.Check',{'Run':grpc.unary_unary_rpc_method_handler(check,request_deserializer=StringValue.FromString,response_serializer=StringValue.SerializeToString)}),))
                port=server.add_insecure_port('127.0.0.1:0');server.start()
                try:
                    with grpc.insecure_channel(f'127.0.0.1:{port}') as channel:
                        call=channel.unary_unary('/limit.Check/Run',request_serializer=StringValue.SerializeToString,response_deserializer=StringValue.FromString)
                        self.assertEqual('true',call(StringValue(value='r1'),timeout=2).value)
                        self.assertEqual('true',call(StringValue(value='bad-project'),timeout=2).value)
                        for value in ('fail','status'):
                            with self.assertRaises(grpc.RpcError) as caught:
                                call(StringValue(value=value),timeout=2)
                            self.assertEqual(grpc.StatusCode.INVALID_ARGUMENT,caught.exception.code())
                finally:
                    server.stop(0).wait()
            self.assertEqual(1,len(events));self.assertTrue(events[0]['result']['pass'])
            self.assertEqual(1,client.metrics.snapshot()['captureFailed'])
            self.assertEqual(1,client.metrics.snapshot()['adapterSkipped'])

    def test_streaming_handler_is_left_unchanged(self):
        from reconcile_sdk.publisher import DeliveryMetrics
        class Client:
            metrics = DeliveryMetrics()
        client = Client()
        interceptor = UnaryCaptureInterceptor(client, {'/limit.Check/Stream': RpcRoute('limit', lambda *args: {})})
        handler = grpc.unary_stream_rpc_method_handler(lambda req, ctx: iter([req]))
        class Details:
            method = '/limit.Check/Stream'
        self.assertIs(handler, interceptor.intercept_service(lambda details: handler, Details()))
        self.assertEqual(1, client.metrics.snapshot()['adapterSkipped'])
