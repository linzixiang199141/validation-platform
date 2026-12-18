package io.reconcile.worker.transport;

import io.reconcile.api.exception.ProtocolException;
import io.reconcile.api.model.Models.*;
import io.reconcile.api.support.Json;
import java.util.Objects;

/**
 * 可选远程执行器的直接报告客户端，不创建本地消息表，不登记待发记录，也不启动扫表线程。 一次调用对应一次传输；失败向任务入口传播，由平台派发重试或 ROCKETMQ 重投驱动再次回报。
 * 普通业务采集使用 validation-sdk，不需要引入此类或远程执行器。
 */
public final class ValidationReportClient {
  /** 已配置认证与网络超时的报告通道，可为 RPC 或 ROCKETMQ；确认前不能声明回报成功。 */
  private final ReportTransport transport;

  /**
   * 创建无数据库依赖的报告客户端。
   *
   * @param transport 实际发送通道；由部署侧设置有限超时，不能为空
   */
  public ValidationReportClient(ReportTransport transport) {
    this.transport = Objects.requireNonNull(transport, "transport");
  }

  /**
   * 复制并发送完整报告，返回通道实际确认，不生成本地保存回执。
   *
   * @param report 已完成任务的完整报告；重复上报必须保持任务编号和报告内容一致
   * @return 平台接受、重复、过期或 Broker 接收回执；Broker 接收不等于平台已经落库
   * @throws ProtocolException 通道失败或回执不合法时返回可重试的 503；平台协议拒绝原样传播
   */
  public Receipt report(ValidationReport report) {
    Objects.requireNonNull(report, "report");
    Json.id(report.taskId);
    Json.require(report.checks != null && !report.checks.isEmpty(), "Empty report");
    ValidationReport snapshot = Json.copy(report, ValidationReport.class);
    try {
      Receipt receipt = transport.send(snapshot);
      if (receipt == null
          || !report.taskId.equals(receipt.id)
          || !("ACCEPTED".equals(receipt.status)
              || "DUPLICATE".equals(receipt.status)
              || "STALE".equals(receipt.status)
              || "BROKER_ACCEPTED".equals(receipt.status))) {
        throw new ProtocolException(503, "Report acknowledgement required");
      }
      return receipt;
    } catch (ProtocolException error) {
      throw error;
    } catch (Exception error) {
      if (error instanceof InterruptedException) Thread.currentThread().interrupt();
      throw new ProtocolException(503, "Report transport unavailable; retry task delivery");
    }
  }
}
