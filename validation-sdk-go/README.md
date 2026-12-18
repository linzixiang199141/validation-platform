# Go 采集与 HTTP 上报 SDK

可选开启 [文件缓冲与异步补传](../docs/文件缓冲与异步补传.md)：断网保留冻结事件，重启恢复，不建业务消息表。

公共组件包装、HTTP/gRPC 自动采集适配和源消息接入见 [低侵入数据采集](../docs/低侵入数据采集.md)。

新增统一客户端入口，复用原有协议和采集配置；最小代码、资源所有权与四步向导见 [简化接入](../docs/简化接入与平台演进.md)。

独立 Go module `io.reconcile/validation-sdk-go`，包名 `reconcile`。核心采集/投递包运行时只使用 Go 标准库；可选 httpcapture 包使用 httpsnoop 保持 HTTP 接口行为，不依赖 Spring、Java、本地数据库或业务 RuleValidator。go.mod 声明 Go 1.22，当前本机使用 Go 1.27.3 验收；其他版本尚未执行兼容矩阵。

## 一、安装与模块边界

当前为本地源码模块，尚未发布到公共仓库。在接入方 go.mod 中添加依赖和本地路径映射：

```go
require io.reconcile/validation-sdk-go v0.0.0

replace io.reconcile/validation-sdk-go => /你的本地路径/validation-platform/validation-sdk-go
```

然后业务代码导入：

```go
import reconcile "io.reconcile/validation-sdk-go"
```

这里的 module 名称是本地引用标识，不是一个已经上线的下载地址。发布到公司代码仓库时再统一调整 module 路径和引用。业务项目在自己的 Go module 内执行 go mod tidy，不需要把整个 Java 工程加到构建中。

| 文件或目录 | 能力 |
|---|---|
| collector.go | 读取 bindings，采样、取值、采集真实结果与依据 |
| correlation.go | RULE 字段映射及 context.Context 关联 |
| event.go | 事件校验、冻结快照和回执模型 |
| publisher.go | 有界队列、固定 worker、重试、指标与关闭 |
| transport.go | HTTP/HTTPS 通道及可扩展 EvidenceTransport 接口 |
| internal/jsonvalue | 有界 JSON、精确数字及 Java 兼容关联键编码 |
| internal/javabridge | 验收程序，由 Java 测试启动，业务不用接入 |
| docs/examples | 可运行限额采集样例和配置 |

## 二、平台配置与双方关联

平台先发布 [限额限次计划](../docs/examples/limit-onboarding/plan.json)，授权 BASELINE 来源 trade-source、CANDIDATE 来源 trade-target。两侧 appId 都填计划归属 trade-source；当前发送来源由应用令牌决定，不能拿 appId 冒充身份。

Go [采集配置](docs/examples/reconcile-go.json) 与现有 [Java BASELINE 配置](../docs/examples/limit-onboarding/reconcile-baseline.json) 配套：runId 均为 onboarding-001。Java requestId 与 Go bizRequestNo 映射为 operation；Java limitRuleId 与 Go ruleCode 映射为 item。双方提取的值、别名及转换一致就得到共同关联键。

结果字段不必相同：Java 的 allowed 和 Go 的 pass 由平台 FIELD_COMPARE 规则分别取值并比较，客户端不执行规则。

LoadCollector 只读取 reconcile.json 的 bindings，拒绝未知 binding 字段和非空 Java methods/scopes。Java 根级线程池、传播、定时拉取等设置不会自动应用；Go 在 NewPublisher 中明确配置。

## 三、最小接入

以下代码放在业务初始化和服务方法中。Publisher/HTTPTransport 按应用生命周期复用，不要每个请求都创建线程池。

```go
transport, err := reconcile.NewHTTPTransport(
    os.Getenv("RECONCILE_URL"),
    os.Getenv("RECONCILE_TOKEN"),
    3*time.Second,
)
if err != nil { return err }
options := reconcile.DefaultDeliveryOptions()
options.Overflow = reconcile.DropAndCount // 可选 reconcile.CallerRuns
publisher, err := reconcile.NewPublisher(transport, options)
if err != nil { return err }
collector, err := reconcile.LoadCollector("reconcile-go.json", publisher)
if err != nil { return err }

// 这里的 pass、usedCount、limitCount 使用业务当时真实值。
accepted := collector.Capture(ctx, "limit-candidate", reconcile.Observation{
    Args: []any{map[string]any{"bizRequestNo": requestID, "ruleCode": ruleCode}},
    Result: map[string]any{"pass": pass},
    Context: map[string]any{"usedCount": usedCount, "limitCount": limitCount},
})
_ = accepted // 接入方可读取返回值；失败会计入 publisher.Metrics()。
```

关闭钩子使用独立的有界 context，避免直接复用已经取消的业务请求 context：

```go
shutdown, cancel := context.WithTimeout(context.Background(), 5*time.Second)
defer cancel()
drained := publisher.Close(shutdown)
transport.CloseIdleConnections()
metrics := publisher.Metrics()
_ = drained
_ = metrics
```

完整程序：[limit_go.go](docs/examples/limit_go.go)。先通过环境变量配置平台地址和 CANDIDATE 应用令牌，再从模块目录执行：

```bash
cd validation-sdk-go
go run ./docs/examples -request-id request-1001 -rule-code daily
```

示例使用同步发送，便于确认平台接收。它不是实际限额决策实现，只采集演示结果；生产接入把它替换为业务已经产生的值。

## 四、上下文关联与跨 goroutine

RULE 适合双方可以独立提取共同业务键的场景；CONTEXT 适合已有公共入口建立业务关联键的场景。

```go
correlated, err := reconcile.WithCorrelation(ctx, "LIMIT_CHECK", sharedBusinessKey)
if err != nil { return err }
// 对应 binding 的 correlationMode 必须配置为 CONTEXT。
go func(c context.Context) {
    collector.Capture(c, "context-binding", observation)
}(correlated)
```

Go 不使用 goroutine local；业务必须显式传递派生 context。新 context 不会修改父 context，同一条调用链可以嵌套不同场景。跨 HTTP/RPC/MQ 仍需双方中间件提取、传递和恢复共同键，SDK 不自动透传网络头，也不把 traceId 自动当业务键。

Capture 拒绝已经取消的 context；事件成功入异步队列后，SDK 使用自己的生命周期 context 发送，不再持有请求 context。SYNC 和 CallerRuns 尊重调用者取消。

## 五、数据和精度约束

快照仅接受 JSON 标量、字符串键 map、slice/array 和 json.Number。结构体、指针、ORM 实体、自定义 MarshalJSON 对象不会被 SDK 执行，业务需显式挑选需要字段，避免采集触发查库或自定义序列化。

外部 JSON 使用 DecodeSnapshot 读取，它保留 json.Number、拒绝重复键、尾随内容及无效 Unicode。不要先用默认 json.Unmarshal 把大整数转成 float64。整型关联键保持整数；金额/小数采用精确字符串并配置 DECIMAL。float32/float64 即使值为 1.0 也不能作为关联键。

支持嵌套 JSON Pointer、数组下标和 ~0/~1 转义；缺字段与显式 null 区分。浮点数可作为普通结果数据，但金额精度由调用方负责。快照限制 1 MiB、10000 节点、64 层。序列化、复制和取键在采集调用 goroutine 中执行，ASYNC 只将网络投递异步化。

调用过程中不要并发修改传入 map/slice；Capture 返回后冻结事件不受原数据修改影响。COMMITTED 阶段在事务确认提交成功后采集，SDK 不拦截 Go 数据库事务。

## 六、投递策略与故障处理

| 选项 | 默认和含义 |
|---|---|
| Mode | ASYNC；可选 SYNC |
| Overflow | DROP_AND_COUNT；可选 CALLER_RUNS，会增加调用方延迟 |
| Capacity / Workers | 等待队列 1024，固定 worker 2；不存在每事件无限新建 goroutine |
| Attempts | 最多 3 次，包含首次发送 |
| AttemptTimeout | 每次通道调用 3 秒，可配置 |
| Backoff | DefaultDeliveryOptions 为 50ms，指数退避加扰动，上限 2 秒；显式 0 可禁用等待 |

HTTPTransport 另有请求总时限，默认验证 TLS、拒绝重定向、限制回执大小。网络错误、429、5xx 可以有限重试；401/403/409/422 等不盲目重试。重试沿用同一 Event，eventId、observedAt 和正文不变化。

| 返回或指标 | 语义 |
|---|---|
| Capture=true（采样跳过） | 策略跳过，SampledOut 增加 |
| Publish=true（ASYNC） | 入队成功，不是平台确认 |
| Publish=true（SYNC/CallerRuns） | 平台 ACCEPTED/DUPLICATE，不是对账通过 |
| Queued / Delivered | 入队 / 平台确认数量 |
| Failed / CaptureFailed | 总失败 / 采集失败，后者是前者的子项 |
| Dropped / ShutdownDropped | 满队列丢弃 / 关闭超时丢弃，也是失败子项 |
| Retried / CallerRuns / ClosedRejected | 重试 / 调用方执行 / 关闭后拒绝 |

Flush/Close 返回 true 代表已处理完，不保证全部发送成功；根据 Delivered、Failed 和平台缺边监控判断质量。内存模式 Close 停止提交、排空队列，超时取消网络和重试并丢弃待处理数据。始终不建本地消息表；默认内存模式无持久化补偿，进程崩溃可能丢数据。开启文件模式后 Close 停止补传并保留未确认文件，积压时返回未排空错误，下一次同目录启动恢复。

EvidenceTransport.Send 是扩展接口，自定义通道必须并发安全、响应 context 取消并返回真实 Receipt。SDK 隔离通道 panic，但无法强行终止一个无视 context 的扩展；不会通过创建额外 goroutine 把阻塞隐藏起来。

## 七、测试和支持范围

```bash
cd validation-sdk-go
go test -race -count=1 -timeout=90s ./...
go vet ./...
```

Java/Go 真实联调在 CrossLanguageContractTest，使用隔离 H2 和随机端口，覆盖 MATCH、DIFF、MISSING、乱序、重复、内容冲突、身份拒绝。Maven 验收需要本机 go；可通过 VALIDATION_GO 指定可执行文件，测试不在线下载工具链或外部依赖。

当前通道为 HTTP/HTTPS 固定地址，可使用网关域名。gRPC、Thrift 通过独立可选 [validation-transport-go-rpc](../validation-transport-go-rpc/README.md) 提供，替换传输对象即可复用采集与投递；核心模块不引入第三方依赖。Go RPC模块已支持Nacos、ZooKeeper、Consul、Eureka、etcd注册发现；RocketMQ、其余RPC协议和自动配置拉取尚未实现。平台规则、租户授权和数据归组能力继续复用现有服务端。

本次实际验收：Go 1.27.3 下 19 项测试及子用例、竞态检测和 go vet 通过；Java/Python/Go 共享契约与真实限额对账联调通过。另以独立 Go module 按上述 require/replace 配置验证源码引用。其他 Go 版本兼容矩阵、真实网关部署与生产压力测试尚未执行。

### 文件补传的批量与并发

文件模式默认每目录 2 个发送者、每批最多 64 条 / 256 KiB，不等待凑满或写满 100 MiB。同文件仅一个在途批次，部分失败只确认连续成功前缀；已封口且全部确认才删除。原生 HTTP 使用 `/evidence/batch`；其他未提供批量能力的通道保留逐条协议，按文件并行。接入旧 HTTP 服务端先关闭文件批量开关。三种语言配置与恢复边界见[文件缓冲与异步补传](../docs/文件缓冲与异步补传.md)。
