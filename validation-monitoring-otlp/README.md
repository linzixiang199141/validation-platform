# OTLP 主动推送适配

模块 `validation-monitoring-otlp`，后端类型 `OTLP`。使用官方 OpenTelemetry Micrometer 桥接和 OTLP/HTTP Protobuf Exporter，支持普通 Java、Spring MVC、Spring Boot。业务线程只更新内存；独立后台线程周期发送累计 Counter、Gauge、显式桶 Histogram。无需业务应用接入此模块。

## 启用

平台已默认打包适配模块，监控总开关仍默认关闭。现有 `PROMETHEUS` 表示拉取，`OTLP` 表示推送；可以单选或同时选，也可与 `SKYWALKING` 组合。

```yaml
validation:
  server:
    monitoring:
      enabled: true
      backends: [OTLP]
      push:
        endpoint: http://127.0.0.1:4318/v1/metrics
        instance-id: reconcile-node-01
        service-name: reconcile-platform
        interval: 15s
        timeout: 5s
        # 接收端存在认证代理时开启，凭据独立于拉取 token。
        # headers:
        #   Authorization: ${OTLP_AUTHORIZATION}
```

直连 Prometheus 时，`endpoint` 填 `http://Prometheus服务器:9090/api/v1/otlp/v1/metrics`。必须是**完整指标路径**，不会自动补齐。Prometheus 启动需 `--web.enable-otlp-receiver`。通过 Collector 时填其完整 `/v1/metrics` 地址。

`instance-id` 必填，各运行实例不得相同；`service-name` 默认值与仓库看板的 job 筛选相同。周期 1 秒至 1 小时；超时 100 毫秒至 30 秒，必须小于周期。配置只在启动时读取。纯 OTLP 不需要拉取 token，`/internal/prometheus` 返回 404；双开时拉取仍需独立令牌。

## 普通 Spring / Java

```java
Map<String, String> push = new LinkedHashMap<>();
push.put("endpoint", "http://127.0.0.1:4318/v1/metrics");
push.put("instanceId", "reconcile-node-01");
push.put("serviceName", "reconcile-platform");
push.put("interval", "PT15S");
push.put("timeout", "PT5S");
// push.put("header.Authorization", "Bearer " + deploymentSecret);
MonitoringBackend backend = MonitoringBackends.open(
    Collections.singletonList("OTLP"), Collections.singletonMap("OTLP", push));
PlatformMetrics metrics = new PlatformMetrics(backend);
// 交给 Spring Bean destroyMethod="close" 管理，然后注入现有 ValidationService。
```

类型来自 `java.util`、`io.reconcile.monitoring`、`io.reconcile.monitoring.spi`、`io.reconcile.server.monitoring`；适配模块自身不依赖 Spring 或平台服务。

## 交互流程

```mermaid
sequenceDiagram
    participant B as 对账处理线程
    participant M as 内存指标
    participant E as 后台发送器
    participant R as Prometheus 或 Collector
    B->>M: 更新次数与耗时
    Note over B,M: 不等待监控网络请求
    loop 按 interval 定时执行
        E->>M: 采集累计快照
        M-->>E: 指标与心跳
        E->>R: OTLP/HTTP 推送
        R-->>E: 成功或失败响应
    end
```

完整的拉取、推送异常处理与组合方式见 [监控平台接入](../docs/监控平台接入.md)。

## 指标与可靠性

- Counter 与 Histogram 使用累计语义，下一次成功推送可包含进程尚存的累积量；短暂故障不会主动清零。
- 单次发送使用有界超时及最多三次尝试；没有无界应用消息队列，没有数据库 Outbox。失败由官方 exporter 记录日志。
- Gauge 是当前值，丢失的中间波动无法补回；未发出前进程宕机仍可能丢失指标。推送不等于精确业务账本。
- 秒单位及平台显式桶保持与拉取一致。OTLP 使用标准原始名称，Prometheus 采用 `UnderscoreEscapingWithSuffixes` 转换后复用现有指标名。
- 固定 `monitoring_transport=PUSH`，拉取为 `PULL`。Grafana 顶部选择单一通道，防止双通道相加；不要启用两套相同业务告警造成重复通知。
- 纯推送无平台 `up` 指标，使用 `reconcile_platform_monitoring_heartbeat` 检查采集时间；新增推送告警模板覆盖心跳过期、全局缺失。逐节点长期消失还需部署预期节点清单。
- 关闭会尝试发送最后一批并在配置 timeout 内等待；强制终止不承诺刷新成功。不会注册全局 OpenTelemetry，也不影响已有 SkyWalking Agent。

部署物料、Grafana 与 Collector 持久队列说明见 [监控平台接入](../docs/监控平台接入.md)。
