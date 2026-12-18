"""平台统一注册目录：后台刷新、健康过滤、轮询选址与有界旧地址缓存。"""
import base64
from dataclasses import dataclass, field
import ipaddress
import json
import re
import threading
import time
import urllib.request
import urllib.error
import urllib.parse
from ..codec import strict_loads
from ..errors import ConfigurationError, TransportError

MAX_REGISTRY_BYTES = 4 * 1024 * 1024
_NAME = re.compile(r"[A-Za-z0-9_.-]{1,100}\Z")
_ID = re.compile(r"[A-Za-z0-9_.-]{1,150}\Z")

@dataclass(frozen=True)
class DiscoveryOptions:
    """对应 Java DiscoveryOptions；只发现，不向注册中心写入业务节点。"""
    type: str  # NACOS / ZOOKEEPER / CONSUL / EUREKA / ETCD。
    server_address: str  # HTTP(S)根地址；ZooKeeper为host:port列表。
    service_name: str = "reconcile-evidence"  # 双方共同的逻辑服务名。
    namespace: str = "default"  # Nacos填写实际namespace ID；default映射公共空间。
    group: str = "DEFAULT_GROUP"  # 目录隔离组，不替代租户授权。
    alias: str = "Reconcile.Evidence.Service"  # 必须等于服务端发布的别名。
    timeout_seconds: float = 3  # 注册中心单次I/O超时。
    refresh_seconds: float = 5  # 后台刷新周期。
    max_stale_seconds: float = 30  # 最近成功快照最大故障保留期；0表示失败即清空。
    max_instances: int = 256  # 健康实例和连接总数上限。
    username: str | None = field(default=None, repr=False)  # Nacos/Eureka/ZK账户。
    password: str | None = field(default=None, repr=False)  # 密码不会进入repr和错误。
    token: str | None = field(default=None, repr=False)  # Consul ACL / etcd token。

    def validate(self):
        """启动前拒绝不支持的认证、目录、安全及资源配置，避免静默忽略。"""
        if self.type not in ("NACOS", "ZOOKEEPER", "CONSUL", "EUREKA", "ETCD"):
            raise ConfigurationError("Unsupported Python registry type; SOFA/TARS native registries are unavailable")
        if any(not isinstance(x,str) or not _NAME.fullmatch(x) or "--" in x for x in (self.service_name,self.namespace,self.group)) or not isinstance(self.alias,str) or not _ID.fullmatch(self.alias):
            raise ConfigurationError("Invalid discovery service dimensions")
        for x,low,high in ((self.timeout_seconds,0,60),(self.refresh_seconds,.099,60),(self.max_stale_seconds,-.001,3600)):
            if isinstance(x,bool) or not isinstance(x,(int,float)) or not low<x<=high:
                raise ConfigurationError("Invalid discovery timing bounds")
        if type(self.max_instances) is not int or not 1<=self.max_instances<=4096:
            raise ConfigurationError("Invalid discovery instance bound")
        if bool(self.username)!=bool(self.password) or self.username and self.type not in ("NACOS","EUREKA","ZOOKEEPER") or self.token and self.type not in ("CONSUL","ETCD"):
            raise ConfigurationError("Unsupported registry credentials")
        if any(x is not None and (not isinstance(x,str) or '\r' in x or '\n' in x) for x in (self.username,self.password,self.token)):
            raise ConfigurationError("Invalid registry credentials")
        if self.type=="ZOOKEEPER":
            if not isinstance(self.server_address,str) or not self.server_address or any(c in self.server_address for c in '/?#@ \t\r\n'):
                raise ConfigurationError("ZooKeeper requires host:port list")
            for address in self.server_address.split(','):
                try:
                    u=urllib.parse.urlsplit('//'+address)
                    if not u.hostname or not u.port or u.username:raise ValueError()
                except ValueError:raise ConfigurationError("Invalid ZooKeeper address") from None
        else:
            try:
                u=urllib.parse.urlsplit(self.server_address)
                if u.scheme not in ('http','https') or not u.hostname or u.username or u.password or u.query or u.fragment or any(c.isspace() for c in self.server_address):raise ValueError()
                _=u.port
            except (ValueError,TypeError):raise ConfigurationError("Registry requires explicit HTTP(S) URL") from None

    def directory(self, protocol):
        """与 Java directory 完全一致，防止环境、分组或协议串线。"""
        return '--'.join((self.namespace,self.group,self.service_name,protocol.lower()))

@dataclass(frozen=True)
class Instance:
    """只包含可公开的路由元数据；不包含业务凭据。"""
    id: str  # 服务进程实例ID。
    host: str  # 可达主机，不能使用监听通配地址。
    port: int  # 此协议端口。
    protocol: str  # 与当前客户端协议相等。
    alias: str  # 目标服务别名。
    secure: bool  # 必须与当前客户端TLS选项一致。

    @classmethod
    def parse(cls, raw):
        """拒绝非法元数据，避免将注册内容作为任意URL执行。"""
        v=strict_loads(raw)
        if not isinstance(v,dict):raise ConfigurationError("Invalid registry instance")
        try:i=cls(**{k:v[k] for k in ('id','host','port','protocol','alias','secure')})
        except (KeyError,TypeError):raise ConfigurationError("Incomplete registry instance") from None
        if not isinstance(i.id,str) or not _ID.fullmatch(i.id) or not isinstance(i.alias,str) or not _ID.fullmatch(i.alias) or type(i.port) is not int or not 1<=i.port<=65535 or type(i.secure) is not bool or not isinstance(i.host,str) or not re.fullmatch(r'[A-Za-z0-9_.:-]{1,253}',i.host) or i.host in ('0.0.0.0','::'):
            raise ConfigurationError("Invalid registry instance")
        if ':' in i.host:
            try:ipaddress.IPv6Address(i.host)
            except ValueError:raise ConfigurationError("Invalid registry IPv6 host") from None
        return i

class _NoRedirect(urllib.request.HTTPRedirectHandler):
    """注册认证请求禁止跟随跳转，防止凭据被转发到其他地址。"""
    def redirect_request(self,*args,**kwargs):return None

class HTTPRegistry:
    """REST型注册中心只读适配；Nacos使用v1兼容API，etcd使用v3 JSON gateway。"""
    def __init__(self, options, protocol):
        self.o=options  # 冻结配置。
        self.protocol=protocol  # 当前网络协议。
        self._opener=urllib.request.build_opener(urllib.request.ProxyHandler({}),_NoRedirect())
        self._token=None  # Nacos登录态，仅内存保存。
        self._token_until=0  # token单调时钟过期时间。

    def _request(self,method,path,body=None,form=False,allow404=False):
        """有界响应、明确认证头、拒绝重定向和畸形JSON，不输出URL/响应正文。"""
        headers={'Accept':'application/json'}
        if self.o.type=='CONSUL' and self.o.token:headers['X-Consul-Token']=self.o.token
        if self.o.type=='ETCD' and self.o.token:headers['Authorization']=self.o.token
        if self.o.type=='EUREKA' and self.o.username:
            headers['Authorization']='Basic '+base64.b64encode((self.o.username+':'+self.o.password).encode()).decode()
        data=None
        if body is not None:
            data=(urllib.parse.urlencode(body) if form else json.dumps(body)).encode()
            headers['Content-Type']='application/x-www-form-urlencoded' if form else 'application/json'
        request=urllib.request.Request(self.o.server_address.rstrip('/')+path,data=data,headers=headers,method=method)
        try:
            with self._opener.open(request,timeout=self.o.timeout_seconds) as response:
                raw=response.read(MAX_REGISTRY_BYTES+1)
                if len(raw)>MAX_REGISTRY_BYTES:raise ConfigurationError("Registry response too large")
                result=strict_loads(raw)
                if isinstance(result,dict) and result.get('error') is not None:raise ConfigurationError("Registry API failed")
                return result
        except urllib.error.HTTPError as e:
            if self.o.type=='NACOS' and e.code in (401,403):self._token_until=0
            e.close()
            if allow404 and e.code==404:return None
            raise TransportError("Registry HTTP request failed",retryable=True) from None
        except Exception:
            raise TransportError("Registry request or response failed",retryable=True) from None

    def discover(self):
        """解析各注册格式为同一 Instance；空健康列表会覆盖旧快照。"""
        o=self.o;directory=o.directory(self.protocol)
        if o.type=='CONSUL':
            rows=self._request('GET','/v1/health/service/'+urllib.parse.quote(directory,safe='')+'?passing=true')
            if not isinstance(rows,list):raise ConfigurationError("Invalid Consul response")
            raw=[x['Service']['Meta']['reconcile'] for x in rows if 'reconcile' in x.get('Service',{}).get('Meta',{})]
        elif o.type=='EUREKA':
            response=self._request('GET','/apps/'+directory.upper(),allow404=True)
            if response is None:return []
            rows=response['application']['instance'];rows=rows if isinstance(rows,list) else [rows]
            raw=[x['metadata']['reconcile'] for x in rows if x.get('status')=='UP' and x.get('metadata',{}).get('directory')==directory and 'reconcile' in x.get('metadata',{})]
        elif o.type=='ETCD':
            prefix='/reconcile/'+directory+'/'
            b64=lambda x:base64.b64encode(x.encode()).decode()
            response=self._request('POST','/v3/kv/range',{'key':b64(prefix),'range_end':b64(prefix[:-1]+'0'),'limit':str(o.max_instances+1)})
            if not isinstance(response,dict) or response.get('more'):raise ConfigurationError("Invalid or oversized etcd response")
            rows=response.get('kvs',[])
            raw=[]
            for x in rows:
                key=base64.b64decode(x['key'],validate=True).decode()
                if not key.startswith(prefix):raise ConfigurationError("Wrong etcd directory")
                raw.append(base64.b64decode(x['value'],validate=True))
        else:
            if o.username and time.monotonic()>=self._token_until:
                auth=self._request('POST','/v1/auth/login',{'username':o.username,'password':o.password},form=True)
                token=auth.get('accessToken');ttl=auth.get('tokenTtl')
                if not isinstance(token,str) or not token or type(ttl) is not int or ttl<=0:raise ConfigurationError("Invalid Nacos login response")
                self._token=token;self._token_until=time.monotonic()+max(.1,ttl*.8)
            query={'serviceName':o.service_name+'--'+self.protocol.lower(),'groupName':o.group,'namespaceId':'' if o.namespace=='default' else o.namespace,'healthyOnly':'true'}
            if self._token:query['accessToken']=self._token
            response=self._request('GET','/v1/ns/instance/list?'+urllib.parse.urlencode(query))
            rows=response['hosts']
            if not isinstance(rows,list):raise ConfigurationError("Invalid Nacos response")
            raw=[x['metadata']['reconcile'] for x in rows if x.get('healthy') is True and x.get('enabled') is True and 'reconcile' in x.get('metadata',{})]
        if len(raw)>o.max_instances:raise ConfigurationError("Registry instance limit exceeded")
        return [Instance.parse(x) for x in raw]

    def close(self):
        """urllib请求使用独立有界连接，不持有后台线程。"""
        self._token=None

class ZookeeperRegistry:
    """使用可选Kazoo客户端读取Java临时节点；不自动创建目录或注册实例。"""
    def __init__(self,options,protocol):
        try:
            from kazoo.client import KazooClient
            from kazoo.exceptions import NoNodeError
        except ImportError:raise ConfigurationError("Install reconcile-evidence-sdk[zookeeper]") from None
        self.o=options;self.root='/reconcile/'+options.directory(protocol);self._no_node=NoNodeError
        auth=[('digest',options.username+':'+options.password)] if options.username else None
        self.client=KazooClient(hosts=options.server_address,timeout=max(5,options.timeout_seconds),auth_data=auth)
        try:self.client.start(timeout=options.timeout_seconds)
        except Exception:
            self.client.stop();self.client.close()
            raise TransportError("ZooKeeper connection failed",retryable=True) from None

    def discover(self):
        """断连不能作为空列表；读取过程中消失的节点允许跳过。"""
        if not self.client.connected:raise TransportError("ZooKeeper disconnected",retryable=True)
        deadline=time.monotonic()+self.o.timeout_seconds
        def get(result):return result.get(timeout=max(.001,deadline-time.monotonic()))
        try:children=get(self.client.get_children_async(self.root))
        except self._no_node:return []
        if len(children)>self.o.max_instances:raise ConfigurationError("Registry instance limit exceeded")
        found=[]
        for name in children:
            if not _ID.fullmatch(name):raise ConfigurationError("Invalid ZooKeeper node")
            try:
                raw,_=get(self.client.get_async(self.root+'/'+name))
                if len(raw)>MAX_REGISTRY_BYTES:raise ConfigurationError("Registry instance too large")
                found.append(Instance.parse(raw))
            except self._no_node:continue
        return found

    def close(self):
        """终止连接和Kazoo工作线程。"""
        self.client.stop();self.client.close()

class RegistryEvidenceTransport:
    """一次上报从本地快照选一个节点；重试和故障计数仍由Publisher统一负责。"""
    def __init__(self, protocol, discovery, factory, transport_options, *, _registry=None):
        if not isinstance(discovery,DiscoveryOptions):raise ConfigurationError("DiscoveryOptions required")
        discovery.validate()
        if any(k in transport_options for k in ('host','port')):raise ConfigurationError("REGISTRY conflicts with direct host/port")
        self.o=discovery;self.protocol=protocol;self._factory=factory;self._options=dict(transport_options)
        self._secure=not self._options.get('plaintext',False)
        if protocol=='THRIFT' and self._secure:raise ConfigurationError("Thrift requires explicit plaintext")
        # 用一个无网络直连对象提前校验密钥、TLS和可选依赖；不等首次上报才发现配置错误。
        probe=factory(host='localhost',port=1,**self._options);probe.close()
        self._registry=_registry or (ZookeeperRegistry(discovery,protocol) if discovery.type=='ZOOKEEPER' else HTTPRegistry(discovery,protocol))
        self._lock=threading.RLock();self._refresh_lock=threading.Lock();self._stop=threading.Event()
        self._instances=();self._entries={};self._retired=[];self._index=0;self._closed=False
        self._last_success=0;self._failed=False;self._success_count=0;self._failure_count=0
        try:self.refresh()
        except Exception:self._registry.close();raise
        self._thread=threading.Thread(target=self._poll,name='reconcile-registry',daemon=True);self._thread.start()

    def _poll(self):
        """固定单线程刷新；异常只影响发现状态，不打印凭据或抛给业务线程。"""
        while not self._stop.wait(self.o.refresh_seconds):
            try:self.refresh()
            except Exception:pass

    def _retire(self,key):
        """摘除连接；在途上报结束才释放，避免刷新中断正常请求。"""
        entry=self._entries.pop(key);entry['retired']=True
        if entry['users']:self._retired.append(entry)
        else:entry['client'].close()

    def refresh(self):
        """显式刷新供管理/测试；普通Send不执行此操作。健康空列表立刻生效。"""
        with self._refresh_lock:
            with self._lock:
                if self._closed:raise TransportError("Registry transport closed")
            try:
                found=self._registry.discover()
                if len(found)>self.o.max_instances:raise ConfigurationError("Registry instance limit exceeded")
                selected=tuple(sorted((x for x in found if x.protocol==self.protocol and x.alias==self.o.alias and x.secure==self._secure),key=lambda x:x.id))
                if len({x.id for x in selected})!=len(selected):raise ConfigurationError("Duplicate registry instance ID")
                with self._lock:
                    if self._closed:return
                    self._instances=selected;self._last_success=time.monotonic();self._failed=False;self._success_count+=1
                    for key in list(self._entries):
                        if key not in selected:self._retire(key)
            except Exception:
                with self._lock:
                    self._failed=True;self._failure_count+=1
                    if self.o.max_stale_seconds==0:self._instances=()
                raise TransportError("Registry refresh failed",retryable=True) from None

    def send(self,event):
        """本地轮询选址，连接数包含退役在途连接，避免节点抖动形成无限连接。"""
        with self._lock:
            if self._closed:raise TransportError("Registry transport closed")
            if self._failed and (self.o.max_stale_seconds==0 or time.monotonic()-self._last_success>self.o.max_stale_seconds):
                raise TransportError("Registry cache expired",retryable=True)
            if not self._instances:raise TransportError("No compatible healthy RPC instance",retryable=True)
            target=self._instances[self._index%len(self._instances)];self._index+=1
            entry=self._entries.get(target)
            if entry is None:
                if len(self._entries)+len(self._retired)>=self.o.max_instances:raise TransportError("RPC connection limit reached",retryable=True)
                entry={'client':self._factory(host=target.host,port=target.port,**self._options),'users':0,'retired':False}
                self._entries[target]=entry
            entry['users']+=1
        try:return entry['client'].send(event)
        finally:
            with self._lock:
                entry['users']-=1
                if entry['retired'] and entry['users']==0:
                    entry['client'].close()
                    if entry in self._retired:self._retired.remove(entry)

    def discovery_status(self):
        """只读诊断指标；不暴露注册凭据、节点地址或业务正文。"""
        with self._lock:
            expired=self._failed and (self.o.max_stale_seconds==0 or time.monotonic()-self._last_success>self.o.max_stale_seconds)
            return {'healthyInstances':len(self._instances),'refreshSucceeded':self._success_count,'refreshFailed':self._failure_count,'cacheExpired':expired,'closed':self._closed}

    def close(self):
        """终止轮询并关闭通道；不持业务锁等待注册线程。"""
        with self._lock:
            if self._closed:return
            self._closed=True;self._stop.set()
            entries=list(self._entries.values())+self._retired
            self._entries={};self._retired=[]
        for entry in entries:entry['client'].close()
        self._registry.close()
        if threading.current_thread()!=self._thread:self._thread.join(timeout=self.o.timeout_seconds+1)

    def __enter__(self):return self
    def __exit__(self,*args):self.close()
