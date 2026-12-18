package io.reconcile.examples;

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
import java.io.InputStream;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;

/** 单边限次完整示例：业务仅采集实际结果和依据，服务端加载声明式计划计算预期并保存认定。 */
public final class PlatformSingleRulesExample {
  /** 工具类不创建实例；方法明确区分平台准备与业务上报两个阶段。 */
  private PlatformSingleRulesExample() {}

  /** 平台管理员加载固定计划；实际部署通过平台 /scenes 发布，不在业务应用维护校验代码。 */
  public static ScenePlan platformPlan() {
    InputStream input =
        PlatformSingleRulesExample.class.getResourceAsStream("/plans/limit-single.json");
    if (input == null) throw new IllegalStateException("Missing single-side plan");
    try (Scanner scanner = new Scanner(input, "UTF-8").useDelimiter("\\A")) {
      return Json.read(scanner.next(), ScenePlan.class);
    }
  }

  /** 业务采集绑定仅引用已发布的计划；不包含表达式、校验实现或执行器注册。 */
  private static CaptureBinding businessBinding() {
    CaptureBinding binding = new CaptureBinding();
    binding.bindingId = "limit-new";
    binding.appId = "trade-source";
    binding.sceneId = "LIMIT_CHECK";
    binding.planId = "limit-single";
    binding.side = "CANDIDATE";
    return binding;
  }

  /**
   * 向独立的平台服务上报单边数据并等待平台认定，完整覆盖采集 SDK 的异步发送。
   *
   * @param platform 已发布计划、已启动 PlatformWorker 的平台服务
   * @param actualAllowed 真实业务流程返回的放行结果，采集端不能改写
   * @param includeLimitSnapshot 是否携带额度快照；缺失时必须认定为无法比较
   * @return 平台已经持久化的最终实例，不由采集端计算校验状态
   */
  public static CaseView collectAndAwait(
      ValidationService platform, boolean actualAllowed, boolean includeLimitSnapshot)
      throws Exception {
    AtomicReference<String> caseId = new AtomicReference<>();
    // 单进程演示中直接调用平台入口；部署时替换为 ROCKETMQ/HTTP/HTTP EvidenceTransport。
    EvidenceTransport transport =
        event -> {
          Receipt receipt = platform.submitEvidence("trade-source", event);
          caseId.set(receipt.id);
          return receipt;
        };
    DeliveryMetrics metrics = new DeliveryMetrics();
    try (AsyncEvidencePublisher publisher = new AsyncEvidencePublisher(transport, 16, 3, metrics)) {
      Collector collector =
          new Collector(
              Collections.singletonList(businessBinding()), new RuleKeyResolver(), publisher);
      Map<String, Object> snapshot = new LinkedHashMap<>();
      snapshot.put("usedTimes", 3);
      snapshot.put("requestedTimes", 1);
      if (includeLimitSnapshot) snapshot.put("limitTimes", 3);
      try (CorrelationScope scope = CorrelationScope.open("LIMIT_CHECK")) {
        if (!collector.capture(
            "limit-new",
            new Object[0],
            Collections.singletonMap("allowed", actualAllowed),
            snapshot,
            null,
            null)) {
          throw new IllegalStateException("Evidence was not queued");
        }
      }
    }
    if (metrics.delivered.get() != 1 || caseId.get() == null)
      throw new IllegalStateException("Evidence was not delivered");
    long deadline = System.currentTimeMillis() + 10000;
    while (System.currentTimeMillis() < deadline) {
      CaseView view = platform.queryCase("trade-source", caseId.get());
      if (!"WAIT".equals(view.status)) return view;
      Thread.sleep(20);
    }
    throw new IllegalStateException("Platform comparison timed out");
  }

  /** 运行正确结果、错误放行、缺失快照三种情况，业务端始终没有校验器。 */
  public static void main(String[] args) throws Exception {
    // H2 的内存库需跨连接保留；生产服务按配置连接 MySQL。
    Database db =
        Database.driver("jdbc:h2:mem:single-" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1", "sa", "");
    db.initialize("/schema.sql");
    ValidationService platform = new ValidationService(db);
    platform.registerScene("admin", platformPlan());
    try (PlatformWorker worker = new PlatformWorker(db, platform)) {
      worker.start();
      CaseView correct = collectAndAwait(platform, false, true);
      CaseView incorrect = collectAndAwait(platform, true, true);
      CaseView incomplete = collectAndAwait(platform, false, false);
      System.out.println(
          "single: correct="
              + correct.status
              + ", incorrect="
              + incorrect.status
              + ", incomplete="
              + incomplete.status);
      if (!"PASS".equals(correct.status)
          || !"DIFF".equals(incorrect.status)
          || !"UNCOMPARABLE".equals(incomplete.status))
        throw new IllegalStateException("Unexpected platform outcome");
    }
  }
}
