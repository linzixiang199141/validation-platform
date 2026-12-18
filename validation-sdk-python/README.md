# Python 采集与 HTTP / RPC 上报 SDK

可选开启 [文件缓冲与异步补传](../docs/文件缓冲与异步补传.md)：断网保留冻结事件，重启恢复，不建业务消息表。

公共组件包装、HTTP/gRPC 自动采集适配和源消息接入见 [低侵入数据采集](../docs/低侵入数据采集.md)。

新增统一客户端入口，复用原有协议和采集配置；最小代码、资源所有权与四步向导见 [简化接入](../docs/简化接入与平台演进.md)。

独立 Python 包 `reconcile-evidence-sdk`，默认 HTTP 运行时仅使用标准库；gRPC、Thrift 通过可选依赖启用。支持 Python 3.10+ 语法；本次实际验收解释器为 Python 3.14.6，其他 Python 版本尚未运行兼容矩阵。业务侧不建本地消息表，不执行规则，不依赖 Java 或 Spring。

## 一、安装与前置配置

在代码库根目录执行，安装到业务自己的虚拟环境：

```bash
python -m pip install ./validation-sdk-python
```

平台先发布限额限次计划、配置双方来源身份。已有 [限额计划](../docs/examples/limit-onboarding/plan.json) 对比 BASELINE 的 `allowed` 与 CANDIDATE 的 `pass`。本模块 [采集配置](docs/examples/reconcile.json) 对应这份计划，只有 bindings，不包含 Java methods/scopes。

采集配置可从平台复制/下载后按绑定使用。Python 只读取 bindings；根级 Java delivery、切面、传播或定时拉取配置不会自动生效。线程池与 HTTP 参数在 Python 装配时明确配置。携带非空 methods/scopes 会直接拒绝，避免误以为已经自动采集。

## 二、最小接入代码

```python
import os
from reconcile_sdk import (
    Collector, DeliveryOptions, DeliveryMode, EvidencePublisher,
    HttpEvidenceTransport, OverflowPolicy,
)

transport = HttpEvidenceTransport(
    os.environ["RECONCILE_URL"],
    os.environ["RECONCILE_TOKEN"],
    timeout_seconds=3,
)
publisher = EvidencePublisher(transport, DeliveryOptions(
    mode=DeliveryMode.ASYNC,
    overflow=OverflowPolicy.DROP_AND_COUNT,
    capacity=1024, workers=2, attempts=3,
))
collector = Collector.from_config("reconcile.json", publisher)

# 实际业务结果计算完成后，采集真实值，不在 SDK 再算一遍业务规则。
accepted = collector.capture(
    "limit-candidate",
    args=[{"bizRequestNo": "request-1001", "ruleCode": "daily"}],
    result={"pass": True},
    context={"usedCount": 2, "limitCount": 3},
)
# 应用关闭钩子调用，而不是每个请求都创建/关闭线程池。
publisher.close(timeout=5)
print(publisher.metrics.snapshot())
```

完整可运行样例：[limit_capture.py](docs/examples/limit_capture.py)。通过环境注入地址和 CANDIDATE 来源令牌，不将令牌写进配置文件。

```bash
python validation-sdk-python/docs/examples/limit_capture.py --request-id request-1001 --rule-code daily
```

## 三、两侧怎样关联

Java 将 `requestId` 映射到 `operation`、`limitRuleId` 映射到 `item`；Python 将 `bizRequestNo`、`ruleCode` 映射到同名别名。双方值相同，摘要键相同。双方 appId、sceneId、planId、runId、stage 也必须一致。随包示例已对齐 [Java BASELINE 采集配置](../docs/examples/limit-onboarding/reconcile-baseline.json)，runId 为 onboarding-001；不要混用 runId 为 http-demo-001 的原始 HTTP 事件样例。

| 模式 | 使用方式 |
|---|---|
| RULE | bindings 定义 keyPaths、keyTransforms，支持嵌套对象和数组下标；空值/缺字段拒绝采集 |
| CONTEXT | 入口建立 `correlation_scope(scene_id, match_key)`，后续同场景采集读取它 |

```python
from reconcile_sdk import correlation_scope
with correlation_scope("LIMIT_CHECK", "共享的业务操作键"):
    # binding 的 correlationMode 必须是 CONTEXT。
    collector.capture("context-binding", args=[], result={"pass": True})
```

CONTEXT 使用 ContextVar；此示例不意味着自动跨 RPC 传递。跨系统必须由业务/中间件显式传递并恢复同一键；新线程需显式复制上下文。使用线程池时不可假设上下文天然继承。多进程服务在 fork 后创建 Publisher，不能把父进程已运行的线程池带给子进程。

## 四、采集与投递的影响

| 配置 | 行为 |
|---|---|
| ASYNC + DROP_AND_COUNT（默认） | 冻结事件后入有界内存队列，满时丢弃并计数；业务线程不等待网络 |
| ASYNC + CALLER_RUNS | 队列满时调用线程同步发送，可能增加业务延迟 |
| SYNC | 调用线程发送并等待回执，适合联调或明确接受同步延迟的场景 |

快照序列化、取键、采样仍发生在采集调用线程；限制 1 MiB、10000 节点、64 层，接入方只传必要字段，不传 ORM 实体/任意对象。ASYNC 不意味着零耗时。普通采集/发送异常被 capture 隔离为 false 和计数；显式 prepare/send 则向调用方暴露异常供联调。

重试固定 eventId、observedAt 与原始请求字节。网络、429、5xx 有界退避重试，其他错误不盲目重试。HTTP timeout 是 socket 超时，不是可强杀线程的端到端总时限。

默认内存模式无持久化补偿；进程崩溃、队列溢出或关闭超时可能丢数据。开启文件缓冲后未确认数据保留供重启补传，具体关闭语义见文件缓冲文档。内存模式 close 有界等待，超时丢弃未开始的数据并统计；文件模式 close 停止补传并保留文件。正在执行的网络调用不能强制中断。flush/close 返回 true 的内存模式仅表示处理完；文件模式还要求所有保留文件已回收，最终质量仍看平台结果。

## 五、关键语义与监控

| 返回值 / 指标 | 含义 |
|---|---|
| capture=true（未采样） | 采样策略决定跳过，sampledOut 增加 |
| publish=true（ASYNC） | 入队成功，还没有平台确认 |
| publish=true（SYNC/CALLER_RUNS） | 平台回执 ACCEPTED/DUPLICATE，还没有最终对账结果 |
| queued / delivered | 入队数 / 获得平台确认的事件数 |
| failed / captureFailed | 总失败数 / 构造采集事件失败数 |
| dropped / shutdownDropped | 队列满丢弃 / 关闭超时丢弃 |
| retried / callerRuns / closedRejected | 重试次数 / 满队列主线程发送次数 / 关闭后提交次数 |

计数通过 metrics.snapshot() 接入宿主监控，不在 SDK 绑定某个监控服务。failed 包含丢弃和采集失败，统计时不要将这些子指标再相加作为总失败数。

数据阶段为 COMMITTED 时，业务必须在成功提交之后采集；本模块不会拦截 Python 数据库事务。缺边截止时间由平台首次接收事件后计算，不由客户端时间触发。

## 六、扩展与本次范围

EvidenceTransport 是通道接口，send 接收冻结事件，返回真实 Receipt，失败抛出包含可重试标记的 TransportError。现有实现为 HTTP/HTTPS、gRPC、Thrift。RPC 支持 DIRECT/REGISTRY，独立身份签名；注册发现支持Nacos、ZooKeeper、Consul、Eureka、etcd。RocketMQ及自动通道降级尚未实现。详细安装、服务端配置、TLS 与调用示例见 [跨语言 RPC 接入](../docs/跨语言RPC接入.md)。

规则全部保存在平台，字段比较、单边校验、复杂规则沿用平台实现。Python 只提供真实结果与必要依据。不需要业务方实现 RuleValidator。

## 七、运行测试

```bash
python -m pip install './validation-sdk-python[test]'
PYTHONPATH=validation-sdk-python/src python -m unittest discover -s validation-sdk-python/tests -v
```

Java/Python真实联调位于 validation-examples 的 CrossLanguageContractTest；启动独立 H2 和随机端口。设置 VALIDATION_PYTHON 可指定解释器。共享键规则与错误语义见 [协议模块](../validation-contract/README.md)。

## 八、RPC 可选安装与入口

```bash
python -m pip install './validation-sdk-python[rpc]'
```

从 reconcile_sdk.rpc 导入 GrpcEvidenceTransport、ThriftEvidenceTransport 或 create_rpc_transport；将创建的通道传给现有 EvidencePublisher，Collector 无需改动。HTTP用户无需安装这些 extras。单独使用一种协议时选择 [grpc] 或 [thrift]。

[完整RPC采集脚本](docs/examples/limit_rpc.py) 复用同目录reconcile.json：

```bash
python validation-sdk-python/docs/examples/limit_rpc.py --protocol GRPC --port 9091 --plaintext --request-id request-1001
```

先从环境安全注入RECONCILE_RPC_SECRET。当前本地Java监听为明文，所以示例显式plaintext；gRPC不设置时默认TLS。修改THRIFT和9092可运行Thrift样例。先关闭Publisher，再关闭RPC通道。

源码 rpc/common.py 负责签名和回执，rpc/grpc_transport.py、rpc/thrift_transport.py 负责实际调用，rpc/__init__.py 提供协议工厂。RPC单测单独放在tests_rpc，不影响仅标准库的HTTP测试。

## 九、注册发现

通过create_rpc_transport的mode="REGISTRY"和DiscoveryOptions接入Nacos、ZooKeeper、Consul、Eureka、etcd。后台刷新、本地轮询、健康过滤、故障缓存期限和连接摘除共用一套逻辑，采集方法不变。ZooKeeper另安装zookeeper extra。详细字段、服务端配置和真实测试范围见 [Python/Go注册发现](../docs/Python-Go注册发现.md)。

### 文件补传的批量与并发

文件模式默认每目录 2 个发送者、每批最多 64 条 / 256 KiB，不等待凑满或写满 100 MiB。同文件仅一个在途批次，部分失败只确认连续成功前缀；已封口且全部确认才删除。原生 HTTP 使用 `/evidence/batch`；其他未提供批量能力的通道保留逐条协议，按文件并行。接入旧 HTTP 服务端先关闭文件批量开关。三种语言配置与恢复边界见[文件缓冲与异步补传](../docs/文件缓冲与异步补传.md)。
