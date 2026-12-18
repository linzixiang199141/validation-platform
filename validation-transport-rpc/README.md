# RPC 公共签名与客户端工厂接入

模块：`validation-transport-rpc`。为六种 RPC 提供 EvidenceRpc、RpcEvidenceTransport、地址模式校验与 ManagedEvidenceRpc 生命周期；本模块自身不提供网络协议。

[返回分模块接入导航](../docs/分模块接入导航.md) · [完整业务接入流程](../docs/业务系统接入指南.md)

## 一、接入前准备

在平台发布限额限次等实际场景，确认 `appId / sceneId / planId / runId / stage`、两侧关联字段和 `sources` 身份授权，下载本应用的 `reconcile.json`。比对规则由平台保存和执行，客户端不实现校验器、不访问平台数据库、不建立本地消息表。

本仓库的 Maven 构件需先发布到团队制品库；本机联调用根目录的 `mvn -s config/maven-settings.xml -DskipTests install`。下文凭据均由部署环境注入。

## 二、依赖与协议选择

业务应用选择以下一个客户端模块，它会传递引入本模块：

| 协议 | 客户端文档 | 服务端文档 |
|---|---|---|
| Dubbo | [validation-transport-dubbo](../validation-transport-dubbo/README.md) | [validation-transport-dubbo-server](../validation-transport-dubbo-server/README.md) |
| gRPC | [validation-transport-grpc](../validation-transport-grpc/README.md) | [validation-transport-grpc-server](../validation-transport-grpc-server/README.md) |
| Thrift | [validation-transport-thrift](../validation-transport-thrift/README.md) | [validation-transport-thrift-server](../validation-transport-thrift-server/README.md) |
| SOFARPC | [validation-transport-sofa](../validation-transport-sofa/README.md) | [validation-transport-sofa-server](../validation-transport-sofa-server/README.md) |
| bRPC Java | [validation-transport-brpc](../validation-transport-brpc/README.md) | [validation-transport-brpc-server](../validation-transport-brpc-server/README.md) |
| Tars | [validation-transport-tars](../validation-transport-tars/README.md) | [validation-transport-tars-server](../validation-transport-tars-server/README.md) |

## 三、无 Spring / 旧 Spring 的直连方式

下面展示完整资源作用域。snapshotJson、principal、secret、hostPort 由宿主提供；生产复用一个长期客户端，停止时关闭，不要每条事件重建。

```java
import io.reconcile.api.model.Models.EvidenceEvent;
import io.reconcile.api.model.Models.Receipt;
import io.reconcile.api.support.Json;
import io.reconcile.discovery.TransportProtocol;
import io.reconcile.rpc.RpcEvidenceTransport;
import io.reconcile.rpc.discovery.ManagedEvidenceRpc;
import io.reconcile.rpc.discovery.RpcClientOptions;
import io.reconcile.rpc.discovery.RpcClients;

RpcClientOptions options = new RpcClientOptions();
options.setAddress(hostPort); // 例如 127.0.0.1:9092，不填 HTTP 路径。
options.setAlias("Reconcile.Evidence.Service");
options.setTimeoutMs(3000);
try (ManagedEvidenceRpc client = RpcClients.connect(TransportProtocol.THRIFT, options)) {
    RpcEvidenceTransport transport = new RpcEvidenceTransport(client, principal, secret);
    Receipt receipt = transport.send(Json.read(snapshotJson, EvidenceEvent.class));
}
```

## 四、手动创建注册发现配置

在调用 RpcClients.connect 之前设置，客户端不再设置 address：

```java
import io.reconcile.discovery.DiscoveryMode;
import io.reconcile.discovery.DiscoveryOptions;
import io.reconcile.discovery.RegistryType;

DiscoveryOptions discovery = new DiscoveryOptions();
discovery.setMode(DiscoveryMode.REGISTRY);
discovery.setType(RegistryType.CONSUL);
discovery.setServerAddress("http://127.0.0.1:8500");
discovery.setServiceName("reconcile-evidence");
discovery.setRefreshMs(5000);
discovery.setMaxStaleMs(30000);
options.setAddress(null);
options.setDiscovery(discovery);
```

额外依赖 validation-discovery-consul；其他中心按 [支持矩阵](../docs/注册中心与直连接入.md) 选择。普通 Spring 3.2 可以在现有 @Bean 工厂里手动创建这些纯 Java 对象；使用各协议文档的 DiscoveryBindings 绑定类则要求 Spring 5 / Boot 2 和 discovery-spring。

## 五、契约、扩展与异常

EvidenceRpc.submit 接受已签名的 JSON 信封并返回 RpcReply JSON，业务使用 RpcEvidenceTransport 包装，无需自行拼接。没有签名的 EvidenceEvent JSON 不能直接作为 RPC submit 正文。

RpcClients 通过 ServiceLoader 加载选定 RpcClientProvider：DIRECT 调协议原生客户端；通用 REGISTRY 先查平台目录，再调用同一个原生客户端；SOFA/Tars 原生模式委托各框架发现。新协议扩展 Provider 并注册 META-INF/services，同时提供独立服务端入口和明确支持矩阵。

HTTP/RPC 回执 id 为 caseId；平台拒绝转换为 ProtocolException。网络失败交由 Publisher 的有限重试；不能把任意异常伪装成 ACCEPTED。RPC 密钥至少 16 字符，身份和租户由服务端授权。

## 六、联调

选定协议页的完整配置和 [统一验收步骤](../docs/上报事件与联调.md) 共同构成接入流程。协议切换不改变 eventId、两侧关联键、规则或结果语义；REGISTRY 失败不会自动切换 DIRECT。
