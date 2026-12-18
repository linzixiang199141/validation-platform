# Prometheus 适配

提供 PrometheusBackendFactory，类型 PROMETHEUS。每个实例拥有私有注册表，scrape() 只读内存。HTTP 路径、独立令牌和 Spring 装配由 validation-server 负责；Prometheus 拉取，Grafana 查询，Alertmanager 分组通知。

## 接入与配置

完整配置、普通 Spring/Boot 装配、Agent 参数、部署物料和测试边界见 [监控平台接入](../docs/监控平台接入.md)。网页入口 `/studio/docs/monitoring.html`。


需要平台主动上报时使用 [OTLP 适配](../validation-monitoring-otlp/README.md)，配置 backends=[OTLP]；与本模块同时启用时，Grafana 按采集通道单选防止重复统计。
