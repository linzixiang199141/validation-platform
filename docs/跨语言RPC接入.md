# Python、Go RPC 接入

Python 和 Go 通过标准 gRPC、Thrift 直接对接现有 Java 平台。只替换 SDK 的传输实现，采集配置、双边关联、采样、队列、重试指标和平台比对规则保持同一套语义。

## 一、接入架构与支持范围

```mermaid
flowchart LR
    P[Python Collector] --> PP[Python Publisher]
    G[Go Collector] --> GP[Go Publisher]
    PP --> R[gRPC / Thrift 通道]
    GP --> R
    R --> S[签名信封与真实平台 RPC 入口]
    S --> A[来源认证与租户授权]
    A --> D[证据持久化与幂等归组]
    D --> E[平台规则执行与缺边处理]
    E --> U[对账结果与异常分析]
    S --> C[接收回执或明确错误]
    C --> M[SDK 投递计数与有限重试]
```

| 协议 / 能力 | Python | Go | 平台对应入口 |
|---|---|---|---|
| HTTP/HTTPS | 已支持 | 已支持，核心模块零第三方依赖 | validation-server |
| gRPC | 可选 grpc extra | validation-transport-go-rpc | validation-transport-grpc-server |
| Thrift | 可选 thrift extra | validation-transport-go-rpc | validation-transport-thrift-server |
| RPC 直连 | 已支持，host+port | 已支持，Host+Port | 监听指定端口 |
| RPC 注册中心发现 | Nacos / ZooKeeper / Consul / Eureka / etcd | Nacos / ZooKeeper / Consul / Eureka / etcd | 复用平台Java统一注册目录 |
| Dubbo / SOFARPC / bRPC / Tars | 未适配，明确拒绝 | 未适配，明确拒绝 | 已有 Java 适配，不等于非 Java 已互通 |
| RocketMQ SDK 上报 | 未实现 | 未实现 | 已有 Java 消费入口 |

当前 Dubbo Java 入口不是 Triple，不能直接拿其他语言 Triple 客户端替代。所有未实现协议均不会静默切换 HTTP。本次未增加协议故障时自动切换其他通道的逻辑。

## 二、平台先开放接收入口

在平台发行包选择需要的协议，或在自己的 Spring 平台应用引入对应 server 模块。构建命令从仓库根目录执行：

```bash
mvn -s config/maven-settings.xml -pl validation-server-distribution -am -Pgrpc,thrift package
```

在现有数据库、平台管理身份配置基础上加入：

```yaml
validation:
  server:
    rpc:
      secrets:
        trade-target: ${RECONCILE_RPC_SECRET}
    ingress:
      grpc:
        enabled: true
        host: 127.0.0.1
        port: 9091
        discovery:
          mode: DIRECT
      thrift:
        enabled: true
        host: 127.0.0.1
        port: 9092
        discovery:
          mode: DIRECT
```

只需要一种协议就仅打包、启用那一种。对外部署将监听地址配置为实际网卡或0.0.0.0，客户端填写可达地址，不能填0.0.0.0。端口、身份和密钥均从部署配置注入；RPC 密钥至少16字符，独立于 HTTP Bearer token。

当前默认 Java gRPC 和 Thrift 监听都是明文。示例显式启用 plaintext；gRPC 加密连接需要服务端 GrpcEvidenceServer 的 ServerBuilder 配置 TLS 或经过已配置 TLS 的入口。Python/Go gRPC 默认验证 TLS，不能连接明文端口后自动降级。Thrift 当前仅支持 binary/unframed 明文，不支持 framed、compact 或 TLS。

规则计划先在平台发布并授权 trade-target 上报 CANDIDATE。两侧计划归属 appId、sceneId、planId、runId、stage、matchKey 必须对齐。身份、字段映射和计划示例见 [跨语言接入](跨语言接入.md)。

## 三、Python 接入

安装自己使用的通道即可，HTTP-only 无需安装 RPC extras：

```bash
python -m pip install './validation-sdk-python[grpc]'
# 或选择 [thrift]，两种都要则选择 [rpc]
```

```python
import os
from reconcile_sdk import Collector, EvidencePublisher, DeliveryOptions
from reconcile_sdk.rpc import create_rpc_transport

with create_rpc_transport(
    "GRPC", mode="DIRECT", host="127.0.0.1", port=9091,
    principal="trade-target", secret=os.environ["RECONCILE_RPC_SECRET"],
    timeout_seconds=3, plaintext=True,
) as transport:
    # 实际服务在初始化时创建并复用，关闭时先排空 publisher 再关闭通道。
    with EvidencePublisher(transport, DeliveryOptions()) as publisher:
        collector = Collector.from_config("reconcile.json", publisher)
        collector.capture("limit-candidate",
            args=[{"bizRequestNo": "request-1001", "ruleCode": "daily"}],
            result={"pass": True})
```

Thrift 将协议改为 THRIFT、端口改为9092。可直接构造 GrpcEvidenceTransport、ThriftEvidenceTransport。完整脚本见 [limit_rpc.py](../validation-sdk-python/docs/examples/limit_rpc.py)，复制现有 Python bindings 即可复用关联。

gRPC 自定义 CA 使用 root_certificates（PEM bytes），客户端证书使用 private_key 与 certificate_chain 配套传入；plaintext 必须为 false。Thrift 每请求独立连接，避免共享协议对象的并发问题。Python socket 的 DNS 解析受系统 resolver 约束，不能将超时视为可强杀 DNS 的期限。

## 四、Go 接入

引入独立 [Go RPC 模块](../validation-transport-go-rpc/README.md)，它实现核心 SDK 的 EvidenceTransport。Go HTTP-only 应用不需要引入该模块。

```go
transport, err := rpc.New("THRIFT", rpc.Options{
    Host: "127.0.0.1", Port: 9092,
    Principal: "trade-target", Secret: os.Getenv("RECONCILE_RPC_SECRET"),
    Timeout: 3*time.Second, Plaintext: true, DiscoveryMode: "DIRECT",
})
if err != nil { return err }
publisher, err := reconcile.NewPublisher(transport, reconcile.DefaultDeliveryOptions())
```

完整 import、本地 require/replace、生命周期和 [可运行代码](../validation-transport-go-rpc/docs/examples/limit_rpc_go.go) 见模块文档。Go RPC 模块最低声明1.23，核心 HTTP模块仍为1.22；此次实际测试环境为Go1.27.3。

## 五、协议与投递结果

```mermaid
sequenceDiagram
    participant B as 业务应用
    participant SDK as 语言SDK
    participant RPC as 平台RPC入口
    participant DB as 平台存储
    participant Engine as 平台规则执行
    B->>SDK: 采集真实结果，冻结eventId与正文
    SDK->>SDK: 签名principal加换行加原始正文
    SDK->>RPC: gRPC StringValue / Thrift string
    RPC->>RPC: 验签、授权、解析事件
    RPC->>DB: 持久化并按共同键归组
    RPC-->>SDK: code与ACCEPTED或DUPLICATE回执
    SDK->>SDK: 投递指标，临时故障有限重试原事件
    DB->>Engine: 满足条件后执行平台规则
    Engine->>DB: 保存MATCH、DIFF或其他最终状态
```

gRPC 方法为 /reconcile.v1.Evidence/Submit，请求和响应均为 google.protobuf.StringValue。Thrift 方法为 submit，参数1为签名信封字符串，返回字段0为回执字符串。复用现有 evidence.proto / evidence.thrift，不涉及 Java 对象序列化。

```json
{
  "principal": "trade-target",
  "body": "原始事件JSON字符串",
  "signature": "Base64(HMAC-SHA256(secret, principal + 换行 + body))"
}
```

```json
{"code":200,"message":null,"receipt":{"id":"平台caseId","status":"ACCEPTED"}}
```

签名中的正文不得被重新排序或改写。重复发送保留 eventId、observedAt 和全部原始字节；相同事件身份但内容变化返回409。401/403、409、畸形响应等不会无限重试；网络故障、429、5xx可由 Publisher 有限重试。RPC层不额外叠加框架重试。平台回执与最终对账状态分开。

采集 1 MiB、RPC消息2 MiB上限包含转义和协议开销。业务需只采集必要字段。客户端无 Outbox 或本地消息表，ASYNC是有界内存投递。投递失败与丢弃从 SDK 指标读取；缺边与最终质量从平台查询。

## 六、验收与测试入口

先安装 Python RPC extras，Go RPC模块先执行go mod download；Java测试启动Go桥接时禁止在线下载依赖。可以用VALIDATION_PYTHON、VALIDATION_GO选择已准备好的工具链。

```bash
PYTHONPATH=validation-sdk-python/src python -m unittest discover -s validation-sdk-python/tests_rpc -v
# 在 validation-transport-go-rpc 目录执行 go test -race ./... 及 go vet ./...

mvn -s config/maven-settings.xml -pl validation-examples -am   -Dtest=CrossLanguageRpcIT,CrossLanguageContractTest   -Dsurefire.failIfNoSpecifiedTests=false test
```

CrossLanguageRpcIT 为显式执行的集成测试，普通 Maven test 不自动要求 Python RPC extras。测试真实启动现有 Java gRPC/Thrift 服务、隔离H2及随机本机端口，运行Python×gRPC、Python×Thrift、Go×gRPC、Go×Thrift。断言MATCH、DIFF、MISSING、乱序、DUPLICATE、409内容冲突和401错误签名；原HTTP三项跨语言契约测试同步回归。

独立协议测试还覆盖超时、关闭、取消、并发、畸形响应、安全配置拒绝及TLS验证。本次不代表已完成生产压测或全部语言版本兼容矩阵。注册发现的完整配置、验证范围与兼容约束见 [Python/Go注册发现](Python-Go注册发现.md)。
