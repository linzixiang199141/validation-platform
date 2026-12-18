package io.reconcile.source.config;

import io.reconcile.api.support.Json;
import io.reconcile.sdk.capture.CaptureBinding;
import java.util.*;

/** 独立业务消息/CDC 采集配置。身份固定在部署凭据，消息正文不能选择租户或目标平台。 */
public class SourceOptions {
  /** 支持原业务 JSON 消息及 Debezium MySQL 行变更；不支持任意脚本。 */
  public enum Format {
    MESSAGE,
    DEBEZIUM_MYSQL
  }
  /** 源数据格式。 */
  public Format format = Format.MESSAGE;
  /** 稳定源命名空间，区别不同业务事件源/数据库集群；不能每次启动变化。 */
  public String sourceNamespace;
  /** 精确订阅的源 Topic；一个实例只读取一个 Topic，避免跨租户混用凭据。 */
  public String topic;
  /** 独立消费组，不能复用业务已有消费组。 */
  public String consumerGroup;
  /** 最大单条原始报文字节数，默认 1MiB；超限重试并最终进入 Broker 死信流程。 */
  public int maxMessageBytes = 1024 * 1024;
  /** 并发消费线程数，作为单源流量隔离边界。 */
  public int consumerThreads = 2;
  /** Broker 最大重投次数，超限由 RocketMQ 进入死信队列，需运维处理。 */
  public int maxReconsumeTimes = 16;
  /** MESSAGE 从原文提取稳定生产者事件 ID；CDC 可选，快照 r 必须显式提供。 */
  public String eventIdPath;
  /** MESSAGE 从原文提取原始毫秒时间；CDC 固定读取 source.ts_ms。 */
  public String timestampPath;
  /** Debezium 精确数据库白名单；其他表/库只计数后跳过。 */
  public String database;
  /** Debezium 精确表白名单，不做正则动态选择租户。 */
  public String table;
  /** CDC 允许的操作。默认 c/u；d 和 r 必须明确开启并配置匹配业务计划。 */
  public Set<String> operations = new LinkedHashSet<String>(Arrays.asList("c", "u"));
  /** 平台下载的标准采集绑定；result/keyPaths/contextPath 的语义与 SDK 一致。 */
  public CaptureBinding binding;

  /** 启动前拒绝缺少稳定身份、模糊采样或不兼容阶段的配置。 */
  public void validate() {
    Json.id(sourceNamespace);
    Json.id(topic);
    Json.id(consumerGroup);
    Json.require(format != null && binding != null, "Source format and binding required");
    Json.require(maxMessageBytes > 0 && maxMessageBytes <= 1024 * 1024, "Invalid message limit");
    Json.require(
        consumerThreads > 0
            && consumerThreads <= 64
            && maxReconsumeTimes >= 0
            && maxReconsumeTimes <= 100,
        "Invalid consumer limits");
    Json.require(
        binding.correlationMode == CaptureBinding.CorrelationMode.RULE,
        "External source requires RULE correlation");
    Json.require(!binding.keyPaths.isEmpty(), "Source business key mapping required");
    for (String path : binding.keyPaths.values()) pointer(path);
    pointer(binding.resultPath);
    pointer(binding.contextPath);
    if (format == Format.MESSAGE) {
      pointer(eventIdPath);
      pointer(timestampPath);
    } else {
      Json.require(
          database != null && !database.isEmpty() && table != null && !table.isEmpty(),
          "CDC database/table required");
      Json.require("COMMITTED".equals(binding.stage), "CDC requires COMMITTED stage");
      Json.require(
          operations != null
              && !operations.isEmpty()
              && Arrays.asList("c", "u", "d", "r").containsAll(operations),
          "Invalid CDC operations");
      if (eventIdPath != null) pointer(eventIdPath);
      Json.require(
          !operations.contains("r") || eventIdPath != null,
          "Snapshot requires explicit stable event ID including snapshot run and row identity");
    }
    Json.require(
        binding.observedAtPath == null || "/context/observedAt".equals(binding.observedAtPath),
        "Source owns original observedAt mapping");
  }

  /** JSON Pointer 只做字段选择，不运行代码。空串代表根节点。 */
  private static void pointer(String path) {
    Json.require(
        path != null && (path.isEmpty() || path.startsWith("/")) && !path.matches(".*~([^01]|$).*"),
        "Invalid JSON Pointer");
  }
}
