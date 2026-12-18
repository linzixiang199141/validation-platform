package io.reconcile;

import static org.junit.Assert.*;

import io.reconcile.api.model.Models.*;
import io.reconcile.examples.PlatformRulesExample;
import io.reconcile.sdk.capture.CaptureBinding;
import io.reconcile.server.schedule.PlatformWorker;
import io.reconcile.source.config.SourceOptions;
import io.reconcile.source.mapping.SourceProcessor;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.junit.Test;

/** 业务源映射接真实 H2/MyBatis 平台与规则执行器，不启动或修改本地 MySQL。 */
public class SourcePlatformTest {
  /** 两侧字段路径可以不同，只要归一到同一业务键。 */
  private SourceOptions options(boolean cdc) {
    SourceOptions o = new SourceOptions();
    o.sourceNamespace = cdc ? "limit-db" : "limit-mq";
    o.topic = "limit-events";
    o.consumerGroup = cdc ? "limit-db-reconcile" : "limit-mq-reconcile";
    o.binding = PlatformRulesExample.binding(cdc ? "CANDIDATE" : "BASELINE");
    o.binding.stage = "COMMITTED";
    o.binding.correlationMode = CaptureBinding.CorrelationMode.RULE;
    o.binding.keyPaths.put(
        "operation", cdc ? "/args/0/record/bizRequestNo" : "/args/0/record/requestId");
    o.binding.keyPaths.put("item", cdc ? "/args/0/record/ruleCode" : "/args/0/record/limitRuleId");
    if (cdc) {
      o.format = SourceOptions.Format.DEBEZIUM_MYSQL;
      o.database = "trade";
      o.table = "limit_decision";
    } else {
      o.eventIdPath = "/eventId";
      o.timestampPath = "/eventTime";
    }
    return o;
  }
  /** 消息和 CDC 双边关联、平台执行 DIFF、重复确认及不同内容冲突均通过原平台处理。 */
  @Test
  public void businessMessageAndCdcReachRealComparison() throws Exception {
    PlatformTest fixture = new PlatformTest();
    fixture.setup();
    fixture.service.registerScene("admin", PlatformRulesExample.plan());
    List<String> receipts = new ArrayList<>();
    SourceProcessor baseline =
        new SourceProcessor(
            options(false),
            e -> {
              Receipt r = fixture.service.submitEvidence("trade-source", e);
              receipts.add(r.id);
              return r;
            });
    SourceProcessor candidate =
        new SourceProcessor(
            options(true),
            e -> {
              Receipt r = fixture.service.submitEvidence("trade-source", e);
              receipts.add(r.id);
              return r;
            });
    String mq =
        "{\"eventId\":\"event1\",\"eventTime\":123,\"requestId\":\"r1\",\"limitRuleId\":\"daily\",\"allowed\":true}";
    String cdc =
        "{\"op\":\"c\",\"after\":{\"bizRequestNo\":\"r1\",\"ruleCode\":\"daily\",\"pass\":false},\"before\":null,\"source\":{\"db\":\"trade\",\"table\":\"limit_decision\",\"file\":\"bin.001\",\"pos\":10,\"row\":0,\"ts_ms\":123}}";
    assertEquals(SourceProcessor.Result.ACK, baseline.process(mq.getBytes(StandardCharsets.UTF_8)));
    assertEquals(
        SourceProcessor.Result.ACK, candidate.process(cdc.getBytes(StandardCharsets.UTF_8)));
    assertEquals(receipts.get(0), receipts.get(1));
    assertEquals(
        SourceProcessor.Result.ACK, candidate.process(cdc.getBytes(StandardCharsets.UTF_8)));
    assertEquals(
        SourceProcessor.Result.RETRY,
        candidate.process(cdc.replace("false", "true").getBytes(StandardCharsets.UTF_8)));
    try (PlatformWorker worker = new PlatformWorker(fixture.db, fixture.service)) {
      worker.start();
      long until = System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(5);
      CaseView view;
      do {
        view = fixture.service.queryCase("trade-source", receipts.get(0));
        if (!"WAIT".equals(view.status)) break;
        Thread.sleep(10);
      } while (System.nanoTime() < until);
      assertEquals("DIFF", view.status);
      assertEquals(2, view.results.size());
    }
  }
}
