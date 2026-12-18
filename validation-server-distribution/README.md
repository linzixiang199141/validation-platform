# 平台服务发行与协议选择

模块：`validation-server-distribution`。将已选服务端适配器打包到统一 Boot 发行包；依赖选择、运行启用和地址模式分别配置。

[返回分模块接入导航](../docs/分模块接入导航.md)

## 一、选择构建依赖

```bash
# 仅原有 HTTP 入口
mvn -s config/maven-settings.xml -pl validation-server-distribution -am package

# Thrift 与 Nacos
mvn -s config/maven-settings.xml -pl validation-server-distribution -am \
  -Pthrift,registry-nacos package

# 按需组合
mvn -s config/maven-settings.xml -pl validation-server-distribution -am \
  -Pdubbo,grpc,thrift,sofa,brpc,tars,rocketmq,registry-nacos,registry-zookeeper,registry-consul,registry-eureka,registry-etcd,registry-sofa package
```

| Profile | 引入能力 |
|---|---|
| dubbo / grpc / thrift / sofa / brpc / tars | 对应 RPC 服务端及客户端依赖 |
| rocketmq | 消息证据消费与内部消息调度 |
| registry-nacos / registry-zookeeper / registry-consul / registry-eureka / registry-etcd | 平台通用注册目录插件 |
| spring-cloud-consul | Spring Cloud 原生 HTTP 服务注册；配合 ingress.http.discovery.mode=SPRING_CLOUD |
| registry-sofa | SOFARegistry 原生客户端依赖，仅 SOFARPC 使用 |

Tars 原生 Registry 使用 Tars 协议依赖，不存在单独 registry-tars profile。OpenFeign 是业务客户端，平台 HTTP 入口无需额外 Feign profile。

## 二、运行时配置

```bash
java -jar validation-server-distribution/target/validation-server-distribution-1.0.0-SNAPSHOT-exec.jar \
  --spring.config.additional-location=file:/path/to/platform.yml
```

先按 [HTTP 平台基础配置](../validation-server/README.md) 准备数据库与管理身份，再合并选定协议的服务端配置。RPC 设置 validation.server.ingress.<协议>.enabled=true；RocketMQ 设置 scheduling-mode=ROCKETMQ。未引入相应依赖时不能靠 YAML 凭空启用实现。

HTTP 还可选择 SPRING_CLOUD，使用原生 starter 注册；[服务端完整配置](../validation-server/README.md)。发行包在其他模式默认禁用原生发现与注册，显式 spring.cloud 配置优先。

每个 RPC 再选择 DIRECT 或 REGISTRY。DIRECT 不连接注册中心；REGISTRY 使用对应插件并注册可达地址。打包所有模块不代表所有端口都启动。更改协议启停、地址或发现模式后重新部署。

## 三、发布验收

1. 验证只启用计划中的监听器与消费者。
2. 业务客户端按各模块文档完成真实上报，确认回执和最终对账结果。
3. 注册模式验证注册、发现、实例关闭注销和异常配置拦截。
4. 检查 /studio/docs/reporting-modules.html 的分模块文档与实际部署能力一致。

测试应使用隔离数据库和端口，不必停止正在运行的 IDEA 实例。框架与注册中心的真实环境测试边界见 [注册中心文档](../docs/注册中心与直连接入.md)。

## 监控平台

支持独立或同时启用 Prometheus + Grafana + Alertmanager、Apache SkyWalking。默认关闭；SkyWalking 使用 `monitoring-skywalking` Maven profile 并加载 Java Agent。配置、指标口径、普通 Spring 接入和部署物料见 [监控平台接入](../docs/监控平台接入.md)，网页 `/studio/docs/monitoring.html`。
