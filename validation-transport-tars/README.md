# Tars 上报客户端接入

模块：`validation-transport-tars`。使用 Tars 原生协议 发送采集事件，由 `RpcEvidenceTransport` 统一签名；不承载场景编辑与查询。

[返回分模块接入导航](../docs/分模块接入导航.md) · [完整业务接入流程](../docs/业务系统接入指南.md)

## 一、接入前准备

在平台发布限额限次等实际场景，确认 `appId / sceneId / planId / runId / stage`、两侧关联字段和 `sources` 身份授权，下载本应用的 `reconcile.json`。比对规则由平台保存和执行，客户端不实现校验器、不访问平台数据库、不建立本地消息表。

本仓库的 Maven 构件需先发布到团队制品库；本机联调用根目录的 `mvn -s config/maven-settings.xml -DskipTests install`。下文凭据均由部署环境注入。

## 二、Maven 依赖

```xml
<dependency>
  <groupId>io.reconcile</groupId>
  <artifactId>validation-transport-tars</artifactId>
  <version>1.0.0-SNAPSHOT</version>
</dependency>
<dependency>
  <groupId>io.reconcile</groupId>
  <artifactId>validation-discovery-spring</artifactId>
  <version>1.0.0-SNAPSHOT</version>
</dependency>
```

以上 DiscoveryBindings 属性绑定方式适用普通 Spring 5 / Boot 2；采集再按宿主增加 validation-spring 或 starter。旧 Spring 3.2 不引入 discovery-spring，使用 [公共 RPC 手动配置](../validation-transport-rpc/README.md) 的纯 Java DiscoveryOptions 和客户端工厂。

## 三、配置客户端 Bean

```java
package example.reporting;

import io.reconcile.api.transport.EvidenceTransport;
import io.reconcile.discovery.TransportProtocol;
import io.reconcile.discovery.spring.DiscoveryBindings;
import io.reconcile.rpc.RpcEvidenceTransport;
import io.reconcile.rpc.discovery.ManagedEvidenceRpc;
import io.reconcile.rpc.discovery.RpcClientOptions;
import io.reconcile.rpc.discovery.RpcClients;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

/** 业务应用的 Tars 上报配置；由普通 Spring 5 或 Boot 2 导入。 */
@Configuration
public class TarsReportingConfiguration {
    /** 建立直连或注册发现客户端；随容器关闭释放目录与网络资源。 */
    @Bean(destroyMethod = "close")
    public ManagedEvidenceRpc evidenceRpc(Environment env) throws Exception {
        RpcClientOptions options = new RpcClientOptions();
        options.setAddress(env.getProperty("report.address"));
        options.setAlias(env.getProperty("report.alias", "Reconcile.Evidence.Service"));
        options.setTimeoutMs(env.getProperty("report.timeout-ms", Integer.class, 3000));
        options.setDiscovery(DiscoveryBindings.read(
            env, "report.discovery", TransportProtocol.TARS));
        return RpcClients.connect(TransportProtocol.TARS, options);
    }

    /** 固定认证主体与密钥；统一包装签名、调用及回执校验。 */
    @Bean
    public EvidenceTransport evidenceTransport(
            ManagedEvidenceRpc client,
            @Value("${report.principal}") String principal,
            @Value("${report.secret}") String secret) {
        return new RpcEvidenceTransport(client, principal, secret);
    }
}
```

完整源文件：[示例配置类](docs/examples/TarsReportingConfiguration.java)。把配置类放入业务代码并由容器扫描或 @Import。

## 四、选择地址模式

### DIRECT 直连

```yaml
report:
  principal: trade-source
  secret: ${RECONCILE_RPC_SECRET}
  address: 127.0.0.1:18600
  alias: Reconcile.Evidence.Service
  timeout-ms: 3000
  discovery:
    mode: DIRECT
```

report.* 是本页配置类读取的属性，不是引入依赖即可生效的全局自动配置。DIRECT 不填注册中心 type/server-address；远程部署替换本机地址。

### REGISTRY 注册发现
客户端再加一个注册中心模块，例如：

```xml
<dependency>
  <groupId>io.reconcile</groupId>
  <artifactId>validation-discovery-nacos</artifactId>
  <version>1.0.0-SNAPSHOT</version>
</dependency>
```

```yaml
report:
  principal: trade-source
  secret: ${RECONCILE_RPC_SECRET}
  alias: Reconcile.Evidence.Service
  timeout-ms: 3000
  discovery:
    mode: REGISTRY
    type: NACOS
    server-address: ${NACOS_ADDRESS}
    service-name: reconcile-evidence
    namespace: default
    group: DEFAULT_GROUP
    timeout-ms: 3000
    refresh-ms: 5000
    max-stale-ms: 30000
    max-instances: 256
```

删除 report.address。服务端也按相同协议、service-name、namespace、group、alias 和 secure 发布。Nacos/ZooKeeper/Consul/Eureka/etcd 均使用本平台目录格式；不能直接消费其他系统已有的框架原生服务记录。各注册中心依赖与地址格式见 [支持矩阵与参数](../docs/注册中心与直连接入.md)。

### Tars Registry 原生模式

客户端不填 report.address，使用 Locator；服务端还需要 Node 与预部署记录：

```yaml
# 客户端 report.discovery
mode: REGISTRY
type: TARS
server-address: tars.tarsregistry.QueryObj@tcp -h registry.internal -p 17890
```

```yaml
# 服务端 validation.server.ingress.tars.discovery
mode: REGISTRY
type: TARS
server-address: tars.tarsregistry.QueryObj@tcp -h registry.internal -p 17890
node-address: tars.tarsnode.ServerObj@tcp -h node.internal -p 19385
application: Reconcile
server-name: Evidence
```

双方 alias 为 Reconcile.Evidence.Service，服务端 host/port 与 Tars 平台部署记录一致，并由对应 Node 管理当前进程。启动不会代建 Tars 部署记录；关闭停止心跳，不删除部署配置。原生模式不支持通用 namespace/group 隔离或凭据绑定，真实 Tars 平台仍需联调。

## 五、接入采集组件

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

## 六、平台服务端对应配置

平台引入 `validation-transport-tars-server`，在发行包选择 `tars` profile。最小直连配置：

```yaml
validation:
  server:
    rpc:
      secrets:
        trade-source: ${RECONCILE_RPC_SECRET}
    ingress:
      tars:
        enabled: true
        host: 127.0.0.1
        port: 18600
        alias: Reconcile.Evidence.Service
        discovery:
          mode: DIRECT
```

该 YAML 合并到平台现有数据库、HTTP 管理和令牌配置；只新增协议入口。详细打包、注册和生命周期见 [本协议服务端接入](../validation-transport-tars-server/README.md)。

## 七、协议特性与确认语义

alias 是 servant 名称，默认 Reconcile.Evidence.Service。工厂创建并管理独立 Communicator；已有 Tars 宿主需要复用其运行时，独立服务端不会覆盖既有全局 AppContext。

签名 principal 的密钥至少 16 个字符，与平台 `validation.server.rpc.secrets` 匹配。鉴权同时检查计划 sources、侧权限及租户授权；不要把认证密钥写进注册目录。RPC 回执 ACCEPTED / DUPLICATE 表示平台接收，Receipt.id 是 caseId，不代表 MATCH/PASS。SDK 重试保留同一 eventId 和快照。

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
