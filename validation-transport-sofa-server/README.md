# SOFARPC 平台服务端接入

模块：`validation-transport-sofa-server`。把平台已有 `EvidenceRpc` 业务入口导出为 Bolt；仅平台部署方引入，业务应用使用 [对应客户端](../validation-transport-sofa/README.md)。

[返回分模块接入导航](../docs/分模块接入导航.md)

## 一、职责与前置条件

协议层负责监听、协议编解码与资源释放，`RpcEndpointConfiguration` 负责签名和可信身份接入，`ValidationService` 完成关联、持久化与调度。先准备平台数据库、计划、身份授权及独立 RPC 签名密钥。

## 二、按需打包

```bash
mvn -s config/maven-settings.xml \
  -pl validation-server-distribution -am -Psofa package
java -jar validation-server-distribution/target/validation-server-distribution-1.0.0-SNAPSHOT-exec.jar \
  --spring.config.additional-location=file:/path/to/platform.yml
```

已有平台应用可添加以下依赖；Boot 通过模块 spring.factories 自动发现配置，普通 Spring 5 平台显式 @Import(SofaEvidenceServerConfiguration.class)，并具备 ValidationService 等平台基础 Bean。此入口不是业务 SDK 的依赖。

```xml
<dependency>
  <groupId>io.reconcile</groupId>
  <artifactId>validation-transport-sofa-server</artifactId>
  <version>1.0.0-SNAPSHOT</version>
</dependency>
```

## 三、启用直连监听

```yaml
validation:
  server:
    rpc:
      secrets:
        trade-source: ${RECONCILE_RPC_SECRET}
    ingress:
      sofa:
        enabled: true
        host: 127.0.0.1
        port: 12200
        alias: Reconcile.Evidence.Service
        discovery:
          mode: DIRECT
```

依赖存在不代表启用；enabled 缺省为 false。host 默认 127.0.0.1，仅允许本机连接；对外监听可设置 0.0.0.0，客户端填写实际可达地址。DIRECT 不填注册中心 type/server-address。以上是协议增量配置，保留现有数据库和管理权限配置。

## 四、注册中心模式

发行包同时选择协议和注册模块：

```bash
mvn -s config/maven-settings.xml \
  -pl validation-server-distribution -am -Psofa,registry-nacos package
```

```yaml
validation:
  server:
    rpc:
      secrets:
        trade-source: ${RECONCILE_RPC_SECRET}
    ingress:
      sofa:
        enabled: true
        host: 0.0.0.0
        port: 12200
        alias: Reconcile.Evidence.Service
        discovery:
          mode: REGISTRY
          type: NACOS
          server-address: ${NACOS_ADDRESS}
          service-name: reconcile-evidence
          namespace: default
          group: DEFAULT_GROUP
          advertise-host: ${PLATFORM_REACHABLE_HOST}
          refresh-ms: 5000
          lease-seconds: 30
```

NACOS_ADDRESS 是注册中心地址，PLATFORM_REACHABLE_HOST 是客户端可达的服务 IP/域名。advertise-port 缺省使用监听端口，通用目录支持显式覆盖转发端口；REGISTRY 要求固定监听端口。注册前校验协议组合、插件和地址，先启动监听再注册，关闭先注销再停监听；注册失败使容器启动失败。

### SOFARegistry 原生模式

额外引入 `validation-discovery-sofa`；发行包增加 `registry-sofa` profile。客户端 `report.discovery`、服务端 `validation.server.ingress.sofa.discovery` 使用以下属性：

```yaml
mode: REGISTRY
type: SOFA
server-address: ${SOFA_REGISTRY_ENDPOINT} # host:port
```

客户端不填 report.address；双方 alias/uniqueId 一致。namespace/group 保持默认；当前统一适配不接受原生 username/password/token。服务端监听与公布地址必须一致，不支持在这里隐式配置 NAT。SOFARegistry 原生集群仍需部署环境联调。

## 五、关键配置与协议差异

| 属性 | 含义 |
|---|---|
| enabled | 明确启用；修改后需重启 |
| host / port | 本机监听地址和端口；不能绑定非本机 IP |
| alias | Dubbo group / SOFA uniqueId / Tars servant；其他协议只用于注册目录过滤 |
| discovery.mode | DIRECT 或 REGISTRY，默认 DIRECT |
| discovery.advertise-host / advertise-port | 通用目录公布地址，不能是 0.0.0.0 或 :: |
| validation.server.rpc.secrets | principal 到签名密钥的映射，与 HTTP 令牌独立 |

alias 对应 uniqueId，双方必须一致。支持平台统一目录，也支持 SOFARegistry 原生发现；原生模式需额外依赖 validation-discovery-sofa。同一进程避免配置冲突的原生 registry endpoint。

自动装配入口当前为明文协议。TLS 需专门部署，不应仅把 discovery.secure 标成 true。namespace/group/alias 是路由维度，不替代租户授权。多租户凭据与资源隔离参见 [多协议与租户隔离](../docs/多协议接入与租户隔离.md)。

## 六、联调步骤

1. enabled=false 启动，确认没有本协议监听；启用后确认端口 12200 或实际配置端口可达。
2. DIRECT 使用 [客户端示例](../validation-transport-sofa/README.md) 完成一组双边上报，检查相同 caseId 和最终 MATCH。
3. REGISTRY 检查实例元数据，再用不含固定 address 的客户端发送；关闭服务，检查注销及目录刷新。
4. 验证错误密钥、未授权 side、重复 eventId、不支持的注册中心组合；错误不得作为 ACCEPTED。
5. 联查 SDK 指标、注册状态、平台对账结果和异常分析。端口连通只能证明监听存在，不能代替一次真实协议上报。

## 七、故障定位与验证范围

启动失败先检查端口占用、host、缺失协议/注册模块、凭据和不支持组合；无数据先区分协议调用错误与计划鉴权拒绝。REGISTRY 首次注册失败不自动降级为 DIRECT。

本协议有真实 socket 上报测试；通用目录与原生注册体系的实测范围见 [注册中心验证范围](../docs/注册中心与直连接入.md)。SOFARegistry/Tars Registry 的真实集群联调不由协议直连测试替代。
