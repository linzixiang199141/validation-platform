# Spring Boot 采集接入

可选开启 [文件缓冲与异步补传](../docs/文件缓冲与异步补传.md)：断网保留冻结事件，重启恢复，不建业务消息表。

新增统一客户端入口，复用原有协议和采集配置；最小代码、资源所有权与四步向导见 [简化接入](../docs/简化接入与平台演进.md)。

模块：`validation-spring-boot-starter`。自动装配 Collector、Publisher、关联解析器和 Advisor；传输通道由用户选择。

[返回分模块接入导航](../docs/分模块接入导航.md) · [完整业务接入流程](../docs/业务系统接入指南.md)

## 一、接入前准备

在平台发布限额限次等实际场景，确认 `appId / sceneId / planId / runId / stage`、两侧关联字段和 `sources` 身份授权，下载本应用的 `reconcile.json`。比对规则由平台保存和执行，客户端不实现校验器、不访问平台数据库、不建立本地消息表。

本仓库的 Maven 构件需先发布到团队制品库；本机联调用根目录的 `mvn -s config/maven-settings.xml -DskipTests install`。下文凭据均由部署环境注入。

## 二、Maven 依赖

```xml
<dependency>
  <groupId>io.reconcile</groupId>
  <artifactId>validation-spring-boot-starter</artifactId>
  <version>1.0.0-SNAPSHOT</version>
</dependency>
```

当前验证 Boot 2.7 / JDK 8，不宣称兼容 Boot 3/4。该依赖已带 validation-spring 和 validation-sdk。

## 三、开启并加载平台配置

```yaml
reconcile:
  enabled: true
  config: classpath:reconcile.json
```

平台下载配置放入业务 src/main/resources。enabled 默认不开启；开启却缺少 EvidenceTransport 会启动失败。可提供自定义 CollectionOptions、ReconcileKeyResolver Bean，传输类型不改变场景定义。

## 四、选择通道

| 通道 | 需要的操作 |
|---|---|
| [原生 HTTP](../validation-sdk/README.md) | 导入 HttpCollectionConfiguration 提供 Bean |
| [OpenFeign](../validation-transport-openfeign/README.md) | 加模块、选择 OPENFEIGN，由专属自动配置创建 Bean |
| [RocketMQ](../validation-transport-rocketmq/README.md) | 导入生产者和 EvidenceTransport 配置，生命周期由容器管理 |
| [RPC](../validation-transport-rpc/README.md) | 增加选定协议模块，导入该模块的 ReportingConfiguration |

只装配所选通道；不要重复导入普通 Spring 的 CollectionConfiguration 或 collection.xml。所有模块都在 classpath 不代表每个协议都会启用；RPC 需要显式导入客户端 Bean 配置。

## 五、业务方法与配置覆盖

与 [普通 Spring](../validation-spring/README.md) 使用相同 @ReconcileCapture、@ReconcileScope 和 methods 配置；必须经 Spring 代理调用。发送线程池配置写在 reconcile.json 中，不是任意自造 YAML 字段。

```json
{
  "deliveryMode": "ASYNC",
  "overflowPolicy": "DROP_AND_COUNT",
  "workerThreads": 2,
  "queueCapacity": 1024,
  "sendAttempts": 3,
  "sendTimeoutMs": 3000
}
```

这是投递字段片段，合并到完整配置并保留 bindings/methods/scopes。CALLER_RUNS 或 SYNC 会等待上报，可能增加业务耗时；进程内队列不承诺崩溃恢复。

## 六、启动检查与验收

检查配置资源可读、binding 正确、一个主通道 Bean、身份与计划授权一致。触发代理方法后按 [采集事件与验收](../docs/上报事件与联调.md) 检查回执、实例和差异。NoUniqueBeanDefinitionException 通常意味着重复注册了多个通道；启动无 Collector 首先检查 reconcile.enabled。
