# Go RPC 上报通道

公共组件包装、HTTP/gRPC 自动采集适配和源消息接入见 [低侵入数据采集](../docs/低侵入数据采集.md)。

新增统一客户端入口，复用原有协议和采集配置；最小代码、资源所有权与四步向导见 [简化接入](../docs/简化接入与平台演进.md)。

独立可选 Go module `io.reconcile/validation-transport-go-rpc`，包名 `evidencerpc`。通过 gRPC 或 Thrift 将 Go SDK 的冻结事件上报到现有 Java 平台；平台统一认证、关联、比对和存储。业务不需要实现 RuleValidator，不建本地消息表。

## 一、依赖与安装

本模块 go.mod 声明 Go 1.23，使用官方 gRPC、protobuf 和 Apache Thrift Go 库；本机在 Go 1.27.3 验收。HTTP-only 应用继续仅使用标准库模块 validation-sdk-go。当前模块未发布到公共仓库。

业务自己的 go.mod 需要同时声明两个本地映射。依赖模块内部的 replace 不会替业务主模块生效：

```go
require (
    io.reconcile/validation-sdk-go v0.0.0
    io.reconcile/validation-transport-go-rpc v0.0.0
)
replace io.reconcile/validation-sdk-go => /你的路径/validation-platform/validation-sdk-go
replace io.reconcile/validation-transport-go-rpc => /你的路径/validation-platform/validation-transport-go-rpc
```

在业务项目内执行 go mod tidy。依赖版本由本模块 go.mod/go.sum 固定，升级需重跑互通测试。

## 二、选择通道并装配 SDK

```go
import (
    "context"
    "os"
    "time"
    reconcile "io.reconcile/validation-sdk-go"
    rpc "io.reconcile/validation-transport-go-rpc"
)

// 以下放在应用初始化函数中；端口与服务端实际监听一致。
transport, err := rpc.New("GRPC", rpc.Options{
    Host: "127.0.0.1", Port: 9091,
    Principal: "trade-target", Secret: os.Getenv("RECONCILE_RPC_SECRET"),
    Timeout: 3*time.Second, DiscoveryMode: "DIRECT",
    Plaintext: true, // 对接当前本地 Java 明文入口时显式设置。
})
if err != nil { return err }
options := reconcile.DefaultDeliveryOptions()
publisher, err := reconcile.NewPublisher(transport, options)
if err != nil { transport.Close(); return err }
collector, err := reconcile.LoadCollector("reconcile-go.json", publisher)
if err != nil { return err }

// 采集当时真实结果，关联规则沿用平台下载的 bindings。
collector.Capture(ctx, "limit-candidate", reconcile.Observation{
    Args: []any{map[string]any{"bizRequestNo": requestID, "ruleCode": "daily"}},
    Result: map[string]any{"pass": actualPass},
})

// 应用关闭钩子：先排空 Publisher，再释放 RPC 连接。
shutdown, cancel := context.WithTimeout(context.Background(), 5*time.Second)
defer cancel()
publisher.Close(shutdown)
transport.Close()
```

Thrift 将协议改为 THRIFT、端口改为9092，保持 Plaintext=true。也可直接使用 NewGRPCTransport 或 NewThriftTransport，返回类型均满足核心 EvidenceTransport。

完整可运行程序：[limit_rpc_go.go](docs/examples/limit_rpc_go.go)，复用 [Go 采集配置](../validation-sdk-go/docs/examples/reconcile-go.json)：

```bash
cd validation-transport-go-rpc
go run ./docs/examples -protocol GRPC -port 9091 -plaintext -request-id request-1001
go run ./docs/examples -protocol THRIFT -port 9092 -plaintext -request-id request-1001
```

先通过环境安全注入 RECONCILE_RPC_SECRET。示例来源主体为 trade-target，两侧 appId 仍使用计划归属 trade-source，不能混淆来源身份与计划归属。

## 三、协议与安全边界

| 事项 | 实现 |
|---|---|
| gRPC | /reconcile.v1.Evidence/Submit；请求/响应均为 protobuf StringValue |
| Thrift | Evidence.submit(string envelope)；strict binary、unframed TCP |
| 身份 | principal + 换行 + 冻结正文的 HMAC-SHA256，Base64 签名 |
| gRPC TLS | 默认开启并验证证书；TLSConfig 可配置 CA/客户端证书，不允许 InsecureSkipVerify |
| Java 本地入口 | 默认明文；客户端需显式 Plaintext=true；TLS 需在服务端 builder 或网关配置 |
| Thrift TLS | 当前未支持，含 TLS 配置会拒绝，不静默忽略 |
| 寻址 | DIRECT指定Host/Port；REGISTRY使用DiscoveryOptions，支持五种统一注册目录 |
| Dubbo / SOFARPC / bRPC / Tars | 尚无本 Go 模块适配，工厂拒绝这些协议 |

gRPC 复用并发安全连接；Thrift 每次请求独立连接。两者响应 context 取消及单次总超时，Close 会关闭连接。gRPC 库重试关闭，由核心 Publisher 统一控制次数、退避和指标；SDK 内存队列不提供进程崩溃后的补偿。

最大事件 1 MiB、RPC 协议消息 2 MiB；转义和协议开销可能让合法大小事件超出消息限额，此时拒绝发送。回执只需少量字段，Go 按核心 JSON 解析器额外限制为 1 MiB。ACCEPTED/DUPLICATE 代表平台接收，不代表最终 MATCH。

网络失败、通道超时、429、5xx 可有限重试；主动取消、401/403/409、畸形回执与协议错误不重试。每次重试复用原 Event，禁止重建 eventId 或 observedAt。

## 四、平台准备与互通验收

服务端配置、两种语言支持矩阵和 Java 互通验收命令见 [跨语言 RPC 接入](../docs/跨语言RPC接入.md)。平台需要引入对应服务端模块并启用监听，原来只部署 HTTP 时不会自动提供 RPC。

```bash
cd validation-transport-go-rpc
go test -race ./...
go vet ./...
```

本模块覆盖签名原文字节、回执分类、不支持配置、并发上报、关闭、取消、超时、TLS可信和不可信证书、Thrift响应头。真实 Java 互通覆盖 MATCH、DIFF、MISSING、乱序、重复、内容冲突409和错误签名401。尚未执行多版本 Go 兼容矩阵及生产压力测试。注册发现已接入，具体测试边界见下节。

## 五、代码入口

| 文件 | 用途 |
|---|---|
| transport.go | Options、协议工厂、签名和统一回执处理 |
| grpc.go | gRPC 连接、TLS、deadline、方法调用 |
| thrift.go | Thrift socket、总时限、有界协议读写与关闭 |
| transport_test.go | 独立 RPC 测试及 TLS 验证 |
| internal/javabridge | Java 集成测试启动的 Go 客户端，不是业务接入入口 |

## 六、注册发现

Options.DiscoveryMode="REGISTRY"时配置DiscoveryOptions并留空Host/Port。支持Nacos、ZooKeeper、Consul、Eureka、etcd，复用Java已发布元数据。DiscoveryOptions允许配置服务、环境、分组、别名、凭据、刷新/超时、旧地址期限与实例上限。Go的MaxStale零值表示查询失败后立即禁用缓存。

完整示例见 [Python/Go注册发现](../docs/Python-Go注册发现.md)。discovery.go负责生命周期、选址和连接引用；registry_http.go负责四种REST适配；registry_zookeeper.go负责独占会话。Status()提供脱敏诊断。SOFARegistry/Tars原生目录和其余RPC数据通道仍明确拒绝。
