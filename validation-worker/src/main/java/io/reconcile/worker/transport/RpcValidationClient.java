package io.reconcile.worker.transport;

import io.reconcile.api.http.HttpJsonClient;
import io.reconcile.api.model.Models.*;
import io.reconcile.api.transport.ValidationGateway;

/** 平台 HTTP 协议客户端，可用于远程执行器或测试；HTTP 可复用 ValidationGateway 契约。 */
public final class RpcValidationClient implements ValidationGateway, ReportTransport {
  /** 配置好认证和超时的 HTTP 客户端，模拟或适配 RPC 调用。 */
  private final HttpJsonClient http;

  /** 构造RpcValidationClient，固定所需依赖和运行参数；平台 HTTP 协议客户端，可用于远程执行器或测试；HTTP 可复用 ValidationGateway 契约。 */
  public RpcValidationClient(String address, String token, int timeoutMs) {
    http = new HttpJsonClient(address, token, timeoutMs);
  }

  /** 使用已配置的客户端调用远程校验入口，携带固定任务并接收报告。 */
  private <T> T call(String path, Object body, Class<T> type) {
    try {
      return http.post(path, body, type);
    } catch (java.io.IOException e) {
      throw new IllegalStateException("RPC failed", e);
    }
  }

  /** 接收单侧固定结果，在事务内执行去重、归组、权限校验和任务登记。 */
  public Receipt submitEvidence(EvidenceEvent event) {
    return call("/evidence", event, Receipt.class);
  }

  /** 验证执行者、任务摘要和规则覆盖；幂等保存完整回报后汇总实例状态。 */
  public Receipt reportValidation(ValidationReport report) {
    return call("/reports", report, Receipt.class);
  }

  /** 发送固定协议对象并返回确认；网络失败抛出异常，重试不得更改事件/任务标识。 */
  public Receipt send(ValidationReport report) {
    return reportValidation(report);
  }

  /** 鉴权后读取实例快照，禁止跨应用未授权查询。 */
  public CaseView queryCase(String id) {
    return call("/cases", new Receipt(id, "QUERY"), CaseView.class);
  }
}
