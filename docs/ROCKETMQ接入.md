# RocketMQ 消息与 HTTP 降级接入

## 模块与基础设施

所有模块使用 `io.reconcile` 包名和 Maven groupId，公共依赖从 Maven Central 镜像获取。运行依赖为 MySQL、Apache RocketMQ 和 HTTP，不依赖任何专有注册中心、消息队列、账号体系或内部 Maven 仓库。

| 模块 | 用途 |
| --- | --- |
| validation-transport-rocketmq | 采集消息发送、Broker 确认、消息属性上下文传递 |
| validation-transport-rocketmq-server | 证据/报告消费、平台任务及定时消息、普通 Spring 配置、可运行 Boot 入口 |

使用 Apache `rocketmq-client` 5.3.2（经典 Java 客户端）。定时发送调用真实 `Message.setDeliverTimeMs`，消费使用 `MessageListenerConcurrently`。没有使用其他消息系统客户端或仅改类名的桥接。

## 数据流

```mermaid
flowchart LR
  B[业务采集 SDK] --> P[RocketMqEvidenceTransport]
  P --> E[RocketMQ evidence Topic]
  P -->|有限失败后降级| H[HTTP /evidence]
  E --> C[RocketMqPlatformListener]
  C --> S[平台事务落库及事件去重]
  H --> S
  S --> D[平台 durable_work 待发调度项]
  D --> T[RocketMqScheduleTransport]
  T --> X[普通 dispatch Topic]
  T --> Y[定时 deadline Topic]
  X --> L[RocketMqScheduleListener]
  Y --> L
  L --> R[平台规则计算或超时检查]
  R --> V[结果、差异及可观测页面]
```

业务 SDK 不建立本地消息表。平台内部调度沿用已有事务队列，保证业务证据提交与调度登记一致；平台转发器仍会轮询待发项，不代表已经消除了数据库轮询。

## 业务 SDK 发送

完整的使用方 Spring Bean 示例、环境参数及联调步骤见 [业务系统接入指南](业务系统接入指南.md)。

```java
DefaultMQProducer producer = new DefaultMQProducer("trade-source-evidence");
producer.setNamesrvAddr(nameserverAddress);
producer.setSendMsgTimeout(3000);
producer.start();

RocketMqSender sender = new RocketMqSender(producer, "trade-source", signingSecret, 3000);
EvidenceTransport primary = new RocketMqEvidenceTransport(sender, "reconcile-evidence");
EvidenceTransport fallback = new HttpEvidenceTransport(
    new HttpJsonClient(platformUrl, applicationToken, 3000), "/evidence");
EvidenceTransport transport = new FallbackEvidenceTransport(primary, fallback, 10000, metrics);
// 将 transport 注入普通 Spring 或 Boot 的采集配置；应用停止时 producer.shutdown()。
```

`SEND_OK` 才返回 `BROKER_ACCEPTED`；刷盘超时、副本不可用等状态作为失败传播，可能已经入 Broker，重试和 HTTP 降级必须复用事件 ID。HTTP 的应用身份与消息签名主体保持一致。`BROKER_ACCEPTED` 不等于平台已持久化，更不等于比对已完成。

## 平台部署与配置

默认 `ServerApplication` 使用 MySQL 调度和 HTTP 接收。消息部署使用 `io.reconcile.rocketmq.RocketMqServerApplication`，其配置模板为 `config/rocketmq-example.yml`。

```bash
./scripts/build.sh
java -jar validation-transport-rocketmq-server/target/validation-transport-rocketmq-server-1.0.0-SNAPSHOT-exec.jar \
  --spring.config.additional-location=file:./config/rocketmq-example.yml
```

通过环境注入 `ROCKETMQ_NAMESRV_ADDR`、`RECONCILE_PLATFORM_MESSAGE_SECRET`、`RECONCILE_SOURCE_MESSAGE_SECRET`、`RECONCILE_TARGET_MESSAGE_SECRET`，同时配置平台数据库和 HTTP 应用令牌。模板不包含真实密钥。

普通 Spring 在已有平台装配上导入 `RocketMqServerConfiguration`，提供 `RocketMqServerOptions` Bean，并将 `ValidationServerProperties.schedulingMode` 设置为 `ROCKETMQ`。两种装配共用同一实现。消费者启动失败会使容器启动失败并关闭已创建的客户端。

配置分别提供 NameServer、生产组、证据消费组、调度消费组、三类 Topic、消费线程范围、重试次数、发送预算及最大延迟。按接入方隔离时创建独立组和通道实例，不从消息中的业务字段动态选择集群或凭据。

## 延迟与重试

Broker 使用 RocketMQ 5 并启用定时消息（`timerWheelEnable=true`）；`reconcile-deadline` 按 DELAY 类型创建，其他两类按 NORMAL 类型创建。`max-delay-ms` 必须不大于 Broker 的 `timerMaxDelaySec`，默认一天。业务规则如果设置更长超时，必须同步调整 Broker 和发送端上限；超限发送明确失败，不会悄悄立即判定超时。

发送器用绝对毫秒时间戳，已过期的定时事件保留过去时间戳，由 Broker 尽快投递。监听器仍检查 `executeAt`，提前到达不判缺边，而是返回重试。

监听器全部业务处理成功才返回 `CONSUME_SUCCESS`，失败返回 `RECONSUME_LATER`。批次固定一条，重复消费由平台事件/状态幂等处理。超过 `max-reconsume-times` 后监控死信队列；验签失败同样不得确认成业务成功。

切回 MySQL 调度前必须排空平台待发项及 Broker 普通/延迟在途消息，或安排接管。此开关不是运行期无损热切换。

## 可配置上下文

注册 `RocketMqContextAdapter` Bean，通道的 `mode=MIDDLEWARE`、`adapterId=rocketmq-context`。发送业务消息前调用 `ContextPropagation.inject(channel, message)`，消费业务前调用 `restore`，finally 关闭作用域。

专用关联字段保存到 RocketMQ 自定义属性，保留其他属性；消息重投不会重新生成键。适配器检查客户端属性 API，真实消费链路仍需验收。HTTP 可使用显式头部 Map，不需要注册中心或专有 RPC 插件。

## 验证范围

自动化覆盖真实 Apache 消息类型、签名、Broker 返回状态、绝对定时属性、超限拒绝、消费成功与重试、重复执行幂等、事务失败回滚、缺边与任务超时、消息上下文恢复。捕获生产者测试不会连接 Broker；实际 Broker 联调结果以验证记录为准。

真实 Broker 联调已完成：采集和派发消息最终产生 PASS；重复事件不改变结果流水；15 秒缺失检查在约 15.8 秒产生 MISSING。测试使用隔离 H2 和临时 Broker，不修改已有数据库。详见 [验证记录](验证结果.md)。

OpenFeign、六种 RPC 的独立客户端/服务端模块与租户隔离部署见 [多协议接入与租户隔离](多协议接入与租户隔离.md)。
