package io.reconcile.api.transport;

import io.reconcile.api.model.Models.*;

/** 采集事件发送接口。允许 ROCKETMQ、HTTP、HTTP 适配，重试必须保留事件标识。 */
@FunctionalInterface
public interface EvidenceTransport {
  /** 发送固定协议对象并返回确认；网络失败抛出异常，重试不得更改事件/任务标识。 */
  Receipt send(EvidenceEvent event) throws Exception;
}
