package io.reconcile;

import static org.junit.Assert.*;

import io.reconcile.api.model.Models.EvidenceEvent;
import io.reconcile.sdk.capture.CaptureBinding;
import io.reconcile.sdk.capture.Collector;
import io.reconcile.sdk.context.ContextCarrier;
import io.reconcile.sdk.context.ContextPropagation;
import io.reconcile.sdk.context.ContextTransportAdapter;
import io.reconcile.sdk.context.CorrelationScope;
import io.reconcile.sdk.context.PropagationOptions;
import io.reconcile.sdk.key.RuleKeyResolver;
import java.util.*;
import org.junit.Test;

/** 可配置透传的行为契约：默认关闭、能力检查、跨边关联和线程作用域隔离。 */
public class ContextPropagationTest {
  /** 创建限额限次的显式通道配置。 */
  private PropagationOptions options() {
    PropagationOptions o = new PropagationOptions();
    PropagationOptions.Channel c = new PropagationOptions.Channel();
    c.mode = PropagationOptions.Mode.EXPLICIT;
    c.scenes.add("LIMIT_CHECK");
    o.channels.put("limit-rpc", c);
    return o;
  }
  /** 无真实中间件客户端的纯 SDK 收发入口。 */
  private ContextPropagation explicit() {
    return new ContextPropagation(options(), Collections.<ContextTransportAdapter>emptyList());
  }
  /** 同一场景中每个数据侧的采集器。 */
  private Collector collector(String side, CaptureBinding.CorrelationMode mode) {
    CaptureBinding b = new CaptureBinding();
    b.bindingId = "limit";
    b.appId = "trade-source";
    b.sceneId = "LIMIT_CHECK";
    b.planId = "plan";
    b.side = side;
    b.correlationMode = mode;
    b.keyPaths.put("operation", "/args/0/requestId");
    return new Collector(Collections.singletonList(b), new RuleKeyResolver(), null);
  }
  /** 默认不读写附件，入站期间清除工作线程旧上下文，结束后恢复。 */
  @Test
  public void unconfiguredChannelDoesNotReadOrWrite() {
    ContextPropagation p =
        new ContextPropagation(
            new PropagationOptions(), Collections.<ContextTransportAdapter>emptyList());
    Map<String, String> headers = new HashMap<>();
    headers.put("business", "keep");
    try (CorrelationScope outer = CorrelationScope.open("LIMIT_CHECK")) {
      String before = CorrelationScope.current().reconcileKey;
      assertFalse(p.inject("limit-rpc", headers));
      try (CorrelationScope received = p.restore("limit-rpc", new Object())) {
        assertNull(CorrelationScope.current());
      }
      assertEquals(before, CorrelationScope.current().reconcileKey);
    }
    assertEquals(Collections.singletonMap("business", "keep"), headers);
    assertEquals(2, p.unconfigured.skipped.get());
  }
  /** 双侧使用真实 Collector，从不同请求线程的等价作用域获得相同关联键。 */
  @Test
  public void explicitCarrierPairsTwoSidesAndKeepsBusinessHeaders() {
    ContextPropagation p = explicit();
    Map<String, String> headers = new HashMap<>();
    headers.put("business", "keep");
    EvidenceEvent left;
    try (CorrelationScope root = CorrelationScope.open("LIMIT_CHECK")) {
      left =
          collector("SOURCE", CaptureBinding.CorrelationMode.CONTEXT)
              .prepare("limit", new Object[0], true, Collections.emptyMap(), null, "source-event");
      assertTrue(p.inject("limit-rpc", headers));
    }
    for (int attempt = 0; attempt < 2; attempt++) {
      try (CorrelationScope received = p.restore("limit-rpc", headers)) {
        EvidenceEvent right =
            collector("TARGET", CaptureBinding.CorrelationMode.CONTEXT)
                .prepare(
                    "limit", new Object[0], true, Collections.emptyMap(), null, "target-event");
        assertEquals(left.matchKey, right.matchKey);
        assertNotEquals(left.side, right.side);
      }
      assertNull(CorrelationScope.current());
    }
    assertEquals("keep", headers.get("business"));
    assertEquals(2, p.status("limit-rpc").metrics.restored.get());
  }
  /** 缺失、部分附件或不允许的场景均不生成随机关联键。 */
  @Test
  public void missingAndInvalidContextAreIsolated() {
    ContextPropagation p = explicit();
    Map<String, String> headers = new HashMap<>();
    try (CorrelationScope r = p.restore("limit-rpc", headers)) {
      assertNull(CorrelationScope.current());
    }
    headers.put(ContextCarrier.SCENE, "LIMIT_CHECK");
    try (CorrelationScope r = p.restore("limit-rpc", headers)) {
      assertNull(CorrelationScope.current());
    }
    headers.put(ContextCarrier.KEY, "same-operation");
    headers.put(ContextCarrier.SCENE, "OTHER");
    try (CorrelationScope r = p.restore("limit-rpc", headers)) {
      assertNull(CorrelationScope.current());
    }
    assertEquals(1, p.status("limit-rpc").metrics.missing.get());
    assertEquals(2, p.status("limit-rpc").metrics.failed.get());
  }
  /** 场景不匹配或没有当前作用域时，主动移除载体残留的两个专用键。 */
  @Test
  public void outboundClearsStaleContext() {
    ContextPropagation p = explicit();
    Map<String, String> h = new HashMap<>();
    h.put(ContextCarrier.KEY, "stale");
    h.put(ContextCarrier.SCENE, "LIMIT_CHECK");
    assertFalse(p.inject("limit-rpc", h));
    assertTrue(h.isEmpty());
    try (CorrelationScope root = CorrelationScope.open("OTHER")) {
      assertFalse(p.inject("limit-rpc", h));
    }
    assertTrue(h.isEmpty());
    try (CorrelationScope root = CorrelationScope.open("LIMIT_CHECK")) {
      assertFalse(p.inject("limit-rpc", Collections.unmodifiableMap(h)));
    }
    assertEquals(2, p.status("limit-rpc").metrics.failed.get());
  }
  /** 适配器缺失可禁用通道，也可通过配置拒绝启动。 */
  @Test
  public void missingAdapterUsesConfiguredStartupPolicy() {
    PropagationOptions o = options();
    PropagationOptions.Channel c = o.channels.get("limit-rpc");
    c.mode = PropagationOptions.Mode.MIDDLEWARE;
    c.adapterId = "test";
    ContextPropagation p =
        new ContextPropagation(o, Collections.<ContextTransportAdapter>emptyList());
    assertEquals("UNSUPPORTED", p.status("limit-rpc").state);
    assertEquals(1, p.status("limit-rpc").metrics.unsupported.get());
    c.unsupportedPolicy = PropagationOptions.UnsupportedPolicy.FAIL_STARTUP;
    try {
      new ContextPropagation(o, Collections.<ContextTransportAdapter>emptyList());
      fail();
    } catch (IllegalStateException expected) {
      assertTrue(expected.getMessage().contains("limit-rpc"));
    }
  }
  /** 模拟不同客户端能力与方法缺失；不冒充真实 HTTP/ROCKETMQ 实现。 */
  private static class Adapter implements ContextTransportAdapter {
    /** 当前运行时是否可写附件。 */
    boolean writable;
    /** 模拟运行时客户端链接失败。 */
    boolean broken;
    /** 固定适配器名称。 */
    public String id() {
      return "test";
    }
    /** 仅模拟探测结果。 */
    public Capability probe() {
      return new Capability("test-client", writable, true, "test");
    }
    /** 测试消息属性读取。 */
    @SuppressWarnings("unchecked")
    public Map<String, String> read(Object carrier) {
      if (broken) throw new NoSuchMethodError();
      return (Map<String, String>) carrier;
    }
    /** 测试消息属性写入，不访问网络。 */
    @SuppressWarnings("unchecked")
    public void write(Object carrier, Map<String, String> c) {
      if (broken) throw new NoSuchMethodError();
      Map<String, String> target = (Map<String, String>) carrier;
      target.remove(ContextCarrier.KEY);
      target.remove(ContextCarrier.SCENE);
      target.putAll(c);
    }
  }
  /** 只接收的客户端可配置 extract；运行时链接错误记录后不抛给业务。 */
  @Test
  public void capabilitiesRespectDirectionsAndRuntimeFailureIsContained() {
    PropagationOptions o = options();
    PropagationOptions.Channel c = o.channels.get("limit-rpc");
    c.mode = PropagationOptions.Mode.MIDDLEWARE;
    c.adapterId = "test";
    Adapter adapter = new Adapter();
    ContextPropagation unsupported =
        new ContextPropagation(o, Collections.<ContextTransportAdapter>singletonList(adapter));
    assertEquals("UNSUPPORTED", unsupported.status("limit-rpc").state);
    c.inject = false;
    ContextPropagation p =
        new ContextPropagation(o, Collections.<ContextTransportAdapter>singletonList(adapter));
    assertEquals("ENABLED", p.status("limit-rpc").state);
    assertFalse(p.inject("limit-rpc", new HashMap<String, String>()));
    adapter.broken = true;
    try (CorrelationScope r = p.restore("limit-rpc", new HashMap<String, String>())) {
      assertNull(CorrelationScope.current());
    }
    assertEquals(1, p.status("limit-rpc").metrics.failed.get());
  }
  /** 配置开启必须明确允许的场景，避免误传所有业务上下文。 */
  @Test
  public void enabledChannelRequiresSceneAllowList() {
    PropagationOptions o = options();
    o.channels.get("limit-rpc").scenes.clear();
    try {
      new ContextPropagation(o, Collections.<ContextTransportAdapter>emptyList());
      fail();
    } catch (IllegalArgumentException expected) {
      assertNotNull(expected.getMessage());
    }
  }
  /** RULE 采集不依赖中间件附件，通道关闭仍能稳定关联。 */
  @Test
  public void ruleAssociationWorksWithNoContextTransport() {
    Map<String, String> args = Collections.singletonMap("requestId", "limit-op-1");
    EvidenceEvent a =
        collector("SOURCE", CaptureBinding.CorrelationMode.RULE)
            .prepare("limit", new Object[] {args}, true, Collections.emptyMap(), null, "a");
    EvidenceEvent b =
        collector("TARGET", CaptureBinding.CorrelationMode.RULE)
            .prepare("limit", new Object[] {args}, false, Collections.emptyMap(), null, "b");
    assertEquals(a.matchKey, b.matchKey);
    assertNull(CorrelationScope.current());
  }
}
