package io.reconcile.examples;

import io.reconcile.sdk.capture.Collector;
import java.util.*;

/** 非 AOP 接入示例：复用已有消息或查询结果，经同一个 Collector 上报。字段映射在绑定配置中。 */
public final class BusinessIngressExamples {
  /** 由普通 Spring 或 Boot 注入的纯采集 SDK。 */
  private final Collector collector;
  /** 注入 Collector，不需要业务数据库访问权限。 */
  public BusinessIngressExamples(Collector collector) {
    this.collector = collector;
  }
  /** 现有 ROCKETMQ 消费端采集：消息重投复用 brokerEventId，绑定 observedAtPath 必须读取消息原始时间；false 要记录/重试，不能无条件 ACK。 */
  public boolean onExistingMessage(String binding, String brokerEventId, Object message) {
    return collector.capture(
        binding, new Object[] {message}, message, Collections.emptyMap(), null, brokerEventId);
  }
  /** 现有查询接口或离线批次回填：调用方负责取数、游标和稳定事件键/观测时间；SDK 不扫业务库。 */
  public boolean onQueryRecord(String binding, String snapshotEventId, Object record) {
    return collector.capture(
        binding, new Object[] {record}, record, Collections.emptyMap(), null, snapshotEventId);
  }
}
