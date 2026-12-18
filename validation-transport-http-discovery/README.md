# 原生 HTTP 注册发现接入

模块：`validation-transport-http-discovery`。通过平台目录发现 HTTP 实例，仍调用原有 POST /evidence；直连使用 validation-sdk 中的 HttpEvidenceTransport。

[返回分模块接入导航](../docs/分模块接入导航.md) · [完整业务接入流程](../docs/业务系统接入指南.md)

## 一、接入前准备

在平台发布限额限次等实际场景，确认 `appId / sceneId / planId / runId / stage`、两侧关联字段和 `sources` 身份授权，下载本应用的 `reconcile.json`。比对规则由平台保存和执行，客户端不实现校验器、不访问平台数据库、不建立本地消息表。

本仓库的 Maven 构件需先发布到团队制品库；本机联调用根目录的 `mvn -s config/maven-settings.xml -DskipTests install`。下文凭据均由部署环境注入。

## 二、依赖

```xml
<dependency>
  <groupId>io.reconcile</groupId>
  <artifactId>validation-transport-http-discovery</artifactId>
  <version>1.0.0-SNAPSHOT</version>
</dependency>
<dependency>
  <groupId>io.reconcile</groupId>
  <artifactId>validation-discovery-spring</artifactId>
  <version>1.0.0-SNAPSHOT</version>
</dependency>
<dependency>
  <groupId>io.reconcile</groupId>
  <artifactId>validation-discovery-consul</artifactId>
  <version>1.0.0-SNAPSHOT</version>
</dependency>
```

## 三、Bean 与地址配置

```java
package example.reporting;

import io.reconcile.discovery.TransportProtocol;
import io.reconcile.discovery.spring.DiscoveryBindings;
import io.reconcile.http.discovery.DiscoveryHttpEvidenceTransport;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

/** 原生 HTTP 的注册发现通道，适用于普通 Spring 5 / Boot 2。 */
@Configuration
public class HttpDiscoveryReportingConfiguration {
    /** 关闭时释放地址刷新线程及注册客户端。 */
    @Bean(destroyMethod = "close")
    public DiscoveryHttpEvidenceTransport evidenceTransport(Environment env) throws Exception {
        return new DiscoveryHttpEvidenceTransport(
            DiscoveryBindings.read(env, "report.discovery", TransportProtocol.HTTP),
            env.getRequiredProperty("report.token"),
            env.getProperty("report.timeout-ms", Integer.class, 3000));
    }
}
```

```yaml
report:
  token: ${RECONCILE_APP_TOKEN}
  timeout-ms: 3000
  discovery:
    mode: REGISTRY
    type: CONSUL
    server-address: http://127.0.0.1:8500
    service-name: reconcile-evidence
    namespace: default
    group: DEFAULT_GROUP
    refresh-ms: 5000
    max-stale-ms: 30000
```

不用 Spring 绑定时直接构造 DiscoveryOptions，不依赖 discovery-spring。构造器要求 REGISTRY、非空 token、1～60000ms timeout；旧 Spring 可手动配置纯 Java 对象。本配置类不读取固定 URL，不要同时装配直连 Bean。

## 四、平台发布 HTTP 实例

服务端引入对应注册插件，在 validation.server.ingress.http.discovery 配置相同目录维度和 advertise-host，详见 [HTTP 服务端](../validation-server/README.md)。HTTP 与 OpenFeign 共用 HTTP 服务记录；其他 RPC 记录不可用于 HTTP。

## 五、采集组件装配

### 普通 Spring / Spring MVC

同时依赖 `validation-spring`。在管理业务 Bean 的主容器导入本页通道配置类和 `CollectionConfiguration`，提供 `CollectionOptions`：

```java
package example.reporting;

import io.reconcile.spring.config.CollectionConfiguration;
import io.reconcile.spring.config.CollectionOptions;
import io.reconcile.spring.config.CollectionOptionsLoader;
import java.io.IOException;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.ClassPathResource;

/** 普通 Spring 的采集装配；另行导入选定协议的通道配置类。 */
@Configuration
@Import(CollectionConfiguration.class)
public class CollectionSetup {
    /** 平台下载的配置放在业务应用 classpath，启动时加载。 */
    @Bean
    public CollectionOptions collectionOptions() throws IOException {
        return CollectionOptionsLoader.load(new ClassPathResource("reconcile.json"));
    }
}
```

普通 Spring 使用现有属性加载器和占位符解析器；YAML 需要宿主先加载到 Environment，也可将相同键写为 properties。仅导入一次，Spring MVC 子容器不重复装配。已有自动代理创建器时按 [普通 Spring 接入](../validation-spring/README.md) 复用。

### Spring Boot

采集依赖换成 `validation-spring-boot-starter`，让主应用显式 `@Import` 本页通道配置类；不再导入上面的 `CollectionSetup` 或 `CollectionConfiguration`。

```yaml
reconcile:
  enabled: true
  config: classpath:reconcile.json
```

当前验证范围为 Boot 2.7 / JDK 8。通道 Bean 被采集 starter 注入 Publisher；一个 Publisher 只选择一个主 `EvidenceTransport`，组合降级时提供包装后的单一 Bean。

## 六、刷新与故障

首次查询失败中止构造；成功查到空列表允许启动但发送失败。后续查询成功为空时清空缓存；刷新失败仅在 max-stale-ms 预算内继续使用旧快照。实例选择来自本地列表，不在每次业务请求查询注册中心。注册中心身份与业务 token 分开配置。

## 七、支持范围

支持 Nacos、ZooKeeper、Consul、Eureka、etcd 平台目录；SOFARegistry/Tars Registry 明确拒绝。TLS 标记需与 HTTP 服务的真实 SSL 部署一致，信任链由 JVM 管理。其他注册参数见 [注册中心文档](../docs/注册中心与直连接入.md)。回执、采集与验收与原生 HTTP 相同。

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
| REGISTRY 配置启动失败 | 核对插件依赖和支持矩阵；删除固定 address / url，不自动退回直连 |
| 发送成功但一直 WAIT | 检查平台调度与规则执行；通道确认不等于比对通过 |

默认采集是 ASYNC + DROP_AND_COUNT，队列满会丢弃并计数；可配置 SYNC 或 CALLER_RUNS，但会增加提交线程耗时。快照序列化仍在业务线程完成。SDK 不保证进程崩溃后补发；没有客户端 Outbox。详见 [SDK 投递与隔离](../docs/SDK接入.md)。
