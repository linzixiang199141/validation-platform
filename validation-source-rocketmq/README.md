# 业务消息与 CDC 数据源采集

## 一、模块职责

`validation-source-rocketmq` 是独立的普通 Spring 采集应用。通过专用消费组读取已有业务 JSON 消息或 Debezium MySQL 格式事件，映射为标准 EvidenceEvent，同步提交平台，收到 ACCEPTED/DUPLICATE 后才 ACK。不是平台原有的标准证据 Topic 消费器，也不参与业务本身的消息消费。

业务接入位置的整体选择见 [低侵入数据采集](../docs/低侵入数据采集.md)。客户端不建数据库或 Outbox；重试和进度由 Broker 管理。采集器只读 Topic，不扫描业务数据库，不执行比对规则。

## 二、数据流与确认

```mermaid
sequenceDiagram
    participant MQ as 业务消息或CDC Topic
    participant C as 独立源采集器
    participant P as 平台接收入口
    participant D as 平台存储
    MQ->>C: 原始事件、稳定事件标识和时间
    C->>C: 源过滤、字段映射、关联键和确定性采样
    C->>P: 固定eventId及observedAt的EvidenceEvent
    P->>D: 认证授权、幂等、证据和任务事务落库
    D-->>P: 提交成功
    P-->>C: ACCEPTED或DUPLICATE
    C-->>MQ: 消费成功，提交进度
    Note over C,P: 超时/格式错误/冲突/授权失败均重投，不伪造成功
```

单次失败不在进程内无限重试，由 RocketMQ 按 maxReconsumeTimes 重投并最终进入死信。已接收但回执丢失时重投相同事件，平台返回 DUPLICATE。同一批部分成功后失败，整批重投仍由平台去重。默认批次大小 1。

## 三、配置与启动

复制模块目录下 `examples/message-source.json` 或 `examples/cdc-source.json`，修改源 Topic、独立组、身份对应的已发布计划和字段路径。配置冻结在启动时，修改后重启该采集器。重投期间不能悄悄改变同计划的字段映射；迁移或重验使用新的计划/批次并明确回放范围。

```bash
mvn -B -s config/maven-settings.xml -pl validation-source-rocketmq -am package

# 凭据通过部署环境注入，不放入消息正文、采集规则或源码。
export RECONCILE_SOURCE_CONFIG=/path/to/message-source.json
export ROCKETMQ_NAMESRV_ADDR=127.0.0.1:9876
export RECONCILE_URL=http://127.0.0.1:9080
export RECONCILE_TOKEN='<该数据侧生产者令牌>'
export RECONCILE_TIMEOUT_MS=3000

java -cp 'validation-source-rocketmq/target/*:validation-source-rocketmq/target/dependency/*' \
  io.reconcile.source.SourceApplication
```

普通 Spring 宿主可 `@Import(SourceConfiguration.class)`，但必须单独运行采集应用，不能占用业务原消费组。部署默认 HTTP 向平台提交；程序装配 SourceProcessor 可注入其他 EvidenceTransport，必须返回持久确认。BROKER_ACCEPTED 不被认作平台持久确认。

当前默认装配不包含 RocketMQ ACL/TLS 参数；有认证环境由宿主按其 RocketMQ 客户端配置构造 consumer 并注册 SourceListener，不能将业务身份认证混同于平台生产者令牌。

## 四、源配置字段

| 字段 | 含义 |
|---|---|
| format | MESSAGE 或 DEBEZIUM_MYSQL |
| sourceNamespace | 稳定源命名空间；源集群更换导致位点复用时必须制定迁移策略 |
| topic / consumerGroup | 单个源 Topic 和对账专用组，不能共用业务原组 |
| eventIdPath | MESSAGE 必填，指向原文稳定事件 ID；CDC 可选自定义稳定 ID |
| timestampPath | MESSAGE 必填，原文 Unix 毫秒；CDC 固定读取 source.ts_ms |
| database / table | CDC 精确库表白名单 |
| operations | CDC 操作白名单，默认 c/u；d/r 必须显式开启 |
| maxMessageBytes | 原文最大字节数，默认 1MiB；超限整条重试，SDK 标准化快照也受 1MiB 上限限制 |
| consumerThreads | 当前源固定并发数，默认 2 |
| maxReconsumeTimes | 默认 16，之后由 Broker 死信机制处理 |
| binding | 平台标准采集绑定；必须 RULE，CDC stage 必须 COMMITTED |

标准化取值根：

```json
{
  "args": [{
    "body": {"原始消息": "保留字段供JSON Pointer选择"},
    "record": {"本次业务事实": "MESSAGE原文；CDC after或before"},
    "before": null,
    "after": null,
    "source": {},
    "operation": "message或c/u/d/r"
  }],
  "result": {"本次业务事实": "与record相同"},
  "context": {"sourceNamespace": "limit-source", "operation": "u", "observedAt": 123}
}
```

keyPaths/resultPath/contextPath 都从该根提取。例如只上报消息 result 字段可用 `resultPath=/result/result`；业务规则需要当时配置时将 contextPath 指向 `/args/0/record/calculationContext`。框架仍从独立的 `/context/observedAt` 固定原始时间。原文不直接作为平台身份配置。

## 五、限额限次消息示例

MESSAGE 原文，对应 `examples/message-source.json`：

```json
{
  "eventId": "limit-request-1001-daily",
  "eventTime": 1795073348000,
  "requestId": "request-1001",
  "limitRuleId": "daily",
  "allowed": true
}
```

DEBEZIUM_MYSQL 原文，对应 `examples/cdc-source.json`：

```json
{
  "op": "c",
  "before": null,
  "after": {"bizRequestNo": "request-1001", "ruleCode": "daily", "pass": false},
  "source": {
    "db": "trade", "table": "limit_decision",
    "file": "mysql-bin.000001", "pos": 12345, "row": 0,
    "ts_ms": 1795073348000
  }
}
```

例子只适用于系统确实存在的限次结果落库事实，不要求业务新建影子业务表。两侧业务键都提取为 operation=request-1001、item=daily；平台比较 allowed 和 pass，结果为 DIFF。消息側也必须表示已提交事实，不能把计算结果标成 COMMITTED 与 CDC 混比。

## 六、CDC 语义与边界

- 接受无 schema 的 JSON，以及带 schema/payload 包装的 JSON。
- c/u 读取 after，d 读取 before；默认只开 c/u。不上传不存在的行镜像。
- 删除墓碑 null 只跳过；不属于库表白名单或明确未启用操作也跳过；其他结构损坏、缺位点、缺时间要求重试。
- 默认 eventId 摘要包含源命名空间、计划/批次/数据侧/阶段和 db/table/file/pos/row/op。重投不使用当前消费时间，也不使用变化的 Broker 重试消息 ID。
- 初始快照 r 默认关闭。开启时必须显式配置 eventIdPath，来源须包含稳定快照批次+主键，且源时间有效；不以不完整 binlog 位点生成碰撞 ID。
- source.ts_ms 缺失或为零会拒绝。精确规则参数来自当时快照，不在比对时查询当前库。
- 平台现有事实不可覆盖：同一行多次更新需要共同的业务修订/操作键，否则应限定到一次最终事实；持续窗口对账不在本模块范围。

本模块不部署 Debezium，不管理 binlog 权限、外部快照/位点，也不提供 Kafka 到 RocketMQ 桥接。外部采集链路必须将受支持格式可靠投递到当前 Topic，并纳入监控。

## 七、隔离、监控与排障

每源固定 Topic/Group、并发线程、平台凭据，可用不同进程隔离租户。Broker 共享资源仍需独立容量预算。首次新消费组从保留期内最早位点开始，已有组按原提交进度继续；上线需先确认回放范围。

SourceProcessor 暴露 acknowledged/skipped/retries 原子计数与 failureCounts() 固定原因分类，供宿主监控读取，不包含原始正文。当前没有独立 Prometheus 端点、死信管理页面或连接器管理页面；Broker 积压、重试、死信要接入现有运维监控。

401/403 排查平台生产者身份和 side 授权；409 排查同事件内容变化或同实例同侧重复事实；超限/缺字段修正源映射后按原始事件补投。永久失败不能直接 ACK 丢弃，需处理死信及回放范围。
