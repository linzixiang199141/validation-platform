# RPC 平台公共入口接入

模块：`validation-transport-rpc-server`。为六种协议复用签名校验、身份授权和 ValidationService 接收逻辑，本身不打开任何协议端口。

[返回分模块接入导航](../docs/分模块接入导航.md) · [客户端公共契约](../validation-transport-rpc/README.md)

## 一、谁引入

平台选择 validation-transport-dubbo-server / grpc-server / thrift-server / sofa-server / brpc-server / tars-server，其中已传递引入本模块。业务应用只依赖对应客户端。多个协议共用一个 platformEvidenceRpc Bean，避免复制鉴权和持久化逻辑。

## 二、配置认证身份

```yaml
validation:
  server:
    rpc:
      secrets:
        trade-source: ${RECONCILE_SOURCE_RPC_SECRET}
        trade-target: ${RECONCILE_TARGET_RPC_SECRET}
```

密钥至少 16 字符，与客户端 RpcEvidenceTransport 的 principal/secret 对应。它与 HTTP token、注册中心账号分别配置。计划 sources 必须允许相应身份和数据侧。

## 三、处理流程

```mermaid
sequenceDiagram
    participant C as RPC客户端
    participant S as 协议Server
    participant A as AuthenticatedEvidenceEndpoint
    participant V as ValidationService
    C->>S: submit 已签名信封
    S->>A: 交给统一EvidenceRpc
    A->>A: 签名校验与可信principal
    A->>V: 租户授权后提交固定事件
    V->>V: 计划校验、幂等、持久化、调度登记
    V-->>C: RpcReply 包含Receipt或拒绝状态
```

多租户启用后按 TenantRegistry 校验 tenantId 提示、appId 归属和并发配额，再在租户作用域调用服务。协议别名、注册 namespace/group 都不代替认证授权。

## 四、Spring 装配

各协议服务端配置自动 @Import(RpcEndpointConfiguration.class)。普通 Spring 平台可显式导入，但必须已装配 ValidationService；提供定制 EvidenceRpc Bean 会替代默认入口，必须保留等价验签与授权，不能绕过平台身份边界。

## 五、回执与验收

RpcReply.code=200 且 receipt 完整才视为成功；客户端把平台拒绝映射为 ProtocolException。业务校验失败的 DIFF 是后续对账结论，不是 RPC 传输失败。

分别通过启用的协议进行正常上报、错误密钥、未授权 side、重复事件和数据冲突验证。具体启动命令、端口与注册参数进入 [对应服务端模块](../docs/分模块接入导航.md) 查看。
