# 普通 Spring / Spring MVC 采集接入

可选开启 [文件缓冲与异步补传](../docs/文件缓冲与异步补传.md)：断网保留冻结事件，重启恢复，不建业务消息表。

新增统一客户端入口，复用原有协议和采集配置；最小代码、资源所有权与四步向导见 [简化接入](../docs/简化接入与平台演进.md)。

模块：`validation-spring`。在核心 SDK 上提供注解与配置式 AOP、XML / Java 装配；不要求业务应用使用 Spring Boot。

[返回分模块接入导航](../docs/分模块接入导航.md) · [完整业务接入流程](../docs/业务系统接入指南.md)

## 一、接入前准备

在平台发布限额限次等实际场景，确认 `appId / sceneId / planId / runId / stage`、两侧关联字段和 `sources` 身份授权，下载本应用的 `reconcile.json`。比对规则由平台保存和执行，客户端不实现校验器、不访问平台数据库、不建立本地消息表。

本仓库的 Maven 构件需先发布到团队制品库；本机联调用根目录的 `mvn -s config/maven-settings.xml -DskipTests install`。下文凭据均由部署环境注入。

## 二、依赖与通道

```xml
<dependency>
  <groupId>io.reconcile</groupId>
  <artifactId>validation-spring</artifactId>
  <version>1.0.0-SNAPSHOT</version>
</dependency>
```

按 [分模块导航](../docs/分模块接入导航.md) 再选择 HTTP、OpenFeign、RocketMQ 或 RPC。上报通道和采集方式独立，所有通道注入同一个 EvidenceTransport 契约。

## 三、Java 配置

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

主容器导入 CollectionSetup 和所选通道配置类。HttpCollectionConfiguration 是原生 HTTP 示例；RPC 的 DiscoveryBindings 方式另需 Spring 5，旧 Spring 3.2 按公共 RPC 文档手动构造纯 Java 选项。

## 四、XML 配置

下面是可直接导入主容器的 HTTP 示例；宿主已有 property-placeholder 时复用原有配置：

```xml
<?xml version="1.0" encoding="UTF-8"?>
<beans xmlns="http://www.springframework.org/schema/beans"
       xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
       xmlns:context="http://www.springframework.org/schema/context"
       xsi:schemaLocation="http://www.springframework.org/schema/beans https://www.springframework.org/schema/beans/spring-beans.xsd
                           http://www.springframework.org/schema/context https://www.springframework.org/schema/context/spring-context.xsd">
  <!-- 若业务父容器已有占位符处理器，复用已有处理器。环境变量或 JVM -D 提供配置。 -->
  <context:property-placeholder/>
  <bean id="collectionOptions" class="io.reconcile.spring.config.CollectionOptionsLoader" factory-method="load">
    <constructor-arg value="classpath:reconcile.json"/>
  </bean>
  <bean id="platformClient" class="io.reconcile.api.http.HttpJsonClient">
    <constructor-arg index="0" value="${RECONCILE_PLATFORM_URL}"/>
    <constructor-arg index="1" value="${RECONCILE_APP_TOKEN}"/>
    <constructor-arg index="2" value="1000"/>
  </bean>
  <bean id="evidenceTransport" class="io.reconcile.sdk.transport.HttpEvidenceTransport">
    <constructor-arg ref="platformClient"/>
    <constructor-arg value="/evidence"/>
  </bean>
  <import resource="classpath:META-INF/reconcile/collection.xml"/>
</beans>
```

XML 与 Java 二选一。Spring MVC 的业务 Bean 所在父容器必须拥有采集 Advisor；DispatcherServlet 子容器不重复导入。已有自动代理创建器时不要再导入创建器，手动声明 CollectionOptions、DeliveryMetrics、RuleKeyResolver、AsyncEvidencePublisher、Collector、CaptureAdvisor，复用宿主代理创建器；对应参数见模块内 META-INF/reconcile/collection.xml。

## 五、业务采集点

两侧分别下载自己的配置。下例为来源侧实际 Bean 方法片段，binding 与下载文件完全一致：

```java
@ReconcileCapture(binding = "limit-baseline")
public LimitResult check(LimitRequest request) {
    return limitService.calculate(request);
}
```

注解位于 io.reconcile.spring.annotation.ReconcileCapture；使用真实业务类型。返回时采集快照，旧逻辑和新逻辑的调用、灰度决策、影子写隔离仍由业务流程控制。

不能改方法注解时，在 reconcile.json 的 methods 中配置完整类名#方法(参数类型) 与 binding；私有/final 方法、同 Bean 自调用不能依赖代理采集。特殊时机调用 Collector.capture。

写入场景使用 AFTER_COMMIT，只上报实际提交结果。事务 Advisor 必须在采集 Advisor 外层，例如事务 order=0、采集 order=100；回滚不报提交结果，没有活动事务记采集失败。默认无客户端本地消息表，提交后进程崩溃可能漏报。

## 六、关联、容量与配置变更

CONTEXT 需要在分流前创建同一个 CorrelationScope；RULE 从业务输入提取同义关联字段。两侧 sampleRate、归组维度必须一致。完整 [上下文与采集示例](../docs/SDK接入.md) 已包含跨线程 TTL、跨系统关联、方法配置与事务边界。

reconcile.json 启动时加载，平台修改后需要下载并重新部署，本模块没有默认热更新。ASYNC 只隔离发送等待，快照序列化仍有业务线程开销。对大对象配置字段提取和大小上限。

## 七、验收

确认容器中只有一套 Collector/Publisher/Advisor、一个主 EvidenceTransport，调用一次真实代理方法。观察采集指标并在平台确认 MATCH/DIFF/MISSING，详见 [采集事件与验收](../docs/上报事件与联调.md)。常见漏采首先检查代理边界、binding 与方法签名。
