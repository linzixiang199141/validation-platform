# Python、Go 注册发现接入

两种语言的 gRPC、Thrift 通道同时支持 DIRECT 直连和 REGISTRY 注册发现。注册发现读取平台已有 Java 注册目录，后台维护健康节点快照，上报时在本地轮询选址，不在业务请求线程查询注册中心。

## 一、能力与目录约定

| 注册中心 | Python / Go | 读取协议与认证 | 地址示例 |
|---|---|---|---|
| Nacos | 已实现 | v1兼容API，用户名密码登录并缓存token | http://127.0.0.1:8848/nacos |
| ZooKeeper | 已实现 | 原生客户端，支持digest认证；Python可选Kazoo依赖 | 127.0.0.1:2181,127.0.0.1:2182 |
| Consul | 已实现 | health/service，只读取passing；支持ACL token | http://127.0.0.1:8500 |
| Eureka | 已实现 | apps查询，只读取UP，支持Basic认证 | http://127.0.0.1:8761/eureka |
| etcd | 已实现 | v3 JSON gateway，支持认证token | http://127.0.0.1:2379 |
| SOFARegistry / Tars Locator | 未实现 | 原生目录不等于平台统一目录，配置立即拒绝 | 不接受 |

这些能力用于 gRPC / Thrift。Dubbo、SOFARPC、bRPC、Tars 的 Python/Go 数据通道仍未实现，不能因为注册中心支持而选用这些协议；配置会拒绝，也不会静默改为 HTTP。

Java 默认注册维度：serviceName=reconcile-evidence、namespace=default、group=DEFAULT_GROUP、alias=Reconcile.Evidence.Service。两侧必须一致。

- Consul服务名：namespace--group--serviceName--协议小写；Meta.reconcile存实例JSON。
- Eureka应用名：以上目录的大写；metadata.directory保留原目录，metadata.reconcile存实例JSON。
- etcd键：/reconcile/目录/实例ID；value是实例JSON，节点租约仍由服务端维护。
- ZooKeeper节点：/reconcile/目录/实例ID；数据为实例JSON，由Java发布方持有临时节点会话。
- Nacos服务名：serviceName--协议小写；namespace和group使用Nacos对应维度。metadata.reconcile存实例JSON，default映射公共namespace。

```json
{
  "id": "server-instance-1",
  "host": "10.0.0.10",
  "port": 9091,
  "protocol": "GRPC",
  "alias": "Reconcile.Evidence.Service",
  "secure": false
}
```

元数据仅含公开路由字段。RPC密钥与注册中心凭据分开，通过部署配置注入，不能放入元数据或采集规则。客户端必须同时匹配protocol、alias和secure，过滤错误协议、其他别名和TLS不一致的节点。

## 二、执行流程

```mermaid
flowchart LR
    Java[平台Java协议入口] -->|注册、续约、摘除| Registry[所选注册中心]
    Poll[SDK固定后台刷新器] -->|查询健康节点| Registry
    Registry --> Validate[校验目录、实例上限、协议、别名与TLS]
    Validate --> Cache[本地不可变节点快照]
    Capture[真实结果采集] --> Publisher[Publisher有界投递]
    Publisher --> Select[本地轮询选一个节点]
    Cache --> Select
    Select --> RPC[gRPC或Thrift连接]
    RPC --> Platform[平台验签、授权、归组与比对]
    Poll -->|查询失败| Stale[按最后成功时间限制旧地址有效期]
    Stale --> Cache
```

启动先同步查询一次，失败即关闭资源并返回初始化错误；查询成功但无匹配实例可完成初始化，上报时明确失败。初始化错误由应用启动配置处理，不会自动把整个业务设为不可用；业务方可决定是否启用采集组件。

后台单线程/单goroutine按周期刷新。每次Send只选一个节点，重试由Publisher控制，下一次重试可以轮询到不同节点，但仍发送同一个冻结事件。

成功返回空目录立即清空旧节点，不沿用已下线实例。注册中心查询失败时，允许在配置的maxStale窗口内使用旧快照；窗口从最近一次成功查询开始计算，不在每次失败时延长。配置0表示发现失败后立即禁止使用缓存。

节点ID、地址、端口、别名或TLS变化会更新连接。摘除节点的在途请求完成后释放连接；关闭整个传输实例时取消所有连接。连接总上限包含退役但仍在途的连接，避免节点频繁变更导致资源无限增长。

## 三、平台服务端准备

以 gRPC + Consul 为例，发行包启用grpc、registry-consul两个构建profile；对应Thrift时替换协议配置即可。服务端既有配置说明见 [注册中心与直连接入](注册中心与直连接入.md)。

```yaml
validation:
  server:
    rpc:
      secrets:
        trade-target: ${RECONCILE_RPC_SECRET}
    ingress:
      grpc:
        enabled: true
        host: 0.0.0.0
        port: 9091
        alias: Reconcile.Evidence.Service
        discovery:
          mode: REGISTRY
          type: CONSUL
          server-address: http://127.0.0.1:8500
          service-name: reconcile-evidence
          namespace: default
          group: DEFAULT_GROUP
          advertise-host: ${RECONCILE_ADVERTISE_HOST}
          token: ${CONSUL_TOKEN}
          secure: false
```

advertise-host填写业务应用可达的地址，不能是0.0.0.0。当前默认Java gRPC监听是明文，所以客户端plaintext=true且注册元数据secure=false；TLS必须先在实际服务端或入口启用，不能仅修改元数据宣称加密。

## 四、Python 配置

使用Consul、Eureka、etcd、Nacos的REST查询不增加第三方运行依赖；ZooKeeper另装zookeeper extra。RPC通道依赖仍按需要选择。

```bash
python -m pip install './validation-sdk-python[rpc,zookeeper]'
```

```python
import os
from reconcile_sdk import Collector, EvidencePublisher, DeliveryOptions
from reconcile_sdk.rpc import DiscoveryOptions, create_rpc_transport

transport = create_rpc_transport(
    "GRPC", mode="REGISTRY",
    principal="trade-target", secret=os.environ["RECONCILE_RPC_SECRET"],
    plaintext=True, timeout_seconds=3,
    discovery=DiscoveryOptions(
        type="CONSUL", server_address="http://127.0.0.1:8500",
        token=os.environ["CONSUL_TOKEN"],
        service_name="reconcile-evidence", namespace="default", group="DEFAULT_GROUP",
        alias="Reconcile.Evidence.Service",
        timeout_seconds=3, refresh_seconds=5,
        max_stale_seconds=30, max_instances=256,
    ),
)
publisher = EvidencePublisher(transport, DeliveryOptions())
collector = Collector.from_config("reconcile.json", publisher)
# 复用原来的collector.capture(...)采集业务真实结果。
print(transport.discovery_status())
# 应用关闭时先排空投递，再关闭发现和连接。
publisher.close(timeout=5)
transport.close()
```

REGISTRY模式不能同时传host/port。直连继续使用create_rpc_transport("GRPC",mode="DIRECT",host=...,port=...)，此时不能传discovery。

Thrift改为THRIFT，注册服务自动使用thrift目录，且必须plaintext=true。REST注册查询响应最多4 MiB，禁止重定向和URL内嵌账户，HTTP(S)默认验证证书。Python网络超时受socket和系统DNS解析约束，不等于可强杀线程的期限。

可运行样例：[registry_rpc.py](../validation-sdk-python/docs/examples/registry_rpc.py)，通过RECONCILE_REGISTRY_TYPE、RECONCILE_REGISTRY_ADDRESS及对应认证环境变量配置。

## 五、Go 配置

继续使用validation-transport-go-rpc独立模块，核心validation-sdk-go的HTTP接入仍无第三方依赖。ZooKeeper客户端只进入可选RPC模块。

```go
import (
    "os"
    "time"
    reconcile "io.reconcile/validation-sdk-go"
    rpc "io.reconcile/validation-transport-go-rpc"
)

transport, err := rpc.New("GRPC", rpc.Options{
    Principal: "trade-target", Secret: os.Getenv("RECONCILE_RPC_SECRET"),
    Plaintext: true, Timeout: 3*time.Second,
    DiscoveryMode: "REGISTRY",
    Discovery: &rpc.DiscoveryOptions{
        Type: "CONSUL", ServerAddress: "http://127.0.0.1:8500",
        Token: os.Getenv("CONSUL_TOKEN"),
        ServiceName: "reconcile-evidence", Namespace: "default", Group: "DEFAULT_GROUP",
        Alias: "Reconcile.Evidence.Service",
        Timeout: 3*time.Second, Refresh: 5*time.Second,
        MaxStale: 30*time.Second, MaxInstances: 256,
    },
})
if err != nil { return err }
publisher, err := reconcile.NewPublisher(transport, reconcile.DefaultDeliveryOptions())
// 其余Collector与关闭流程沿用Go SDK文档。
```

Go未配置MaxStale时零值表示立即禁用故障缓存；Python默认30秒。需要相同行为时两端明确配置同一数值。

通过rpc.NewRegistryTransport也能取得具体类型，调用Status()查看发现诊断。Go使用独占ZooKeeper会话，正常刷新复用连接，查询超时/断连时关闭会话，下次刷新重新连接和认证。

可运行样例：[registry_rpc_go.go](../validation-transport-go-rpc/docs/examples/registry/registry_rpc_go.go)。支持与Python相同的注册类型和认证环境变量。

## 六、其他 RPC 的兼容范围

| 平台现有协议 | 本次Python/Go通道 | 不能直接等同的实现 |
|---|---|---|
| gRPC StringValue | 已支持直连和五种统一注册目录 | 不依赖Java对象序列化 |
| Thrift strict binary/unframed | 已支持直连和五种统一注册目录 | framed/compact需另行适配，当前拒绝 |
| Dubbo | 未实现 | 当前Java入口为Dubbo协议；其他语言Triple客户端不能直接替代 |
| SOFARPC Bolt | 未实现 | 需适配当前接口和序列化，不能仅发送同名JSON方法 |
| bRPC baidu_std | 未实现 | protobuf消息相同仍需适配baidu_std封包和元数据 |
| Tars | 未实现 | 需匹配现有servant、IDL生成和原生编解码 |

这些协议未被伪装为已支持。若业务选用它们，构造时抛出配置错误；平台可以同时开放gRPC/Thrift供Python、Go接入。

## 七、验证记录与边界

已执行20种组合：5种注册目录×Python/Go×gRPC/Thrift。每种组合实际调用JavaRPC入口，使用隔离H2验证MATCH、DIFF、MISSING、乱序、重复、冲突409和错误签名401。直连RPC四项及原HTTP/契约三项同步通过。

ZooKeeper使用真实本机临时服务，Java现有发布器写入临时节点，Python/Go读取。Nacos、Consul、Eureka、etcd使用本机REST协议夹具；已验证目录、健康过滤和认证报文，但尚未连接真实部署集群，不能把这项验证写成真实集群验收。Nacos部署需提供v1兼容API，etcd需启用v3 JSON gateway。

单元测试覆盖轮询、请求不查注册中心、空目录清空、故障缓存到期、在途连接摘除、实例上限、凭据/地址模式冲突、协议/别名/TLS隔离。Go执行-race和go vet。生产压测、所有注册中心版本矩阵、SOFARegistry/Tars原生目录及其余RPC数据通道不在已验收范围内。

```bash
PYTHONPATH=validation-sdk-python/src python -m unittest discover -s validation-sdk-python/tests_rpc -v
# 在validation-transport-go-rpc目录执行go test -race ./...和go vet ./...
mvn -s config/maven-settings.xml -pl validation-examples -am \
  -Dtest=CrossLanguageDiscoveryIT,CrossLanguageRpcIT,CrossLanguageContractTest \
  -Dsurefire.failIfNoSpecifiedTests=false test
```

集成测试需要安装Python rpc与zookeeper extras，并预下载Go模块依赖；测试桥接执行期间不在线下载工具链。上述RPC集成测试需要显式选择，不给仅HTTP的默认测试引入Python第三方运行依赖。
