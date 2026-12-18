package io.reconcile.worker.transport;

import io.reconcile.api.model.Models.*;

/** 可选远程执行器的结果回报接口，平台内置规则直接保存结果无需使用。 */
@FunctionalInterface
public interface ReportTransport {
  /** 发送固定协议对象并返回确认；网络失败抛出异常，重试不得更改事件/任务标识。 */
  Receipt send(ValidationReport report) throws Exception;
}
