package io.reconcile;

import static org.junit.Assert.*;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import io.reconcile.api.exception.ProtocolException;
import io.reconcile.api.http.HttpJsonClient;
import io.reconcile.api.model.Models.*;
import io.reconcile.api.support.Json;
import io.reconcile.designer.DesignService;
import io.reconcile.designer.model.DesignModels.*;
import io.reconcile.engine.operator.RuleOperatorRegistry;
import io.reconcile.sdk.capture.CaptureBinding;
import io.reconcile.sdk.capture.Collector;
import io.reconcile.sdk.capture.DeliveryOptions;
import io.reconcile.sdk.context.PropagationOptions;
import io.reconcile.sdk.key.RuleKeyResolver;
import io.reconcile.server.ServerApplication;
import io.reconcile.server.controller.ConsoleController;
import io.reconcile.server.controller.VueConsoleController;
import io.reconcile.server.schedule.PlatformWorker;
import io.reconcile.server.service.ValidationService;
import io.reconcile.spring.config.CollectionOptions;
import io.reconcile.spring.config.CollectionOptionsLoader;
import java.io.*;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.*;
import org.junit.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.core.io.ByteArrayResource;

/** 工作台端到端契约：生成物能被 SDK 加载、试算与线上结果一致、发布和页面权限真实可用。 */
public class DesignerPlatformTest {
  /** 加载与前端模板相同的完整设计草稿。 */
  private Design design(String name) {
    try (Scanner scanner =
        new Scanner(getClass().getResourceAsStream("/designs/" + name + ".json"), "UTF-8")
            .useDelimiter("\\A")) {
      return Json.read(scanner.next(), Design.class);
    }
  }
  /** 创建仅含内置算子的独立设计核心。 */
  private DesignService designer() {
    return new DesignService(new RuleOperatorRegistry(), Collections.emptyMap());
  }
  /** 断言结构错误必须拒绝，不继续生成貌似有效配置。 */
  private void reject(Design d) {
    try {
      designer().preview(d);
      fail("invalid design accepted");
    } catch (IllegalArgumentException expected) {
      assertNotNull(expected.getMessage());
    }
  }
  /** 生成 JSON 被真实 Spring 配置加载器解析，并通过真实 SDK 提取得到完全相同的关联键和快照。 */
  @Test
  public void generatedConfigLoadsInSdkAndMatchesCapture() throws Exception {
    Design d = design("limit");
    PropagationOptions.Channel channel = new PropagationOptions.Channel();
    channel.mode = PropagationOptions.Mode.MIDDLEWARE;
    channel.adapterId = "http-context";
    channel.scenes.add(d.plan.sceneId);
    d.propagation.channels.put("limit-rpc", channel);
    d.overflowPolicy = DeliveryOptions.OverflowPolicy.CALLER_RUNS;
    d.workerThreads = 3;
    d.sendTimeoutMs = 2345;
    d.maxSnapshotBytes = 32768;
    d.maxSnapshotDepth = 16;
    d.shutdownTimeoutMs = 789;
    d.points.get(0).method = "io.example.trade.LimitService#oldCheck(io.example.trade.Request)";
    d.points.get(1).method = "io.example.trade.LimitService#newCheck(io.example.trade.Request)";
    Preview p = designer().preview(d);
    assertTrue(p.errors.toString(), p.valid);
    CollectionOptions options =
        CollectionOptionsLoader.load(
            new ByteArrayResource(Json.write(p.reconcile).getBytes("UTF-8")));
    assertEquals(2, options.methods.size());
    assertEquals("http-context", options.propagation.channels.get("limit-rpc").adapterId);
    assertEquals(
        PropagationOptions.Mode.MIDDLEWARE, options.propagation.channels.get("limit-rpc").mode);
    assertEquals(DeliveryOptions.OverflowPolicy.CALLER_RUNS, options.overflowPolicy);
    assertEquals(3, options.workerThreads);
    assertEquals(2345, options.sendTimeoutMs);
    assertEquals(32768, options.maxSnapshotBytes);
    assertEquals(16, options.maxSnapshotDepth);
    assertEquals(789, options.shutdownTimeoutMs);
    assertTrue(p.warnings.stream().anyMatch(w -> w.startsWith("CALLER_RUNS")));
    Collector collector = new Collector(options.bindings, new RuleKeyResolver(), null);
    for (Point point : d.points) {
      Object[] args = Json.read(Json.write(point.sample.path("args")), Object[].class);
      EvidenceEvent event =
          collector.prepare(
              point.binding.bindingId,
              args,
              point.sample.path("result"),
              point.sample.path("context"),
              null,
              "test");
      // 生产采样不影响提取契约，先采用全采样构造另一份配置。
      if (event == null) {
        options.bindings.forEach(b -> b.sampleRate = 1);
        collector = new Collector(options.bindings, new RuleKeyResolver(), null);
        event =
            collector.prepare(
                point.binding.bindingId,
                args,
                point.sample.path("result"),
                point.sample.path("context"),
                null,
                "test");
      }
      assertEquals(p.trials.get(0).matchKeys.get(event.side), event.matchKey);
      assertEquals(p.trials.get(0).results.get(event.side).evidence, event.evidence);
    }
    assertEquals(4, p.trials.get(0).checks.size());
    assertTrue(p.trials.get(0).checks.stream().allMatch(c -> c.status == CheckStatus.PASS));
    assertEquals(6, p.trials.get(0).traces.get("TIMES_CORRECT").size());
  }
  /** 多组样例分别证明正确、错误放行和缺失依据语义；声明错误预期必须阻止发布。 */
  @Test
  public void fixturesExerciseDifferenceAndMissingEvidence() {
    Design d = design("limit");
    Fixture f = new Fixture();
    f.name = "错误放行";
    d.points.forEach(p -> f.samples.put(p.binding.side, p.sample.deepCopy()));
    ((ObjectNode) f.samples.get("CANDIDATE").at("/args/0")).put("usedTimes", 5);
    f.expected.put("TIMES_CORRECT", CheckStatus.FAIL);
    d.fixtures.add(f);
    Preview p = designer().preview(d);
    assertTrue(p.errors.toString(), p.valid);
    CheckResult failed = p.trials.get(1).checks.get(1);
    assertEquals(CheckStatus.FAIL, failed.status);
    assertTrue(failed.actual.booleanValue());
    assertFalse(failed.expected.booleanValue());
    f.expected.put("TIMES_CORRECT", CheckStatus.PASS);
    assertFalse(designer().preview(d).valid);
    ((ObjectNode) f.samples.get("CANDIDATE").at("/args/0")).remove("usedTimes");
    f.expected.put("TIMES_CORRECT", CheckStatus.UNCOMPARABLE);
    assertTrue(designer().preview(d).valid);
    f.expected.clear();
    assertFalse(designer().preview(d).valid);
  }
  /** 类型合法性不由样例通过代替，单边与仅观测均有独立配置约束。 */
  @Test
  public void validationTypesAreIndependentFromRuleMode() {
    Design d = design("limit");
    d.plan.validationType = ValidationType.SINGLE_VALIDATE;
    reject(d);
    d.points.remove(0);
    d.plan.checks.remove(0);
    Preview p = designer().preview(d);
    assertTrue(p.valid);
    assertEquals(1, p.plan.sources.size());
    d.plan.validationType = ValidationType.OBSERVE_ONLY;
    reject(d);
    d.plan.checks.clear();
    p = designer().preview(d);
    assertTrue(p.valid);
    assertTrue(p.trials.get(0).checks.isEmpty());
  }
  /** 双方规则提取必须关联相等；上下文模式必须明确传播来源。 */
  @Test
  public void correlationRequiresMatchingKeysOrSharedContext() {
    Design d = design("limit");
    ((ObjectNode) d.points.get(1).sample.at("/args/0")).put("requestId", "another");
    assertFalse(designer().preview(d).valid);
    d.correlationMode = CaptureBinding.CorrelationMode.CONTEXT;
    reject(d);
    d.scopeMethod = "io.example.trade.Entry#check(io.example.trade.Request)";
    Preview p = designer().preview(d);
    assertTrue(p.valid);
    assertEquals(1, p.reconcile.path("scopes").size());
    d.points.get(0).method = d.scopeMethod;
    reject(d);
  }
  /** 真实 AOP 没有自动业务 context，生成器必须拒绝虚构可读取的上下文。 */
  @Test
  public void aopEvidenceMustExistInArgsOrResult() {
    Design d = design("limit");
    Point point = d.points.get(1);
    point.method = "io.example.trade.Limit#check(java.lang.String)";
    point.binding.contextPath = "/context/rule";
    reject(d);
    point.binding.contextPath = "/args/0";
    ((ObjectNode) point.sample.path("context")).put("rule", 3);
    assertFalse(designer().preview(d).valid);
  }
  /** 即使 when 为 false，也检查断言内部的未知算子及参数。 */
  @Test
  public void hiddenBranchesAndParametersValidatedBeforeTrial() {
    Design d = design("limit");
    CheckSpec c = d.plan.checks.get(0);
    c.mode = RuleMode.ASSERTION;
    c.params =
        Json.read(
            "{\"when\":{\"literal\":false},\"assertion\":{\"op\":\"UNKNOWN\",\"args\":[{\"literal\":1},{\"literal\":2}]}}",
            JsonNode.class);
    assertFalse(designer().preview(d).valid);
    d = design("limit");
    ((ObjectNode) d.plan.checks.get(0).params).put("operator", "TOLERANCE");
    assertFalse(designer().preview(d).valid);
  }
  /** 字段取值类型错误必须不可比；不存在的字段不得被默认值补成通过。 */
  @Test
  public void wrongTypesAndMissingCapturePathsReject() {
    Design d = design("limit");
    ((ObjectNode) d.points.get(1).sample.at("/args/0")).put("usedTimes", "4");
    assertFalse(designer().preview(d).valid);
    d = design("limit");
    d.points.get(0).binding.resultPath = "/result/missing";
    assertFalse(designer().preview(d).valid);
  }
  /** 集合规则可以通过乱序样例、识别金额/次数差异和重复关联键。 */
  @Test
  public void collectionDesignerUsesRealEngine() {
    Design d = design("collection");
    Preview p = designer().preview(d);
    assertTrue(p.errors.toString(), p.valid);
    assertEquals(CheckStatus.PASS, p.trials.get(0).checks.get(0).status);
    ArrayNode items = (ArrayNode) d.points.get(1).sample.at("/result/data/items");
    ((ObjectNode) items.get(0).path("usage")).put("count", 9);
    p = designer().preview(d);
    assertTrue(p.valid);
    assertEquals(CheckStatus.FAIL, p.trials.get(0).checks.get(0).status);
    items.add(items.get(0).deepCopy());
    assertFalse(designer().preview(d).valid);
  }
  /** 生成计划发布后接受真实证据并形成持久化 MATCH，与试算语义一致。 */
  @Test
  public void generatedPlanExecutesAfterPublication() throws Exception {
    Preview p = designer().preview(design("limit"));
    io.reconcile.store.Database db = PlatformTest.database();
    ValidationService service = new ValidationService(db);
    service.registerScene("admin", p.plan);
    try (PlatformWorker worker = new PlatformWorker(db, service)) {
      worker.start();
      Receipt last = null;
      for (EvidenceEvent e : p.trials.get(0).results.values())
        last = service.submitEvidence("trade-source", e);
      long end = System.currentTimeMillis() + 5000;
      CaseView view;
      do {
        Thread.sleep(20);
        view = service.queryCase("trade-source", last.id);
      } while ("WAIT".equals(view.status) && System.currentTimeMillis() < end);
      assertEquals("MATCH", view.status);
      assertNull(service.queryFinding("trade-source", last.id));
    }
  }
  /** Lua 复用平台隔离执行；外部类型仅导出，不在试算时反向访问任何地址。 */
  @Test
  public void scriptExecutesAndRemoteIsNotCalled() {
    Design d = design("limit");
    d.plan.executors.get("platform").type = ExecutorType.SCRIPT;
    d.plan.checks = d.plan.checks.subList(0, 1);
    d.plan.checks.get(0).params =
        Json.read(
            "{\"script\":\"return input.results.CANDIDATE.result.allowed == true\"}",
            JsonNode.class);
    Preview p = designer().preview(d);
    assertTrue(p.errors.toString(), p.valid);
    assertEquals(CheckStatus.PASS, p.trials.get(0).checks.get(0).status);
    ExecutorSpec e = d.plan.executors.get("platform");
    e.type = ExecutorType.RPC;
    e.principal = "remote";
    e.endpoint = "http://127.0.0.1:1";
    p = designer().preview(d);
    assertTrue(p.valid);
    assertTrue(p.trials.get(0).checks.isEmpty());
    assertTrue(p.warnings.stream().anyMatch(w -> w.contains("外部执行")));
  }
  /** 真实 HTTP 页面允许匿名读取，动态接口坚持管理员认证，并验证发布及不可覆盖约束。 */
  @Test
  public void actualHttpUiAuthorizationPreviewAndPublish() throws Exception {
    try (ServletWebServerApplicationContext context =
        (ServletWebServerApplicationContext)
            new SpringApplicationBuilder(ServerApplication.class)
                .run(
                    "--server.port=0",
                    "--server.address=127.0.0.1",
                    "--validation.server.jdbc-url=jdbc:h2:mem:designer-"
                        + UUID.randomUUID()
                        + ";DB_CLOSE_DELAY=-1",
                    "--validation.server.tokens.admin=designer-admin-test-token",
                    "--validation.server.tokens.app=designer-app-test-token")) {
      String base = "http://127.0.0.1:" + context.getWebServer().getPort();
      HttpURLConnection page = (HttpURLConnection) new URL(base + "/studio").openConnection();
      assertEquals(200, page.getResponseCode());
      assertTrue(page.getHeaderField("Content-Security-Policy").contains("frame-ancestors 'none'"));
      page.disconnect();
      Set<String> publicAssets = new LinkedHashSet<>(ConsoleController.PUBLIC_ASSETS);
      publicAssets.addAll(VueConsoleController.PUBLIC_ASSETS);
      for (String path : publicAssets) {
        HttpURLConnection asset = (HttpURLConnection) new URL(base + path).openConnection();
        assertEquals(path, 200, asset.getResponseCode());
        if (path.endsWith(".js"))
          assertTrue(asset.getContentType().startsWith("application/javascript"));
        if (path.endsWith(".css")) assertTrue(asset.getContentType().startsWith("text/css"));
        if (path.endsWith(".svg")) {
          assertEquals("image/svg+xml", asset.getContentType());
          assertTrue(asset.getHeaderField("Content-Security-Policy").contains("sandbox"));
          try (java.io.InputStream input = asset.getInputStream()) {
            byte[] prefix = new byte[4];
            assertEquals(4, input.read(prefix));
            assertEquals("<svg", new String(prefix, java.nio.charset.StandardCharsets.UTF_8));
          }
        }
        if (path.endsWith(".png")) {
          assertEquals("image/png", asset.getContentType());
          try (java.io.InputStream input = asset.getInputStream()) {
            assertNotNull(
                "Published diagram must decode as an image", javax.imageio.ImageIO.read(input));
          }
        }
        assertEquals("nosniff", asset.getHeaderField("X-Content-Type-Options"));
        asset.disconnect();
      }
      HttpURLConnection hidden =
          (HttpURLConnection) new URL(base + "/studio/not-public").openConnection();
      assertEquals(401, hidden.getResponseCode());
      hidden.disconnect();
      HttpURLConnection unauth =
          (HttpURLConnection) new URL(base + "/designer/preview").openConnection();
      unauth.setRequestMethod("POST");
      assertEquals(401, unauth.getResponseCode());
      unauth.disconnect();
      for (String path :
          Arrays.asList(
              "/studio/src/not-listed.js",
              "/studio/docs/not-listed.png",
              "/studio/docs/reconciliation-flow.svg",
              "/studio/public-assets.txt",
              "/studio/application.yml",
              "/studio-vue/src/main.ts",
              "/studio-vue/public-assets.txt",
              "/studio-vue/source-digests.json",
              "/studio-vue/assets/not-listed.js")) {
        HttpURLConnection missing = (HttpURLConnection) new URL(base + path).openConnection();
        assertEquals(401, missing.getResponseCode());
        missing.disconnect();
        HttpURLConnection authenticated = (HttpURLConnection) new URL(base + path).openConnection();
        authenticated.setRequestProperty("Authorization", "Bearer designer-admin-test-token");
        // 非公开GET仍由原有认证过滤器拒绝；认证成功不意味着可读取任意静态资源。
        assertEquals(405, authenticated.getResponseCode());
        authenticated.disconnect();
      }
      HttpJsonClient admin = new HttpJsonClient(base, "designer-admin-test-token", 20000);
      HttpJsonClient app = new HttpJsonClient(base, "designer-app-test-token", 5000);
      try {
        app.post("/designer/catalog", Collections.emptyMap(), JsonNode.class);
        fail();
      } catch (ProtocolException expected) {
        assertEquals(403, expected.status);
      }
      JsonNode catalog = admin.post("/designer/catalog", Collections.emptyMap(), JsonNode.class);
      assertEquals(22, catalog.path("operators").size());
      Design d = design("limit");
      Preview preview = admin.post("/designer/preview", d, Preview.class);
      assertTrue(preview.valid);
      assertEquals(
          "ACCEPTED", admin.post("/designer/publish", d, JsonNode.class).path("status").asText());
      d.plan.evidenceTimeoutMs++;
      try {
        admin.post("/designer/publish", d, JsonNode.class);
        fail();
      } catch (ProtocolException expected) {
        assertEquals(409, expected.status);
      }
      d = design("limit");
      d.plan.executors.get("platform").type = ExecutorType.ROCKETMQ;
      d.plan.executors.get("platform").principal = "remote";
      d.plan.executors.get("platform").endpoint = "topic-test";
      assertFalse(admin.post("/designer/preview", d, Preview.class).valid);
      try {
        admin.post("/designer/publish", d, JsonNode.class);
        fail();
      } catch (ProtocolException expected) {
        assertEquals(422, expected.status);
      }
    }
  }
}
