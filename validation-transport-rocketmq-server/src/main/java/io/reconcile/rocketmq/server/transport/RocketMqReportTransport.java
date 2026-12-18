package io.reconcile.rocketmq.server.transport;

import io.reconcile.api.model.Models.*;
import io.reconcile.rocketmq.producer.RocketMqSender;
import io.reconcile.worker.transport.ReportTransport;

/** 可选远程执行器的 ROCKETMQ 报告通道，结果仍由平台校验和汇总。 */
public final class RocketMqReportTransport implements ReportTransport {
  /** 带签名的 ROCKETMQ 发送封装，固定认证身份和密钥。 */
  private final RocketMqSender sender;
  /** 部署配置指定的 Topic；可为不同接入方配置独立通道。 */
  private final String topic;

  /** 构造RocketMqReportTransport，固定所需依赖和运行参数；可选远程执行器的 ROCKETMQ 报告通道，结果仍由平台校验和汇总。 */
  public RocketMqReportTransport(RocketMqSender sender, String topic) {
    this.sender = sender;
    this.topic = topic;
  }

  /** 发送固定协议对象并返回确认；网络失败抛出异常，重试不得更改事件/任务标识。 */
  public Receipt send(ValidationReport report) throws Exception {
    sender.send(topic, report.taskId, report);
    return new Receipt(report.taskId, "BROKER_ACCEPTED");
  }
}
