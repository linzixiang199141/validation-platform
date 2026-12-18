package io.reconcile.examples;

import com.fasterxml.jackson.databind.JsonNode;
import io.reconcile.api.model.Models.*;
import io.reconcile.api.support.Json;
import io.reconcile.api.transport.EvidenceTransport;
import io.reconcile.sdk.capture.AsyncEvidencePublisher;
import io.reconcile.sdk.capture.CaptureBinding;
import io.reconcile.sdk.capture.Collector;
import io.reconcile.sdk.capture.DeliveryMetrics;
import io.reconcile.sdk.context.CorrelationScope;
import io.reconcile.sdk.key.RuleKeyResolver;
import io.reconcile.server.schedule.PlatformWorker;
import io.reconcile.server.service.ValidationService;
import io.reconcile.store.Database;
import java.util.*;

/** 默认接入示例：业务只采集双边结果，平台用配置比较不同字段；无需业务校验器或业务库。 */
public final class PlatformRulesExample {
  /** 创建双边限次计划，allowed 与 pass 字段由平台映射比较。 */
  public static ScenePlan plan() {
    ScenePlan p = new ScenePlan();
    p.appId = "trade-source";
    p.sceneId = "LIMIT_CHECK";
    p.planId = "limit-config";
    p.validationType = ValidationType.PAIR_COMPARE;
    p.sources.put("BASELINE", p.appId);
    p.sources.put("CANDIDATE", p.appId);
    ExecutorSpec e = new ExecutorSpec();
    e.executorRef = "platform";
    e.principal = "platform";
    p.executors.put("platform", e);
    CheckSpec rule = new CheckSpec();
    rule.checkId = "decision";
    rule.mode = RuleMode.FIELD_COMPARE;
    rule.params =
        Json.read(
            "{\"left\":{\"path\":\"/results/BASELINE/result/allowed\"},\"right\":{\"path\":\"/results/CANDIDATE/result/pass\"},\"operator\":\"EQUAL\"}",
            JsonNode.class);
    p.checks.add(rule);
    return p;
  }
  /** 为新老逻辑创建采集绑定；业务关联键由公共入口上下文提供。 */
  public static CaptureBinding binding(String side) {
    CaptureBinding b = new CaptureBinding();
    b.bindingId = side;
    b.appId = "trade-source";
    b.sceneId = "LIMIT_CHECK";
    b.planId = "limit-config";
    b.side = side;
    return b;
  }
  /** 本地运行完整数据流；H2 只作为平台数据库，采集 SDK 不连接数据库。 */
  public static void main(String[] args) throws Exception {
    Database db =
        Database.driver(
            "jdbc:h2:mem:configured-" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
    db.initialize("/schema.sql");
    ValidationService platform = new ValidationService(db);
    platform.registerScene("admin", plan());
    final java.util.concurrent.atomic.AtomicReference<String> caseId =
        new java.util.concurrent.atomic.AtomicReference<>();
    EvidenceTransport transport =
        event -> {
          Receipt r = platform.submitEvidence("trade-source", event);
          caseId.set(r.id);
          return r;
        };
    DeliveryMetrics metrics = new DeliveryMetrics();
    AsyncEvidencePublisher publisher = new AsyncEvidencePublisher(transport, 64, 3, metrics);
    Collector collector =
        new Collector(
            Arrays.asList(binding("BASELINE"), binding("CANDIDATE")),
            new RuleKeyResolver(),
            publisher);
    try (CorrelationScope scope = CorrelationScope.open("LIMIT_CHECK")) {
      collector.capture(
          "BASELINE",
          new Object[0],
          Collections.singletonMap("allowed", true),
          Collections.emptyMap(),
          null,
          null);
      collector.capture(
          "CANDIDATE",
          new Object[0],
          Collections.singletonMap("pass", false),
          Collections.emptyMap(),
          null,
          null);
    }
    publisher.close();
    try (PlatformWorker worker = new PlatformWorker(db, platform)) {
      worker.start();
      long until = System.currentTimeMillis() + 5000;
      CaseView view;
      do {
        Thread.sleep(20);
        view = platform.queryCase("trade-source", caseId.get());
      } while ("WAIT".equals(view.status) && System.currentTimeMillis() < until);
      System.out.println("status=" + view.status + ", delivered=" + metrics.delivered.get());
      if (!"DIFF".equals(view.status))
        throw new IllegalStateException("Expected mapped field difference");
    }
  }
}
