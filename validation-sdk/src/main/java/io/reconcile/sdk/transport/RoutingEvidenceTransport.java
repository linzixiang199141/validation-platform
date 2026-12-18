package io.reconcile.sdk.transport;

import io.reconcile.api.exception.ProtocolException;
import io.reconcile.api.model.Models.*;
import io.reconcile.api.transport.EvidenceTransport;
import java.util.*;

/** 按计划所属 appId 路由到预配置上报通道；可绑定不同 HTTP 别名代理或 ROCKETMQ Topic。 */
public final class RoutingEvidenceTransport implements EvidenceTransport {
  /** 由应用配置的可信路由表，不接受事件传入任意 URL/Topic。 */
  private final Map<String, EvidenceTransport> routes;
  /** 固定每个接入方通道，缺省不跨租户回退。 */
  public RoutingEvidenceTransport(Map<String, EvidenceTransport> routes) {
    this.routes = new HashMap<String, EvidenceTransport>(routes);
  }
  /** 找到预配置通道再发送；未知租户失败，不进入共享通道造成权限混用。 */
  public Receipt send(EvidenceEvent event) throws Exception {
    EvidenceTransport transport = routes.get(event.appId);
    if (transport == null) throw new ProtocolException(422, "No transport route for application");
    return transport.send(event);
  }
}
