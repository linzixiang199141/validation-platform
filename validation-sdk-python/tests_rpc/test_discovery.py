"""注册发现契约与生命周期测试，REST使用本机协议夹具，不访问企业注册服务。"""
import base64
from dataclasses import replace
import json
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import threading
import time
import unittest
from urllib.parse import parse_qs,urlsplit
from reconcile_sdk import ConfigurationError, TransportError
from reconcile_sdk.rpc import DiscoveryOptions,create_rpc_transport
from reconcile_sdk.rpc.discovery import HTTPRegistry,Instance,RegistryEvidenceTransport

I=Instance('node1','127.0.0.1',9091,'GRPC','Reconcile.Evidence.Service',False)

def metadata(i=I):return json.dumps(i.__dict__)

class HTTPRegistryTest(unittest.TestCase):
    """验证与Java相同的目录、认证、健康标记、隔离和空列表语义。"""
    def setUp(self):
        self.kind='CONSUL';self.requests=[];self.status=200;self.payload=None
        outer=self
        class Handler(BaseHTTPRequestHandler):
            def log_message(self,*args):pass
            def do_GET(self):self.handle_request()
            def do_POST(self):self.handle_request()
            def handle_request(self):
                body=self.rfile.read(int(self.headers.get('Content-Length','0')))
                outer.requests.append((self.path,dict(self.headers),body))
                directory='default--DEFAULT_GROUP--reconcile-evidence--grpc'
                if self.path.endswith('/v1/auth/login'):value={'accessToken':'private-token','tokenTtl':60}
                elif outer.payload is not None:value=outer.payload
                elif outer.kind=='CONSUL':value=[{'Service':{'Meta':{'reconcile':metadata()}}}]
                elif outer.kind=='EUREKA':value={'application':{'instance':{'status':'UP','metadata':{'directory':directory,'reconcile':metadata()}}}}
                elif outer.kind=='ETCD':value={'kvs':[{'key':base64.b64encode(('/reconcile/'+directory+'/node1').encode()).decode(),'value':base64.b64encode(metadata().encode()).decode()}]}
                else:value={'hosts':[{'healthy':True,'enabled':True,'metadata':{'reconcile':metadata()}},{'healthy':False,'enabled':True,'metadata':{'reconcile':metadata(replace(I,id='bad'))}}]}
                self.send_response(outer.status);self.send_header('Content-Type','application/json');self.end_headers();self.wfile.write(json.dumps(value).encode())
        self.server=ThreadingHTTPServer(('127.0.0.1',0),Handler);self.thread=threading.Thread(target=self.server.serve_forever,kwargs={'poll_interval':.01});self.thread.start()
        self.url='http://127.0.0.1:'+str(self.server.server_port)
    def tearDown(self):self.server.shutdown();self.server.server_close();self.thread.join()
    def test_four_registry_contracts(self):
        for kind in ('CONSUL','EUREKA','ETCD','NACOS'):
            self.kind=kind;self.requests=[]
            auth={'token':'registry-token'} if kind in ('CONSUL','ETCD') else {'username':'account','password':'password'}
            o=DiscoveryOptions(type=kind,server_address=self.url,**auth);o.validate();r=HTTPRegistry(o,'GRPC')
            self.assertEqual(r.discover(),[I]);self.assertEqual(r.discover(),[I]);path,headers,body=self.requests[-1]
            if kind=='CONSUL':self.assertEqual(headers['X-Consul-Token'],'registry-token');self.assertIn('passing=true',path)
            elif kind=='EUREKA':self.assertEqual(headers['Authorization'],'Basic '+base64.b64encode(b'account:password').decode())
            elif kind=='ETCD':self.assertEqual(headers['Authorization'],'registry-token');self.assertEqual(json.loads(body)['limit'],'257')
            else:
                self.assertEqual(sum(x[0].endswith('/v1/auth/login') for x in self.requests),1)
                q=parse_qs(urlsplit(path).query);self.assertEqual(q['serviceName'],['reconcile-evidence--grpc']);self.assertEqual(q['accessToken'],['private-token'])
            r.close()
    def test_missing_and_wrong_directory(self):
        self.kind='EUREKA';r=HTTPRegistry(DiscoveryOptions(type='EUREKA',server_address=self.url),'GRPC')
        self.status=404;self.assertEqual(r.discover(),[]);self.status=200
        self.payload={'application':{'instance':{'status':'UP','metadata':{'directory':'other','reconcile':metadata()}}}}
        self.assertEqual(r.discover(),[])
    def test_overflow_and_failed_response(self):
        r=HTTPRegistry(DiscoveryOptions(type='CONSUL',server_address=self.url,max_instances=1),'GRPC')
        self.payload=[{'Service':{'Meta':{'reconcile':metadata()}}}]*2
        with self.assertRaises(ConfigurationError):r.discover()
        self.status=401
        with self.assertRaises(TransportError):r.discover()

class FakeSource:
    """可控发现源，统计请求线程是否触发查注册中心。"""
    def __init__(self):self.rows=[I];self.error=False;self.calls=0
    def discover(self):
        self.calls+=1
        if self.error:raise RuntimeError('private details')
        return self.rows
    def close(self):pass
class FakeClient:
    """观察连接摘除顺序，不用网络模拟并发在途请求。"""
    def __init__(self,**kw):self.host=kw['host'];self.port=kw['port'];self.closed=False;self.block=None
    def send(self,event):
        if self.block:self.block[0].set();self.block[1].wait(2)
        if self.closed:raise RuntimeError('closed while sending')
        return self.port
    def close(self):self.closed=True

class DirectoryTest(unittest.TestCase):
    def create(self,stale=.1,max_instances=4):
        self.source=FakeSource();self.clients=[]
        def factory(**kw):c=FakeClient(**kw);self.clients.append(c);return c
        self.t=RegistryEvidenceTransport('GRPC',DiscoveryOptions(type='CONSUL',server_address='http://localhost:1',refresh_seconds=60,max_stale_seconds=stale,max_instances=max_instances),factory,{'plaintext':True},_registry=self.source)
        self.addCleanup(self.t.close);return self.t
    def test_round_robin_filters_and_no_network_per_send(self):
        t=self.create();self.source.rows=[I,replace(I,id='node2',port=9092),replace(I,id='wrong',alias='other'),replace(I,id='secure',secure=True)]
        t.refresh();n=self.source.calls;self.assertEqual([t.send(None) for _ in range(4)],[9091,9092,9091,9092]);self.assertEqual(self.source.calls,n)
        self.source.rows=[];t.refresh()
        with self.assertRaises(TransportError):t.send(None)
        self.assertTrue(all(c.closed for c in self.clients))
    def test_stale_expiry_and_fail_closed(self):
        t=self.create();self.source.error=True
        with self.assertRaises(TransportError):t.refresh()
        self.assertEqual(t.send(None),9091);time.sleep(.12)
        with self.assertRaises(TransportError):t.send(None)
        self.assertTrue(t.discovery_status()['cacheExpired'])
        self.source.error=False;t.refresh();self.assertEqual(t.send(None),9091)
    def test_retire_after_inflight(self):
        t=self.create();t.send(None);old=self.clients[-1];entered=threading.Event();release=threading.Event();old.block=(entered,release)
        errors=[]
        def send():
            try:t.send(None)
            except Exception as e:errors.append(e)
        thread=threading.Thread(target=send);thread.start();self.assertTrue(entered.wait(1))
        self.source.rows=[replace(I,port=9092)];t.refresh();self.assertFalse(old.closed);self.assertEqual(t.send(None),9092)
        release.set();thread.join(2);self.assertFalse(errors);self.assertTrue(old.closed)
    def test_zero_stale_and_close(self):
        t=self.create(stale=0);self.source.error=True
        with self.assertRaises(TransportError):t.refresh()
        with self.assertRaises(TransportError):t.send(None)
        t.close();t.close()
        with self.assertRaises(TransportError):t.send(None)
    def test_configuration_rejections(self):
        for kind in ('SOFA','TARS','UNKNOWN'):
            with self.assertRaises(ConfigurationError):DiscoveryOptions(type=kind,server_address='http://localhost').validate()
        with self.assertRaises(ConfigurationError):create_rpc_transport('GRPC',discovery=DiscoveryOptions(type='CONSUL',server_address='http://localhost'))
        with self.assertRaises(ConfigurationError):DiscoveryOptions(type='CONSUL',server_address='http://user:secret@localhost').validate()
        with self.assertRaises(ConfigurationError):DiscoveryOptions(type='ETCD',server_address='http://localhost',username='x',password='y').validate()
        for raw in (metadata(replace(I,host='0.0.0.0')),metadata(replace(I,port=0))):
            with self.assertRaises(ConfigurationError):Instance.parse(raw)

if __name__=='__main__':unittest.main()
