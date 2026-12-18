package io.reconcile.sdk.capture;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.reconcile.api.model.Models.*;
import io.reconcile.api.support.Json;
import io.reconcile.sdk.context.CorrelationContext;
import io.reconcile.sdk.context.CorrelationScope;
import io.reconcile.sdk.key.ReconcileKeyResolver;
import java.util.*;

/** 通用采集入口；AOP、消息监听、现有查询接口、批量任务都可复用，不执行任何比对规则。 */
public final class Collector {
  /** 创建时复制的绑定配置，不受外部 Map 后续修改影响。 */
  private final Map<String, CaptureBinding> bindings = new HashMap<String, CaptureBinding>();
  /** 负责复杂关联规则，默认实现仅执行 JSON Pointer 提取。 */
  private final ReconcileKeyResolver resolver;
  /** 有界异步上报器，不依赖业务数据库。 */
  private final AsyncEvidencePublisher publisher;
  /** 采集根的有界序列化器；preview 只做 prepare 时允许无发送器。 */
  private final BoundedSnapshot snapshots;
  /** 采样、快照失败等统计与发送器共用；仅 prepare 模式使用本地指标。 */
  private final DeliveryMetrics metrics;
  /** 固定绑定配置并校验必要标识，错误配置在启动时暴露。 */
  public Collector(
      List<CaptureBinding> bindings,
      ReconcileKeyResolver resolver,
      AsyncEvidencePublisher publisher) {
    this.resolver = resolver;
    this.publisher = publisher;
    this.metrics = publisher == null ? new DeliveryMetrics() : publisher.metrics;
    this.snapshots =
        new BoundedSnapshot(publisher == null ? new DeliveryOptions() : publisher.options());
    for (CaptureBinding b : bindings) {
      Json.id(b.bindingId);
      Json.id(b.appId);
      Json.id(b.sceneId);
      Json.id(b.planId);
      Json.id(b.side);
      Json.id(b.runId);
      Json.id(b.stage);
      if (b.sampleRate < 0
          || b.sampleRate > 1
          || Double.isNaN(b.sampleRate)
          || b.correlationMode == null) throw new IllegalArgumentException("Invalid sampling/mode");
      if (this.bindings.put(b.bindingId, Json.copy(b, CaptureBinding.class)) != null)
        throw new IllegalArgumentException("Duplicate binding");
    }
  }
  /** 构造独立快照供 AOP 在事务提交后发送；调用者负责处理提取异常。 */
  public EvidenceEvent prepare(
      String bindingId,
      Object[] args,
      Object result,
      Object context,
      Throwable error,
      String eventId) {
    CaptureBinding b = bindings.get(bindingId);
    if (b == null) throw new IllegalArgumentException("Unknown binding: " + bindingId);
    if (b.sampleRate == 0) return unsampled();
    ObjectNode root = null;
    String key;
    if (b.correlationMode == CaptureBinding.CorrelationMode.CONTEXT) {
      CorrelationContext c = CorrelationScope.current();
      if (c == null || !b.sceneId.equals(c.sceneId))
        throw new IllegalStateException("Missing correlation scope: " + b.sceneId);
      key = c.reconcileKey;
    } else {
      root = snapshotRoot(args, result, context);
      key = resolver.resolve(Json.copy(b, CaptureBinding.class), root);
    }
    if (key == null || key.isEmpty() || key.length() > 512)
      throw new IllegalArgumentException("Invalid reconcile key");
    long bucket =
        Long.parseLong(Json.digest(Arrays.asList(b.appId, b.sceneId, key)).substring(0, 8), 16);
    if (bucket / 4294967296.0 >= b.sampleRate) return unsampled();
    if (root == null) root = snapshotRoot(args, result, context);
    EvidenceEvent event = new EvidenceEvent();
    event.eventId = eventId == null ? UUID.randomUUID().toString() : eventId;
    event.appId = b.appId;
    event.tenantId = b.tenantId;
    event.sceneId = b.sceneId;
    event.planId = b.planId;
    event.runId = b.runId;
    event.matchKey = key;
    event.side = b.side;
    event.stage = b.stage;
    JsonNode payload = root.at(b.resultPath), evidence = root.at(b.contextPath);
    if (payload.isMissingNode() || evidence.isMissingNode())
      throw new IllegalArgumentException("Capture path missing");
    event.result = payload.deepCopy();
    event.evidence = evidence.deepCopy();
    event.input = com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.objectNode();
    event.executionError = error == null ? null : error.getClass().getName();
    if (b.observedAtPath == null) event.observedAt = System.currentTimeMillis();
    else {
      JsonNode observed = root.at(b.observedAtPath);
      if (!observed.isIntegralNumber() || !observed.canConvertToLong() || observed.longValue() <= 0)
        throw new IllegalArgumentException("Stable observedAt timestamp required");
      event.observedAt = observed.longValue();
    }
    return event;
  }
  /** 固定采集根；保留自定义关联解析器读取任意 args/result/context 字段的兼容能力。 */
  private ObjectNode snapshotRoot(Object[] args, Object result, Object context) {
    Map<String, Object> root = new LinkedHashMap<String, Object>();
    root.put("args", args);
    root.put("result", result);
    root.put("context", context);
    try {
      return snapshots.copy(root, ObjectNode.class);
    } catch (BoundedSnapshot.SnapshotLimitException error) {
      metrics.snapshotRejected.incrementAndGet();
      throw error;
    }
  }
  /** 未采样不是采集故障；CONTEXT 模式在序列化业务对象之前完成采样。 */
  private EvidenceEvent unsampled() {
    metrics.sampledOut.incrementAndGet();
    return null;
  }
  /** 投递已经固定的事件；null 表示未采样，不构造虚假结果。 */
  public boolean publish(EvidenceEvent event) {
    return event == null || publisher.publish(event);
  }
  /** 显式、消息、查询结果接入；消息重投时传原始稳定 eventId；false 表示采集或投递失败；异步接收不等于平台落库。 */
  public boolean capture(
      String binding,
      Object[] args,
      Object result,
      Object context,
      Throwable error,
      String eventId) {
    try {
      return publish(prepare(binding, args, result, context, error, eventId));
    } catch (RuntimeException e) {
      recordFailure();
      return false;
    }
  }
  /** 供切面记录非业务采集异常，不输出敏感入参。 */
  public void recordFailure() {
    metrics.captureFailed.incrementAndGet();
  }
}
