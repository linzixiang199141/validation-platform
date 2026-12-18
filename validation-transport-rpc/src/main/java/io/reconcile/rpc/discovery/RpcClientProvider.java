package io.reconcile.rpc.discovery;

import io.reconcile.discovery.*;
import io.reconcile.rpc.EvidenceRpc;

/** 各 RPC 模块贡献一个客户端构造插件，避免公共模块依赖全部框架。 */
public interface RpcClientProvider {
  /** 插件协议。 */
  TransportProtocol protocol();
  /** 为发现出的单个实例创建代理；公共连接缓存持有其生命周期。 */
  EvidenceRpc direct(ServiceInstance instance, int timeoutMs) throws Exception;
  /** 构建已验证的显式直连客户端。 */
  EvidenceRpc direct(RpcClientOptions options) throws Exception;
  /** 原生 SOFA/Tars 注册发现；其他协议默认不允许。 */
  default EvidenceRpc nativeRegistry(RpcClientOptions o) throws Exception {
    throw new IllegalArgumentException("No native registry adapter for " + protocol());
  }
}
