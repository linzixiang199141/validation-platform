# 监控部署物料

完整步骤见 [监控平台接入](../../docs/监控平台接入.md)，网页 `/studio/docs/monitoring.html`。

| 文件 | 部署到哪里 | 作用 |
|---|---|---|
| prometheus.yml | Prometheus 配置目录 | 15 秒抓取与 Alertmanager 地址；修改目标和密钥文件挂载 |
| prometheus-otlp.yml | Prometheus 配置目录 | 主动推送接收，启动需开启 OTLP receiver |
| otel-collector.yml | Collector Contrib 配置目录 | 可选中转，有限持久发送队列 |
| platform-alerts-push.yml | Prometheus 配置目录 | 推送通道业务告警及心跳过期/缺失 |
| platform-alerts.yml | Prometheus 配置目录 | 可用性、错误、消息重试、死信、租户过载、查询延迟 |
| alertmanager.yml | Alertmanager 配置目录 | 分组、抑制、重复提醒；默认 discard，部署时接真实 webhook |
| grafana-dashboard.json | Grafana 手动导入 | 运行看板与数据源选择 |
| grafana/datasources.yml | provisioning/datasources | 固定 UID 数据源，配置 RECONCILE_PROMETHEUS_URL |
| grafana/dashboards.yml | provisioning/dashboards | 从文件加载看板 |
| grafana/dashboard-provisioned.json | /var/lib/grafana/dashboards/reconcile | 自动加载版，与手动版二选一 |
| skywalking/reconcile-platform.yaml | OAP config/meter-analyzer-config | 官方 toolkit 指标的 MAL 聚合 |
| skywalking/alarm-rules.yml | 合并进 OAP alarm-settings.yml | OAP 10.1.0 MQE 告警片段，保留原有 hooks |

监控令牌不能复用业务令牌。容器部署使用各容器可达地址；多节点逐实例抓取。双写时选择一套主告警渠道，避免两套系统重复通知。

提交前解析 YAML/JSON 并运行后端测试。部署前再执行 promtool/amtool 配置检查、OAP 配置加载和真实错误/恢复演练；当前环境没有运行完整监控集群，不宣称模板已经过生产验收。

Grafana 顶部按采集通道选择 PULL 或 PUSH；双通道同写一个 Prometheus 时不要混合求和。两套告警模板只选定一条主通道。推送配置见 [OTLP 模块](../../validation-monitoring-otlp/README.md)。
