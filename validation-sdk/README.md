# 原生 HTTP 与核心 SDK 接入

可选开启 [文件缓冲与异步补传](../docs/文件缓冲与异步补传.md)：断网保留冻结事件，重启恢复，不建业务消息表。

公共组件包装、HTTP/gRPC 自动采集适配和源消息接入见 [低侵入数据采集](../docs/低侵入数据采集.md)。

新增统一客户端入口，复用原有协议和采集配置；最小代码、资源所有权与四步向导见 [简化接入](../docs/简化接入与平台演进.md)。

模块：`validation-sdk`。提供 Collector、关联上下文、有界投递和 HttpEvidenceTransport；原生 HTTP 没有额外的 transport-http 模块。

[返回分模块接入导航](../docs/分模块接入导航.md) · [完整业务接入流程](../docs/业务系统接入指南.md)

## 一、接入前准备

在平台发布限额限次等实际场景，确认 `appId / sceneId / planId / runId / stage`、两侧关联字段和 `sources` 身份授权，下载本应用的 `reconcile.json`。比对规则由平台保存和执行，客户端不实现校验器、不访问平台数据库、不建立本地消息表。

本仓库的 Maven 构件需先发布到团队制品库；本机联调用根目录的 `mvn -s config/maven-settings.xml -DskipTests install`。下文凭据均由部署环境注入。

## 二、依赖选择

```xml
<dependency>
  <groupId>io.reconcile</groupId>
  <artifactId>validation-sdk</artifactId>
  <version>1.0.0-SNAPSHOT</version>
</dependency>
```

非 Spring 应用直接依赖 SDK。普通 Spring 选择 validation-spring；Boot 选择 validation-spring-boot-starter，它们会传递引入 SDK，不必三套重复声明。

## 三、原生 HTTP 通道

```java
package example.onboarding;

import io.reconcile.api.http.HttpJsonClient;
import io.reconcile.api.transport.EvidenceTransport;
import io.reconcile.sdk.transport.HttpEvidenceTransport;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** 使用方的 HTTP 采集通道配置，由普通 Spring 或 Boot 主容器导入。 */
@Configuration
public class HttpCollectionConfiguration {
  /** 当前应用独立令牌由环境注入；1000ms 为连接、读取各自的超时参数。 */
  @Bean
  public EvidenceTransport evidenceTransport(
      @Value("${RECONCILE_PLATFORM_URL}") String baseUrl,
      @Value("${RECONCILE_APP_TOKEN}") String appToken) {
    return new HttpEvidenceTransport(new HttpJsonClient(baseUrl, appToken, 1000), "/evidence");
  }
}
```

将该配置类放入应用并显式导入。RECONCILE_PLATFORM_URL 配置平台根地址，例如本机 http://127.0.0.1:9080；RECONCILE_APP_TOKEN 使用当前应用的 HTTP 上报令牌。接口为 POST /evidence，认证为 Authorization: Bearer。构造参数为连接/读取超时毫秒；客户端关闭重定向，每次请求关闭连接。

## 四、框架装配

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

## 五、直接发送与采集入口

已有固定 EvidenceEvent 时可以同步发送；此方式不会经过 AOP、采样或 Publisher 隔离：

```java
import io.reconcile.api.http.HttpJsonClient;
import io.reconcile.api.model.Models.EvidenceEvent;
import io.reconcile.api.model.Models.Receipt;
import io.reconcile.api.support.Json;
import io.reconcile.api.transport.EvidenceTransport;
import io.reconcile.sdk.transport.HttpEvidenceTransport;

// snapshotJson 是已冻结的采集事件 JSON，不是规则计划。
EvidenceEvent event = Json.read(snapshotJson, EvidenceEvent.class);
EvidenceTransport transport = new HttpEvidenceTransport(
    new HttpJsonClient(platformUrl, appToken, 3000), "/evidence");
Receipt receipt = transport.send(event);
```

需要低侵入采集时使用 [普通 Spring](../validation-spring/README.md) 或 [Boot starter](../validation-spring-boot-starter/README.md)。非 Spring 使用 [完整 SDK 配置](../docs/SDK接入.md) 中的 CaptureBinding、Collector 和 AsyncEvidencePublisher；调用方负责关闭 Publisher。

支持 CONTEXT 共享键与 RULE 字段提取。跨线程使用 ContextAwareExecutor，跨进程需要在实际中间件边界注入和恢复，SDK 不自动拦截所有 RPC。切换上报协议不改变关联算法。

## 六、注册发现与降级

固定 URL 属于 DIRECT；REGISTRY 另加 [HTTP 发现模块](../validation-transport-http-discovery/README.md)，替换 EvidenceTransport Bean。不要给 HttpJsonClient 传 Nacos/Consul 地址。

HTTP 可作为 RocketMQ 的显式降级通道，见 [RocketMQ 客户端](../validation-transport-rocketmq/README.md)；降级保留相同 eventId、数据和身份。

## 七、接口契约与回执

EvidenceEvent 的字段、双边关联及所有协议通用联调步骤见 [采集事件与验收](../docs/上报事件与联调.md)。HTTP 返回 ACCEPTED / DUPLICATE，Receipt.id 为 caseId。网络超时不能证明远端未接收，重试保留原事件。平台普通 4xx 拒绝通过 ProtocolException 暴露。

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

### 文件补传的批量与并发

文件模式默认每目录 2 个发送者、每批最多 64 条 / 256 KiB，不等待凑满或写满 100 MiB。同文件仅一个在途批次，部分失败只确认连续成功前缀；已封口且全部确认才删除。原生 HTTP 使用 `/evidence/batch`；其他未提供批量能力的通道保留逐条协议，按文件并行。接入旧 HTTP 服务端先关闭文件批量开关。三种语言配置与恢复边界见[文件缓冲与异步补传](../docs/文件缓冲与异步补传.md)。
