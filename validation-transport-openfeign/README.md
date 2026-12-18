# Spring Cloud OpenFeign 上报接入

模块：`validation-transport-openfeign`。使用 Spring Cloud OpenFeign 调用平台 HTTP /evidence；服务端复用 HTTP 接口。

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
<dependency>
  <groupId>io.reconcile</groupId>
  <artifactId>validation-transport-openfeign</artifactId>
  <version>1.0.0-SNAPSHOT</version>
</dependency>
```

普通 Spring 5 将 starter 换成 validation-spring，并按第四节显式导入。工程当前组合为 Spring 5.3 / Boot 2.7 / OpenFeign 3.1；旧 Spring 3.2 使用原生 HTTP 或纯 Java RPC 客户端。

## 三、地址模式与 Spring Cloud 原生接入

| discovery.mode | 实例来源 | URL 配置 |
|---|---|---|
| SPRING_CLOUD | 宿主 DiscoveryClient / ServiceInstanceListSupplier → 标准 Spring Cloud LoadBalancer | 不填 url，填写 service-id |
| DIRECT（默认） | 固定 HTTP 地址 | 必填 url |
| PLATFORM_REGISTRY | 本平台 InstanceDirectory；旧名称 REGISTRY 仍兼容 | 不填 url，配置平台 discovery 参数 |

SPRING_CLOUD 的注册中心连接由宿主的原生发现 starter 管理；客户端直接使用原生服务记录。平台目录模式的注册记录不等同于 Spring Cloud 原生服务记录，两端必须使用同一体系。服务端原生注册配置见 [HTTP 服务端](../validation-server/README.md)。

```mermaid
sequenceDiagram
    participant S as 平台HTTP服务
    participant R as 原生注册中心
    participant D as 宿主DiscoveryClient
    participant L as Spring Cloud LoadBalancer
    participant F as 平台Feign客户端
    participant K as 采集SDK
    S->>R: 原生starter注册实际HTTP端口、维持健康
    K->>F: 上报EvidenceEvent
    F->>L: 按service-id选择实例
    L->>D: 获取实例列表（缓存策略由宿主配置）
    D->>R: 发现可用实例（方式由发现实现决定）
    R-->>D: 原生服务记录
    D-->>L: 可用实例
    L-->>F: 目标HTTP地址
    F->>S: POST /evidence + 应用身份
    S-->>K: ACCEPTED / DUPLICATE + caseId
    S->>R: 关闭时注销
```

### Boot：原生 Consul 示例

第二节依赖已经包含 Spring Cloud LoadBalancer；业务宿主还需原生注册发现 starter。示例使用与本工程版本配套的 Consul：

```xml
<dependency>
  <groupId>org.springframework.cloud</groupId>
  <artifactId>spring-cloud-starter-consul-discovery</artifactId>
  <version>3.1.4</version>
</dependency>
```

```yaml
spring:
  cloud:
    consul:
      host: ${CONSUL_HOST:127.0.0.1}
      port: ${CONSUL_PORT:8500}
      discovery:
        register: false # 仅发现平台；业务自身需要注册时按宿主要求配置
        query-passing: true
reconcile:
  enabled: true
  config: classpath:reconcile.json
validation:
  transport:
    type: OPENFEIGN
    openfeign:
      service-id: reconcile-evidence # 等于服务端的原生服务名
      token: ${RECONCILE_APP_TOKEN}
      connect-timeout-ms: 1000
      read-timeout-ms: 3000
      discovery:
        mode: SPRING_CLOUD
```

必须删除 `openfeign.url`，也不能混入平台目录的 `discovery.type/server-address/service-name/group` 等参数。原生认证、命名空间、实例缓存等由各 starter 的 `spring.cloud.*` 配置管理；客户端与平台必须处于可互相发现的服务范围。

已有 Nacos、Eureka 等宿主应用，可复用其与当前 Spring Cloud 版本兼容的原生 DiscoveryClient / LoadBalancer；平台不另建一套注册客户端。各原生 provider 的兼容性与真实集群连通性需要部署验收，本次原生 Consul 在 HTTP 协议桩上完成注册发现验证。

本地不运行注册中心时，可使用官方 SimpleDiscoveryClient 验证原生选址链：

```yaml
spring:
  cloud:
    discovery:
      client:
        simple:
          instances:
            reconcile-evidence:
              - uri: http://127.0.0.1:9080
```

这只是静态实例列表，不提供远端注册或健康摘除。继续设置 `mode: SPRING_CLOUD` 和 `service-id`，不要再填 `url`；联调时不引入远端发现 starter。

### Boot：直连配置

```yaml
reconcile:
  enabled: true
  config: classpath:reconcile.json
validation:
  transport:
    type: OPENFEIGN
    openfeign:
      url: http://127.0.0.1:9080
      token: ${RECONCILE_APP_TOKEN}
      connect-timeout-ms: 1000
      read-timeout-ms: 3000
      discovery:
        mode: DIRECT
```

无需自行声明 EvidenceTransport，也无需扫描整套业务包的 Feign。已有自定义 EvidenceTransport 时自动配置不覆盖；避免同时装配其他主通道。

## 四、普通 Spring 5

```java
package example.reporting;

import io.reconcile.openfeign.OpenFeignTransportAutoConfiguration;
import org.springframework.boot.autoconfigure.http.HttpMessageConvertersAutoConfiguration;
import org.springframework.cloud.openfeign.FeignAutoConfiguration;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;

/** 由普通 Spring 主容器导入，不需要启动 SpringApplication。 */
@Configuration
@Import({HttpMessageConvertersAutoConfiguration.class,
         org.springframework.cloud.loadbalancer.config.LoadBalancerAutoConfiguration.class,
         org.springframework.cloud.loadbalancer.config.BlockingLoadBalancerClientAutoConfiguration.class,
         FeignAutoConfiguration.class,
         OpenFeignTransportAutoConfiguration.class})
public class FeignReportingConfiguration {
}
```

SPRING_CLOUD 模式还需宿主提供 `DiscoveryClient` Bean 或完整实例供应器配置；上述配置负责标准负载均衡装配，不能凭空连接注册中心。普通 Spring 原生发现与直连都已通过真实 HTTP 测试。

Environment 提供 validation.transport.* 属性；已有 placeholder 解析器需生效。再按 [普通 Spring 采集](../validation-spring/README.md) 加载 CollectionOptions 和 CollectionConfiguration，Feign 自动配置已经提供通道 Bean，不再声明 HTTP Bean。

## 五、平台目录模式（PLATFORM_REGISTRY）

增加一个注册模块，例如 Consul：

```xml
<dependency>
  <groupId>io.reconcile</groupId>
  <artifactId>validation-discovery-consul</artifactId>
  <version>1.0.0-SNAPSHOT</version>
</dependency>
```

```yaml
validation:
  transport:
    type: OPENFEIGN
    openfeign:
      token: ${RECONCILE_APP_TOKEN}
      connect-timeout-ms: 1000
      read-timeout-ms: 3000
      discovery:
        mode: PLATFORM_REGISTRY
        type: CONSUL
        server-address: http://127.0.0.1:8500
        service-name: reconcile-evidence
        namespace: default
        group: DEFAULT_GROUP
        refresh-ms: 5000
        max-stale-ms: 30000
```

删除 openfeign.url，保留 Boot 的 reconcile 配置。平台按 [HTTP 服务端注册](../validation-server/README.md) 公布实例。支持五种通用注册中心，SOFARegistry/Tars Registry 不支持；它们不是任意 Spring Cloud 服务发现配置的别名。

## 六、隔离与参数

| 属性 | 默认/要求 |
|---|---|
| validation.transport.type | 明确设置 OPENFEIGN 才启用 |
| openfeign.url | DIRECT 必填，其他模式禁止填写 |
| openfeign.service-id | SPRING_CLOUD 必填，原生服务名 |
| openfeign.token | 应用 HTTP 令牌，必填 |
| connect-timeout-ms | 默认 1000，正数毫秒 |
| read-timeout-ms | 默认 3000，正数毫秒 |
| discovery.mode | DIRECT / SPRING_CLOUD / PLATFORM_REGISTRY（兼容 REGISTRY） |
| discovery | 平台目录模式需与服务端目录一致；SPRING_CLOUD 仅填写 mode |

专属 Feign contextId 隔离配置。Feign 自身不重试、不跟随重定向；SDK 统一控制投递。PLATFORM_REGISTRY 的 DiscoveryFeignClient 改写实际目标，地址选择由平台 InstanceDirectory 完成，不依赖宿主 Spring Cloud LoadBalancer。空目录时失败，内部逻辑占位主机不会被用于实际发送。SPRING_CLOUD 使用官方 FeignBlockingLoadBalancerClient，并复用宿主 LoadBalancerClient 和 LoadBalancerClientFactory；不创建平台目录。无可用实例返回 503，由 SDK 按既有投递策略处理。

## 七、平台与回执

服务端不需要 OpenFeign Server 模块，复用 [validation-server 的 HTTP 入口](../validation-server/README.md)。ACCEPTED / DUPLICATE 为平台接收回执，id 为 caseId。普通 4xx 透出拒绝原因类型，不输出敏感正文。TLS 使用真实 HTTPS 服务及信任链。

## 八、联调与验收

1. 平台先发布计划，再启动对应服务端入口；客户端采用双方约定的地址模式和身份。
2. 使用本应用下载的 `reconcile.json`，通过 Spring 代理调用带 `@ReconcileCapture(binding = "实际绑定ID")` 的业务方法，或调用 `Collector.capture`。
3. 两侧使用相同业务操作和限次项，平台最终应显示 MATCH；新一组请求人为制造不同结果，应显示 DIFF。
4. 只发一侧，等待计划截止及调度完成后检查 MISSING；完整重投相同事件应去重。
5. 在“对账结果”检查真实数据、规则结论，在“异常分析”查看失败规则；结果与传输回执分别确认。

[限额限次完整联调样例](../docs/业务系统接入指南.md) 提供发布计划、两侧数据、查询与验收步骤。手工 JSON 的明文 matchKey 与 SDK RULE 生成的摘要键不能混用；每轮实验更换 runId 和 eventId，双方共享同一 runId。

## 九、常见问题与运行边界

| 现象 | 处理方式 |
|---|---|
| 没有数据 | 检查采样、binding、Spring 代理边界、SDK captureFailed / failed / dropped |
| 两侧分别成为 MISSING | 核对归组维度、关联键、stage 和 runId；appId 是计划归属，不是各自系统名 |
| 认证或授权拒绝 | 核对认证身份、凭据、计划 sources 对 side 的授权及租户映射 |
| 409 内容冲突 | 相同 eventId 的正文、observedAt 必须保持不变 |
| 无健康实例 | 检查注册目录维度、监听地址和 advertise-host；不能登记通配监听地址 |
| SPRING_CLOUD 启动失败 | 检查 service-id、删除 url 和平台目录参数，保证 LoadBalancer 装配且未禁用发现 |
| REGISTRY 配置启动失败 | 核对插件依赖和支持矩阵；删除固定 address / url，不自动退回直连 |
| 发送成功但一直 WAIT | 检查平台调度与规则执行；通道确认不等于比对通过 |

默认采集是 ASYNC + DROP_AND_COUNT，队列满会丢弃并计数；可配置 SYNC 或 CALLER_RUNS，但会增加提交线程耗时。快照序列化仍在业务线程完成。SDK 不保证进程崩溃后补发；没有客户端 Outbox。详见 [SDK 投递与隔离](../docs/SDK接入.md)。
