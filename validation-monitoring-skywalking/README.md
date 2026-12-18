# SkyWalking 适配

提供 SkyWalkingBackendFactory，类型 SKYWALKING。通过官方 Micrometer toolkit 与 Java Agent 向 OAP 异步报送。启动探针拒绝未增强 toolkit；缺 OAP 网络不能由探针检测。Timer 单位毫秒。Agent 9.3 指标为进程级，适配器禁止成功创建后在同一类加载器热重建；配置变更重启 JVM。

## 接入与配置

完整配置、普通 Spring/Boot 装配、Agent 参数、部署物料和测试边界见 [监控平台接入](../docs/监控平台接入.md)。网页入口 `/studio/docs/monitoring.html`。

## 独立 Agent 验收

编译后在包含本模块 target/test-classes、target/classes、monitoring-api 与 Micrometer/toolkit 依赖的测试类路径中运行：

```bash
java -javaagent:/opt/skywalking-agent/skywalking-agent.jar \
  -Dskywalking.agent.service_name=validation-monitoring-probe \
  -cp "${PROBE_CLASSPATH}" io.reconcile.monitoring.skywalking.SkyWalkingAgentProbe
```

看到 `SKYWALKING_AGENT_PROBE_OK` 表示本地 Agent 增强及计数验证通过，不代表 OAP 已接收。使用独立 JVM，勿对生产应用执行测试探针。
