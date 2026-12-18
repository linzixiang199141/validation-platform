# RocketMQ 平台服务端接入

模块：`validation-transport-rocketmq-server`。提供证据消费、平台任务派发与到期消息检查，复用平台 ValidationService 与 Worker；业务应用使用 [RocketMQ 客户端](../validation-transport-rocketmq/README.md)。

[返回分模块接入导航](../docs/分模块接入导航.md)

## 一、准备 Broker 与平台

准备平台 MySQL、应用身份、已发布计划和 RocketMQ NameServer/Broker。证据与派发 Topic 为 NORMAL；deadline Topic 为 DELAY。当前使用经典 rocketmq-client，定时消息需要 Broker 5 的 timerWheelEnable=true，max-delay-ms 不超过 Broker timerMaxDelaySec。

## 二、打包与启动

```bash
mvn -s config/maven-settings.xml   -pl validation-server-distribution -am -Procketmq package
java -jar validation-server-distribution/target/validation-server-distribution-1.0.0-SNAPSHOT-exec.jar \
  --spring.config.additional-location=file:/path/to/platform.yml
```

也可使用本模块可执行入口 io.reconcile.rocketmq.RocketMqServerApplication。依赖和入口均需要配置；不能把只含 HTTP 的 validation-server 运行 classpath 当作已经带了消息消费者。

## 三、单租户配置

```yaml
# 用 RocketMqServerApplication 启动，并显式加载此文件。
validation:
  server:
    scheduling-mode: ROCKETMQ
  rocketmq:
    namesrv-addr: ${ROCKETMQ_NAMESRV_ADDR:127.0.0.1:9876}
    producer-group: reconcile-platform-producer
    schedule-group: reconcile-platform-schedule
    evidence-group: reconcile-platform-evidence
    dispatch-topic: reconcile-dispatch
    deadline-topic: reconcile-deadline
    evidence-topic: reconcile-evidence
    platform-secret: ${RECONCILE_PLATFORM_MESSAGE_SECRET}
    producer-secrets:
      trade-source: ${RECONCILE_SOURCE_MESSAGE_SECRET}
      trade-target: ${RECONCILE_TARGET_MESSAGE_SECRET}
    send-timeout-ms: 3000
    consume-thread-min: 2
    consume-thread-max: 8
    max-reconsume-times: 16
    max-delay-ms: 86400000
```

该片段合并到现有平台数据库、HTTP 管理和应用 token 配置。自动装配同时启用证据消费和消息调度；开关是 validation.server.scheduling-mode=ROCKETMQ。没有独立的 evidence.enabled 开关，不能承诺现有配置支持只开消费而保持全部 MYSQL 调度。

| 配置 | 用途 |
|---|---|
| namesrv-addr | NameServer 路由地址 |
| producer-group | 平台内部派发/定时消息生产组 |
| evidence-group / evidence-topic | 接收业务采集结果 |
| schedule-group | 消费平台调度事件 |
| dispatch-topic / deadline-topic | 普通执行 / 到期检查 |
| producer-secrets | 业务 principal 到采集签名密钥 |
| platform-secret | 平台内部调度签名，业务方不得持有 |
| consume-thread-min / max | 有界消费者线程配置 |
| max-reconsume-times | 消费失败重试上限，耗尽后需要监控死信 |
| send-timeout-ms / max-delay-ms | Broker 发送预算 / 最大定时时长 |

## 四、普通 Spring 平台

已有平台容器显式导入 RocketMqServerConfiguration，提供 RocketMqServerOptions Bean、ValidationServerProperties、ValidationService、PlatformWorker 等平台基础组件，设置 schedulingMode=ROCKETMQ。客户端普通 Spring 接入不需要这些服务端 Bean。

## 五、消费、调度与确认

```mermaid
sequenceDiagram
    participant B as 业务SDK
    participant Q as RocketMQ
    participant C as 平台证据消费者
    participant D as 平台事务存储
    participant W as 调度Worker
    B->>Q: 签名证据消息，稳定eventId
    Q-->>B: Broker确认
    Q->>C: 交付证据
    C->>D: 验签授权、事件去重、落库及调度登记
    D-->>C: 提交成功
    C-->>Q: CONSUME_SUCCESS
    D->>Q: 派发普通任务或deadline定时消息
    Q->>W: 数据齐全执行或到期检查
    W->>D: 写入比对结论、差异与统计
```

消费事务成功后 ACK，失败返回 RECONSUME_LATER；重复消息依赖事件和任务幂等。Broker 确认不代表平台落库。平台仍有 durable_work 待发项轮询，业务 SDK 没有本地消息表。

到期消息按 executeAt 检查，提前到达返回重试，不提前判定缺边。队列堆积会推迟实际检查；定时投递不是严格定点执行保证。

## 六、多租户与生命周期

单租户配置与 TenantRocketMqConfiguration 分开选择；多租户按 [租户隔离文档](../docs/多协议接入与租户隔离.md) 配置租户集群、Topic、消费组和密钥，不从消息正文选择连接资源。不同消费组会各自收到订阅消息，不应给同一处理链随意创建多个组。

启动失败关闭已创建客户端并中止容器，停止时释放消费者和生产者。切换回 MYSQL 调度前处理 Broker 在途消息和平台待发项，不能运行中仅改开关认为无损切换。

## 七、联调与监控

依次检查证据 Topic SEND_OK、消费者消费、平台实例、普通任务执行、缺边定时检查；重复消息应保持幂等。使用 [统一验收](../docs/上报事件与联调.md) 验证 MATCH、DIFF、MISSING。

监控堆积、重试/死信、验签拒绝、SDK failed/fallback、平台 WAIT 与 MISSING。Broker 权限、网络、Topic 类型和定时上限是部署验收项；具体已有测试范围见 [RocketMQ 总指南](../docs/ROCKETMQ接入.md)。
