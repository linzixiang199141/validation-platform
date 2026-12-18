# RocketMQ 上报客户端接入

模块：`validation-transport-rocketmq`。将固定采集事件签名发送至约定 Topic；Broker 接收与平台落库分别确认。

[返回分模块接入导航](../docs/分模块接入导航.md) · [完整业务接入流程](../docs/业务系统接入指南.md)

## 一、接入前准备

在平台发布限额限次等实际场景，确认 `appId / sceneId / planId / runId / stage`、两侧关联字段和 `sources` 身份授权，下载本应用的 `reconcile.json`。比对规则由平台保存和执行，客户端不实现校验器、不访问平台数据库、不建立本地消息表。

本仓库的 Maven 构件需先发布到团队制品库；本机联调用根目录的 `mvn -s config/maven-settings.xml -DskipTests install`。下文凭据均由部署环境注入。

## 二、依赖与平台分配参数

```xml
<dependency>
  <groupId>io.reconcile</groupId>
  <artifactId>validation-transport-rocketmq</artifactId>
  <version>1.0.0-SNAPSHOT</version>
</dependency>
```

普通 Spring 另加 validation-spring；Boot 另加 starter。平台分配 NameServer、Topic、应用 principal、签名密钥以及可选 HTTP 降级令牌。生产者只发证据 Topic，不能向平台内部调度 Topic 写消息。

| 环境参数 | 含义 |
|---|---|
| ROCKETMQ_NAMESRV_ADDR | NameServer 地址，不是 Broker 业务端口 |
| ROCKETMQ_PRODUCER_GROUP | 当前应用生产者组 |
| RECONCILE_EVIDENCE_TOPIC | 平台证据消费者订阅的 Topic |
| RECONCILE_PRINCIPAL | 计划 sources 授权的身份 |
| RECONCILE_MESSAGE_SECRET | 身份 HMAC 密钥，至少 16 字符 |
| RECONCILE_PLATFORM_URL / RECONCILE_APP_TOKEN | HTTP 降级地址与同一身份令牌 |

## 三、Spring Bean 与 HTTP 降级

```java
package example.onboarding;

import io.reconcile.api.http.HttpJsonClient;
import io.reconcile.api.transport.EvidenceTransport;
import io.reconcile.rocketmq.producer.RocketMqSender;
import io.reconcile.rocketmq.transport.RocketMqEvidenceTransport;
import io.reconcile.sdk.capture.DeliveryMetrics;
import io.reconcile.sdk.transport.FallbackEvidenceTransport;
import io.reconcile.sdk.transport.HttpEvidenceTransport;
import org.apache.rocketmq.client.producer.DefaultMQProducer;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** 可选消息通道：替换 HTTP 配置类，复用 SDK 装配提供的投递指标。 */
@Configuration
public class RocketMqCollectionConfiguration {
  /** 生命周期由 Spring 管理；不同应用使用平台分配的生产组和 Topic。 */
  @Bean(initMethod = "start", destroyMethod = "shutdown")
  public DefaultMQProducer evidenceProducer(
      @Value("${ROCKETMQ_PRODUCER_GROUP}") String group,
      @Value("${ROCKETMQ_NAMESRV_ADDR}") String namesrv) {
    DefaultMQProducer producer = new DefaultMQProducer(group);
    producer.setNamesrvAddr(namesrv);
    producer.setSendMsgTimeout(1000);
    return producer;
  }
  /** 消息身份与 HTTP 令牌身份保持一致，降级和重试保留原事件编号。 */
  @Bean
  public EvidenceTransport evidenceTransport(
      DefaultMQProducer producer, DeliveryMetrics metrics,
      @Value("${RECONCILE_PRINCIPAL}") String principal,
      @Value("${RECONCILE_MESSAGE_SECRET}") String secret,
      @Value("${RECONCILE_EVIDENCE_TOPIC}") String topic,
      @Value("${RECONCILE_PLATFORM_URL}") String baseUrl,
      @Value("${RECONCILE_APP_TOKEN}") String token) {
    EvidenceTransport primary = new RocketMqEvidenceTransport(
        new RocketMqSender(producer, principal, secret, 1000), topic);
    EvidenceTransport fallback = new HttpEvidenceTransport(
        new HttpJsonClient(baseUrl, token, 1000), "/evidence");
    return new FallbackEvidenceTransport(primary, fallback, 10000, metrics);
  }
}
```

该类完整配置生产者生命周期和 FallbackEvidenceTransport；DeliveryMetrics 来自普通 Spring / Boot 采集装配。10000 是降级通道的熔断冷却毫秒，不是单次网络超时。HTTP 降级必须映射同一认证身份、租户和 side 权限。

仅使用消息时将 evidenceTransport 返回值改为 primary，删除备用 HTTP 依赖参数；也可以手动定义单一 RocketMqEvidenceTransport Bean。SDK 无客户端消息表、无扫业务库补发。

## 四、采集组件装配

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

## 五、发送、重试和确认

RocketMqSender 使用实际 MQProducer 同步等待 SEND_OK；默认 ASYNC Publisher 将等待隔离在发送线程。BROKER_ACCEPTED 的 id 是 eventId，不是 caseId；平台消费者验签、授权并落库后才 ACK，业务通过场景/批次/关联键查询最终实例。

刷盘超时或网络超时可能已经写入 Broker，重试/降级使用相同 eventId、observedAt 和数据。不要把未签名 EvidenceEvent JSON 直接发到 Topic；使用 RocketMqSender 封装签名信封。SDK 的 sendAttempts 与原生生产者重试预算需一起评估，避免多层重试拖长占用。

已有业务消息的消费线程若要求平台落库后再 ACK，需要同步 HTTP/RPC 并确认 ACCEPTED/DUPLICATE。转发 RocketMQ 得到的是下一跳 Broker 确认，异步本地队列接受也不是平台落库。

## 六、平台部署与租户隔离

详见 [RocketMQ 平台服务端](../validation-transport-rocketmq-server/README.md)。当前自动装配通过 scheduling-mode=ROCKETMQ 启用消息配置，不能仅引入 jar 就认为证据消费已经开启。

RocketMQ 使用 NameServer / Broker 路由，不使用 RPC 的 DIRECT/REGISTRY 配置。不同租户可配置独立集群、Topic 和组，但还需要服务端可信身份与租户映射；Topic 名本身不是授权。见 [多租户消息配置](../docs/多协议接入与租户隔离.md)。

## 七、上下文、监控与关闭

业务消息需要关联上下文时使用 RocketMqContextAdapter，在真实发送/消费边界注入恢复；本上报通道的消息本身已经带关联键。关注 SDK dropped/failed/timedOut/fallback，Broker 堆积和死信，以及平台 MISSING。

Spring 关闭时 Publisher 先排空自身有界队列，再关闭所依赖生产者；不要提前手工 shutdown 共享生产者。进程强制退出无法保证排空。实际 Broker 认证 ACL 与应用 HMAC 是不同层，按宿主 MQProducer 配置 Broker 凭据。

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
