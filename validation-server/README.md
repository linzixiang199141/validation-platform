# HTTP 平台服务端接入

模块：`validation-server`。提供原生 HTTP / OpenFeign 共用的上报入口，以及场景管理、规则执行、结果查询和工作台。业务应用不依赖此模块。

[返回分模块接入导航](../docs/分模块接入导航.md) · [原生 HTTP 客户端](../validation-sdk/README.md) · [OpenFeign 客户端](../validation-transport-openfeign/README.md)

## 一、准备平台基础配置

准备 MySQL 数据库并执行项目 schema-mysql.sql；已有数据库按项目迁移说明处理，不在业务应用建平台表。运行时 initialize-schema 默认关闭。应用令牌、管理员令牌与数据库凭据通过部署配置注入。

```yaml
server:
  address: 127.0.0.1
  port: 9080
validation:
  server:
    jdbc-url: ${VALIDATION_JDBC_URL}
    db-user: ${VALIDATION_DB_USER}
    db-password: ${VALIDATION_DB_PASSWORD}
    initialize-schema: false
    scheduling-mode: MYSQL
    tokens:
      admin: ${RECONCILE_ADMIN_TOKEN}
      trade-source: ${RECONCILE_SOURCE_TOKEN}
      trade-target: ${RECONCILE_TARGET_TOKEN}
    ingress:
      http:
        discovery:
          mode: DIRECT
```

这是单租户示例，计划 sources 还要授权身份上报 BASELINE / CANDIDATE。多租户按 [租户隔离配置](../docs/多协议接入与租户隔离.md) 进行可信 principal 映射，不能信任正文中的 tenantId 自行越权。

## 二、启动方式

IDEA 启动 io.reconcile.server.ServerApplication；或者使用仅含 HTTP 的发行包：

```bash
mvn -s config/maven-settings.xml -pl validation-server-distribution -am package
java -jar validation-server-distribution/target/validation-server-distribution-1.0.0-SNAPSHOT-exec.jar \
  --spring.config.additional-location=file:/path/to/platform.yml
```

127.0.0.1 只允许本机访问；外部接入需按部署设置可访问的监听与路由。DIRECT 模式不注册服务；HTTP 接口随 Web 应用启动，未提供独立 ingress.http.enabled 开关。HTTP 管理入口和新增 RPC 入口的启停配置不同。

## 三、接收契约

客户端 POST /evidence，Content-Type 为 application/json，Authorization 为 Bearer 应用令牌。正文是 EvidenceEvent。平台鉴权、检查计划/side、事件幂等、事务落库并登记工作后返回 Receipt。

ACCEPTED 表示新事件已接收，DUPLICATE 表示原事件重投，二者 id 为 caseId。两侧齐全后异步执行比对，最终 MATCH/PASS/DIFF/MISSING 等在工作台或 /cases 查询。完整 [字段与验收](../docs/上报事件与联调.md) 适用于所有通道。

## 四、发布到注册中心

### Spring Cloud 原生注册（SPRING_CLOUD）

发行包构建时选择原生 starter；与 `registry-consul` 平台目录插件不同：

```bash
mvn -s config/maven-settings.xml -pl validation-server-distribution -am -Pspring-cloud-consul package
```

合并第一节数据库及身份配置，并设置：

```yaml
spring:
  application:
    name: reconcile-evidence
  cloud:
    consul:
      host: ${CONSUL_HOST:127.0.0.1}
      port: ${CONSUL_PORT:8500}
      discovery:
        prefer-ip-address: true
        ip-address: ${PLATFORM_REACHABLE_HOST}
        instance-id: ${spring.application.name}:${PLATFORM_INSTANCE_ID}
        query-passing: true
        heartbeat:
          enabled: true
          use-actuator-health: false
validation:
  server:
    ingress:
      http:
        discovery:
          mode: SPRING_CLOUD
```

`PLATFORM_INSTANCE_ID` 必须为部署实例的唯一标识。`PLATFORM_REACHABLE_HOST` 是客户端可达的实际 IP；第一节 `server.address` 也须按部署改为相应监听地址（如 `0.0.0.0`）。不要把 `0.0.0.0` 公布为实例地址。不要混用 `discovery.type/server-address` 等平台目录字段。

注册、健康心跳、摘除由官方 Consul starter 完成；平台检查原生 AutoServiceRegistration 装配存在。这里使用 TTL 心跳，不依赖不存在的 `/actuator/health` 接口；`use-actuator-health: false` 只反映进程心跳，不代表数据库和比对业务健康。部署健康检查需独立覆盖依赖可用性。

客户端配置 `SPRING_CLOUD + service-id: reconcile-evidence`。没有单独的 OpenFeign 服务端协议，仍是 HTTP `/evidence`。缺失原生 starter、关闭全局注册或混入平台目录参数会启动失败；只有注册 Bean 存在不代表真实注册中心已经可达，应以注册记录和实际调用验收。

平台发行包在 DIRECT/REGISTRY 下默认禁用原生 Spring Cloud 发现与注册，避免仅加原生 starter 就连接注册中心。显式 Spring Cloud 配置可以覆盖此默认值。直接运行 validation-server 或嵌入其他宿主时，应由宿主控制其原生 starter 开关，发行包默认隔离不随 SDK 注入业务应用。

### 平台目录注册（REGISTRY）

发行包加 registry-consul profile，或已有平台增加 validation-discovery-consul 依赖；在上面的配置中替换 http.discovery：

```yaml
validation:
  server:
    ingress:
      http:
        discovery:
          mode: REGISTRY
          type: CONSUL
          server-address: http://127.0.0.1:8500
          service-name: reconcile-evidence
          namespace: default
          group: DEFAULT_GROUP
          advertise-host: ${PLATFORM_REACHABLE_HOST}
          refresh-ms: 5000
          lease-seconds: 30
```

WebServerInitializedEvent 到达后注册实际 HTTP 端口，关闭容器时注销；管理端口不重复登记。HTTP 与 Feign 均查询 HTTP 协议目录。HTTPS 时真实 server.ssl.enabled 与 discovery.secure 必须一致，并配置证书；仅变更注册标记不产生 TLS。

五种通用目录及认证参数见 [注册中心接入](../docs/注册中心与直连接入.md)。SOFARegistry/Tars Registry 不支持 HTTP。若嵌入外部普通 Servlet 容器，不会自动产生 Boot WebServerInitializedEvent，需由部署生命周期显式启动/关闭 IngressRegistration；不能直接照搬 Boot 事件自动注册的假设。

## 五、联调与排障

打开 /studio-vue/ 创建计划，按 [业务接入指南](../docs/业务系统接入指南.md) 提交两侧样例并查询 caseId。检查令牌、sources、关联字段和计划标识；注册发现额外检查目录维度与公布地址。

网页文档入口为 /studio/docs/index.html；按模块查看为 /studio/docs/reporting-modules.html。文档来自各模块 README，构建后随服务发布，不依赖外站。

运行监控与后续可靠性建设见 [可靠上报与问题处理路线](../docs/可靠上报与问题处理路线.md)；网页阅读入口 `/studio/docs/reliability.html`。

## 监控平台

支持独立或同时启用 Prometheus + Grafana + Alertmanager、Apache SkyWalking。默认关闭；SkyWalking 使用 `monitoring-skywalking` Maven profile 并加载 Java Agent。配置、指标口径、普通 Spring 接入和部署物料见 [监控平台接入](../docs/监控平台接入.md)，网页 `/studio/docs/monitoring.html`。

## 对账业务监控

平台已在真实事务提交后记录新增实例、首次数据侧、收齐/迟到、缺数/缺报告超时、补齐/补报、规则结果、唯一完成结论及问题处理。规则执行和对账阶段提供独立耗时指标。通过现有监控开关同时支持 Prometheus 和 SkyWalking，无需采集方追加上报或创建表。

完整字段口径、幂等流程、Grafana 看板和告警模板见 [监控平台接入](../docs/监控平台接入.md)。这些指标是进程运行趋势；结果页及持久记录仍是精确账目来源。

## 业务异常通知

新增场景通知订阅、窗口合并投递、事件详情及死信审计补投入口。部署开关默认关闭，已有平台库先执行通知增量迁移；接入配置、架构图和功能边界见 [业务异常通知与处理](../docs/业务异常通知.md)。普通采集SDK没有新增消息表。
