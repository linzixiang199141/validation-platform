# 监控公共接口

提供 MonitoringBackend、MonitoringBackendFactory 与 MonitoringBackends。支持 ServiceLoader 或显式工厂集合装配、单后端/复合后端、失败回收和幂等关闭；只依赖 Micrometer 核心，不依赖 Spring 或 Boot。新增监控平台实现工厂与后端接口，并登记 META-INF/services 即可。

## 接入与配置

完整配置、普通 Spring/Boot 装配、Agent 参数、部署物料和测试边界见 [监控平台接入](../docs/监控平台接入.md)。网页入口 `/studio/docs/monitoring.html`。

