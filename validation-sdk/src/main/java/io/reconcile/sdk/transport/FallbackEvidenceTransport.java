package io.reconcile.sdk.transport;

import io.reconcile.api.exception.ProtocolException;
import io.reconcile.api.model.Models.*;
import io.reconcile.api.support.Json;
import io.reconcile.api.transport.EvidenceTransport;
import io.reconcile.sdk.capture.DeliveryMetrics;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

/** 主通道故障后走备用 RPC，冷却后仅允许一个探测请求；两条通道复用相同事件。 */
public final class FallbackEvidenceTransport implements EvidenceTransport {
  /** 优先通道，通常为 ROCKETMQ。 */
  private final EvidenceTransport primary;
  /** 备用通道，通常为使用方配置好的 HTTP 代理。 */
  private final EvidenceTransport fallback;
  /** 熔断冷却时长，毫秒。 */
  private final long cooldownMs;
  /** 主通道下一次允许探测的时间，0 表示闭合。 */
  private final AtomicLong openUntil = new AtomicLong();
  /** 半开阶段最多一个探测请求。 */
  private final AtomicBoolean probing = new AtomicBoolean();
  /** 降级可观测计数。 */
  private final DeliveryMetrics metrics;
  /** 配置主备发送通道，两者均须设置连接/调用超时。 */
  public FallbackEvidenceTransport(
      EvidenceTransport primary,
      EvidenceTransport fallback,
      long cooldownMs,
      DeliveryMetrics metrics) {
    if (cooldownMs < 1) throw new IllegalArgumentException("cooldown required");
    this.primary = primary;
    this.fallback = fallback;
    this.cooldownMs = cooldownMs;
    this.metrics = metrics;
  }
  /** 失败降级保留 eventId；主通道是否已接收不确定时由平台去重消除重复。 */
  public Receipt send(EvidenceEvent event) throws Exception {
    long open = openUntil.get();
    boolean probe =
        open != 0 && System.currentTimeMillis() >= open && probing.compareAndSet(false, true);
    if (open == 0 || probe) {
      try {
        Receipt r = primary.send(Json.copy(event, EvidenceEvent.class));
        if (r == null
            || !("ACCEPTED".equals(r.status)
                || "DUPLICATE".equals(r.status)
                || "BROKER_ACCEPTED".equals(r.status)))
          throw new IllegalStateException("Missing/invalid receipt");
        openUntil.set(0);
        return r;
      } catch (Exception e) {
        if (e instanceof ProtocolException
            && ((ProtocolException) e).status < 500
            && ((ProtocolException) e).status != 429) throw e;
        openUntil.set(System.currentTimeMillis() + cooldownMs);
      } finally {
        if (probe) probing.set(false);
      }
    }
    metrics.fallback.incrementAndGet();
    return fallback.send(Json.copy(event, EvidenceEvent.class));
  }
}
