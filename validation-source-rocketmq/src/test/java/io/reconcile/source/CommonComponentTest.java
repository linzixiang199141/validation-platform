package io.reconcile.source;

import static org.junit.Assert.*;

import io.reconcile.api.model.Models.*;
import io.reconcile.sdk.capture.*;
import io.reconcile.sdk.client.ReconcileClient;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Test;

/** 公共组件采集保证真实执行一次且不改变成功值或业务异常。 */
public class CommonComponentTest {
  @Test
  public void preserveBusinessSemanticsAndIsolateProjection() throws Exception {
    CaptureBinding b = new CaptureBinding();
    b.bindingId = "limit";
    b.appId = "trade";
    b.sceneId = "limit";
    b.planId = "plan";
    b.side = "CANDIDATE";
    b.correlationMode = CaptureBinding.CorrelationMode.RULE;
    b.keyPaths.put("operation", "/args/0/id");
    DeliveryOptions options = new DeliveryOptions();
    options.deliveryMode = DeliveryOptions.DeliveryMode.SYNC;
    List<EvidenceEvent> sent = new ArrayList<>();
    AtomicInteger called = new AtomicInteger();
    try (ReconcileClient c =
        ReconcileClient.create(
            Collections.singletonList(b),
            e -> {
              sent.add(e);
              return new Receipt("case", "ACCEPTED");
            },
            options)) {
      Map<String, Object> result = Collections.singletonMap("pass", true);
      assertSame(
          result,
          c.observe(
              "limit",
              () -> {
                called.incrementAndGet();
                return result;
              },
              r ->
                  new ReconcileClient.Observation(
                      new Object[] {Collections.singletonMap("id", "r1")},
                      r,
                      Collections.emptyMap())));
      assertEquals(1, called.get());
      assertEquals(1, sent.size());
      assertSame(
          result,
          c.observe(
              "limit",
              () -> result,
              r -> {
                throw new IllegalArgumentException("projection");
              }));
      assertEquals(1, c.metrics().captureFailed.get());
      Exception boom = new Exception("business");
      try {
        c.observe(
            "limit",
            () -> {
              throw boom;
            },
            r -> {
              fail("must not project");
              return null;
            });
        fail();
      } catch (Exception caught) {
        assertSame(boom, caught);
      }
    }
  }
}
