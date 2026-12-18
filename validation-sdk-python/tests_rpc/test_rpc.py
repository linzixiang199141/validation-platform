"""可选 RPC 测试；单独 discover tests_rpc，HTTP-only 测试不依赖第三方 RPC 库。"""
import base64
import concurrent.futures
import hashlib
import hmac
import json
from pathlib import Path
import socket
import socketserver
import subprocess
import sys
import tempfile
import threading
import time
import unittest
import grpc
from google.protobuf.wrappers_pb2 import StringValue
from thrift.protocol.TBinaryProtocol import TBinaryProtocol
from thrift.transport.TTransport import TFileObjectTransport
from thrift.Thrift import TType, TMessageType
from reconcile_sdk import EvidenceEvent, TransportError, ConfigurationError
from reconcile_sdk.rpc import GrpcEvidenceTransport, ThriftEvidenceTransport, create_rpc_transport
from reconcile_sdk.rpc.common import SignedCodec, parse_reply

SECRET="rpc-unit-test-secret"
SUCCESS='{"code":200,"receipt":{"id":"case1","status":"ACCEPTED"}}'

def event():
    """数字和非 ASCII 字符验证签名基于原文，而不是对端 JSON 重编码。"""
    return EvidenceEvent.create(app_id="trade",scene_id="limit",plan_id="plan",run_id="run",side="CANDIDATE",match_key="订单1",result={"value":9007199254740993})

class RPCContractTest(unittest.TestCase):
    """协议公共错误和签名不依赖服务器行为。"""
    def test_signature_and_frozen_bytes(self):
        e=event();codec=SignedCodec("trade",SECRET);a=codec.envelope(e)
        self.assertEqual(a,codec.envelope(e));v=json.loads(a)
        self.assertEqual(e.body.decode(),v["body"])
        self.assertEqual(base64.b64encode(hmac.new(SECRET.encode(),("trade\n"+v["body"]).encode(),hashlib.sha256).digest()).decode(),v["signature"])
    def test_reply_errors(self):
        self.assertEqual(parse_reply(SUCCESS).status,"ACCEPTED")
        for code in (400,401,403,409,413,429,500,503):
            with self.assertRaises(TransportError) as c:parse_reply(json.dumps({"code":code}))
            self.assertEqual(c.exception.status,code);self.assertEqual(c.exception.retryable,code==429 or code>=500)
        for raw in ('{}','{"code":true}','{"code":200,"code":200}','{"code":200,"receipt":{"id":"x","status":"MATCH"}}','[]','not-json'):
            with self.assertRaises(TransportError) as c:parse_reply(raw)
            self.assertFalse(c.exception.retryable)
    def test_unsupported_configuration(self):
        for protocol in ("DUBBO","SOFARPC","BRPC","TARS"):
            with self.assertRaises(ConfigurationError):create_rpc_transport(protocol)
        with self.assertRaises(ConfigurationError):create_rpc_transport("GRPC",mode="NACOS")
        with self.assertRaises(ConfigurationError):ThriftEvidenceTransport("localhost",1,"trade",SECRET)
        with self.assertRaises(ConfigurationError):GrpcEvidenceTransport("localhost",1,"trade",SECRET,plaintext=True,root_certificates=b"bad")
    def test_http_import_without_extras(self):
        subprocess.run([sys.executable,"-S","-c","import reconcile_sdk; import reconcile_sdk.rpc"],check=True)

class GrpcTest(unittest.TestCase):
    """真实 Python gRPC fixture；Java 服务互通由 CrossLanguageRpcIT 覆盖。"""
    def setUp(self):
        self.pool=concurrent.futures.ThreadPoolExecutor(max_workers=4)
        self.server=grpc.server(self.pool);self.mode="ok";self.bodies=[]
        def submit(req,ctx):
            self.bodies.append(json.loads(req.value)["body"])
            if self.mode=="timeout":time.sleep(.2)
            if self.mode=="unavailable":ctx.abort(grpc.StatusCode.UNAVAILABLE,"internal-secret")
            return StringValue(value="bad" if self.mode=="malformed" else SUCCESS)
        self.server.add_generic_rpc_handlers((grpc.method_handlers_generic_handler("reconcile.v1.Evidence",{"Submit":grpc.unary_unary_rpc_method_handler(submit,request_deserializer=StringValue.FromString,response_serializer=StringValue.SerializeToString)}),))
        self.port=self.server.add_insecure_port("127.0.0.1:0");self.server.start()
    def tearDown(self):self.server.stop(0).wait();self.pool.shutdown(wait=True)
    def client(self,**kw):return GrpcEvidenceTransport("127.0.0.1",self.port,"trade",SECRET,plaintext=True,**kw)
    def test_concurrent_and_close(self):
        tr=self.client();e=event()
        with concurrent.futures.ThreadPoolExecutor(max_workers=4) as pool:
            self.assertTrue(all(r.status=="ACCEPTED" for r in pool.map(tr.send,[e]*12)))
        self.assertEqual(set(self.bodies),{e.body.decode()});tr.close();tr.close()
        with self.assertRaises(TransportError):tr.send(e)
    def test_timeout_and_errors(self):
        for mode,retry in (("unavailable",True),("timeout",True),("malformed",False)):
            self.mode=mode
            with self.client(timeout_seconds=.05) as tr:
                with self.assertRaises(TransportError) as c:tr.send(event())
                self.assertEqual(c.exception.retryable,retry)
                self.assertNotIn("internal-secret",str(c.exception))

class ThriftTest(unittest.TestCase):
    """官方二进制编解码配合真实 socket 验证期限、header 和响应大小。"""
    def setUp(self):
        self.mode="ok";outer=self
        class Handler(socketserver.StreamRequestHandler):
            def handle(self):
                p=TBinaryProtocol(TFileObjectTransport(self.rfile),strictRead=True,strictWrite=True)
                p.readMessageBegin();p.readStructBegin();p.readFieldBegin();p.readString();p.readFieldEnd();p.readFieldBegin();p.readStructEnd();p.readMessageEnd()
                if outer.mode=="timeout":time.sleep(.2)
                p=TBinaryProtocol(TFileObjectTransport(self.wfile),strictRead=True,strictWrite=True)
                p.writeMessageBegin("wrong" if outer.mode=="header" else "submit",TMessageType.REPLY,1)
                p.writeStructBegin("result");p.writeFieldBegin("success",TType.STRING,0)
                p.writeString("x"*(2*1024*1024+1) if outer.mode=="oversize" else SUCCESS)
                p.writeFieldEnd();p.writeFieldStop();p.writeStructEnd();p.writeMessageEnd()
        class Server(socketserver.ThreadingTCPServer):
            daemon_threads=True
            def handle_error(self,*args):pass
        self.server=Server(("127.0.0.1",0),Handler)
        self.thread=threading.Thread(target=self.server.serve_forever,kwargs={"poll_interval":.01});self.thread.start()
    def tearDown(self):self.server.shutdown();self.server.server_close();self.thread.join()
    def client(self,**kw):return ThriftEvidenceTransport("127.0.0.1",self.server.server_address[1],"trade",SECRET,plaintext=True,**kw)
    def test_concurrent_close(self):
        tr=self.client()
        with concurrent.futures.ThreadPoolExecutor(max_workers=4) as pool:
            self.assertTrue(all(r.status=="ACCEPTED" for r in pool.map(tr.send,[event()]*12)))
        tr.close();tr.close()
        with self.assertRaises(TransportError):tr.send(event())
    def test_timeout_bad_header_and_size(self):
        for mode,retry in (("timeout",True),("header",False),("oversize",False)):
            self.mode=mode
            with self.client(timeout_seconds=.05) as tr:
                with self.assertRaises(TransportError) as c:tr.send(event())
                self.assertEqual(c.exception.retryable,retry)

class GrpcTLSTest(unittest.TestCase):
    """真实 TLS 握手：信任自签 CA 成功，默认未知 CA 失败，不能降级。"""
    def test_certificate_verification(self):
        with tempfile.TemporaryDirectory() as directory:
            root=Path(directory)
            subprocess.run(["openssl","req","-x509","-newkey","rsa:2048","-nodes","-days","1","-subj","/CN=localhost","-addext","subjectAltName=DNS:localhost","-keyout",str(root/"key.pem"),"-out",str(root/"cert.pem")],check=True,stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL)
            key=(root/"key.pem").read_bytes();cert=(root/"cert.pem").read_bytes()
            with concurrent.futures.ThreadPoolExecutor(max_workers=2) as pool:
                server=grpc.server(pool)
                server.add_generic_rpc_handlers((grpc.method_handlers_generic_handler("reconcile.v1.Evidence",{"Submit":grpc.unary_unary_rpc_method_handler(lambda req,ctx:StringValue(value=SUCCESS),request_deserializer=StringValue.FromString,response_serializer=StringValue.SerializeToString)}),))
                port=server.add_secure_port("127.0.0.1:0",grpc.ssl_server_credentials(((key,cert),)))
                server.start()
                try:
                    with GrpcEvidenceTransport("localhost",port,"trade",SECRET,root_certificates=cert) as tr:
                        self.assertEqual(tr.send(event()).status,"ACCEPTED")
                    with GrpcEvidenceTransport("localhost",port,"trade",SECRET,timeout_seconds=.5) as tr:
                        with self.assertRaises(TransportError):tr.send(event())
                finally:server.stop(0).wait()

if __name__=="__main__":unittest.main()
