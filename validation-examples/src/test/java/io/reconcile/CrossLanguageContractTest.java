package io.reconcile;

import static org.junit.Assert.*;

import com.fasterxml.jackson.databind.JsonNode;
import io.reconcile.api.http.HttpJsonClient;
import io.reconcile.api.model.Models.*;
import io.reconcile.api.security.Signatures;
import io.reconcile.api.support.Json;
import io.reconcile.sdk.capture.CaptureBinding;
import io.reconcile.sdk.key.RuleKeyResolver;
import io.reconcile.sdk.transport.HttpEvidenceTransport;
import io.reconcile.server.ServerApplication;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.junit.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;

/** Java/Python/Go共享契约及真实HTTP跨语言对账；隔离H2和随机端口，不依赖本机MySQL或既有服务。 */
public class CrossLanguageContractTest {
  /** 读取打包的公共契约，避免测试引用另一份复制的样例。 */
  private JsonNode vectors() throws Exception {
    try (InputStream in =
        getClass().getResourceAsStream("/reconcile-contract/conformance-vectors.json")) {
      assertNotNull(in);
      return Json.read(HttpJsonClient.readLimited(in, 1024 * 1024), JsonNode.class);
    }
  }

  /** Java原有算法必须符合固定样例；Python测试消费完全相同的数据。 */
  @Test
  public void javaMatchesPublishedKeySamplingAndSignatureVectors() throws Exception {
    for (JsonNode vector : vectors().get("keys")) {
      CaptureBinding binding = new CaptureBinding();
      vector
          .get("keyPaths")
          .fields()
          .forEachRemaining(e -> binding.keyPaths.put(e.getKey(), e.getValue().asText()));
      vector
          .get("keyTransforms")
          .fields()
          .forEachRemaining(e -> binding.keyTransforms.put(e.getKey(), e.getValue().asText()));
      String key = new RuleKeyResolver().resolve(binding, vector.get("snapshot"));
      assertEquals(vector.get("name").asText(), vector.get("expectedKey").asText(), key);
      JsonNode sample = vector.get("sampling");
      long bucket =
          Long.parseLong(
              Json.digest(
                      Arrays.asList(
                          sample.get("appId").asText(), sample.get("sceneId").asText(), key))
                  .substring(0, 8),
              16);
      assertEquals(
          sample.get("expected").asBoolean(),
          bucket / 4294967296.0 < sample.get("rate").asDouble());
    }
    JsonNode signature = vectors().get("signature");
    assertEquals(
        signature.get("expected").asText(),
        Signatures.mac(
            signature.get("secret").asText(),
            signature.get("principal").asText() + "\n" + signature.get("body").asText()));
  }

  /** Java上报BASELINE、Python采集CANDIDATE，覆盖一致/差异/缺边/乱序/重复和冲突拒绝。 */
  @Test(timeout = 90000)
  public void pythonAndJavaReconcileThroughActualPlatformHttp() throws Exception {
    crossLanguageRoundTrip("python");
  }

  /** Go使用相同输入及服务端断言；必须实际执行，不因缺少工具链而静默跳过。 */
  @Test(timeout = 180000)
  public void goAndJavaReconcileThroughActualPlatformHttp() throws Exception {
    crossLanguageRoundTrip("go");
  }

  /** 对不同语言运行同一限额限次双边验收，统一覆盖归组、幂等与最终结果。 */
  private void crossLanguageRoundTrip(String language) throws Exception {
    crossLanguageRoundTrip(language, "HTTP");
  }

  /** 同一业务验收复用于可选 RPC 集成测试；默认 Maven 测试不要求安装 RPC extras。 */
  protected void crossLanguageRoundTrip(String language, String protocol) throws Exception {
    crossLanguageRoundTrip(language, protocol, null);
  }
  /** 注册模式复用同一真实RPC与平台结果断言，注册夹具单独管理生命周期。 */
  protected void crossLanguageRoundTrip(String language, String protocol, String registryType)
      throws Exception {
    Path root = Paths.get("..").toAbsolutePath().normalize();
    List<String> args =
        Arrays.asList(
            "--server.port=0",
            "--server.address=127.0.0.1",
            "--spring.main.banner-mode=off",
            "--validation.server.jdbc-url=jdbc:h2:mem:" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1",
            "--validation.server.db-user=sa",
            "--validation.server.db-password=",
            "--validation.server.schema=/schema.sql",
            "--validation.server.initialize-schema=true",
            "--validation.server.rpc.secrets.trade-target=cross-language-rpc-secret",
            "--validation.server.tokens.admin=cross-language-admin-token",
            "--validation.server.tokens.trade-source=cross-language-source-token",
            "--validation.server.tokens.trade-target=cross-language-target-token");
    try (ServletWebServerApplicationContext c =
            (ServletWebServerApplicationContext)
                new SpringApplicationBuilder(
                        ServerApplication.class,
                        io.reconcile.rpc.server.RpcEndpointConfiguration.class)
                    .run(args.toArray(new String[0]));
        RpcTestIngress ingress = new RpcTestIngress(c, protocol);
        RegistryTestIngress registry =
            new RegistryTestIngress(registryType, protocol, ingress.port)) {
      String base = "http://127.0.0.1:" + c.getWebServer().getPort();
      HttpJsonClient admin = new HttpJsonClient(base, "cross-language-admin-token", 5000);
      ScenePlan plan =
          Json.read(
              new String(
                  Files.readAllBytes(root.resolve("docs/examples/limit-onboarding/plan.json")),
                  StandardCharsets.UTF_8),
              ScenePlan.class);
      plan.planId = "limit-cross-language";
      plan.evidenceTimeoutMs = 60000;
      admin.post("/scenes", plan, Receipt.class);
      ScenePlan missingPlan = Json.copy(plan, ScenePlan.class);
      missingPlan.planId = "limit-cross-missing";
      missingPlan.evidenceTimeoutMs = 300;
      admin.post("/scenes", missingPlan, Receipt.class);
      HttpEvidenceTransport baseline =
          new HttpEvidenceTransport(
              new HttpJsonClient(base, "cross-language-source-token", 5000), "/evidence");
      Map<String, Receipt> receipts = new LinkedHashMap<>();
      for (String name : Arrays.asList("match", "diff", "missing"))
        receipts.put(
            name,
            baseline.send(
                baseline(name, name.equals("missing") ? missingPlan.planId : plan.planId)));
      Map<String, Object> binding = new LinkedHashMap<>();
      binding.put("bindingId", "limit");
      binding.put("appId", "trade-source");
      binding.put("sceneId", "LIMIT_CHECK");
      binding.put("planId", plan.planId);
      binding.put("runId", "cross-language");
      binding.put("side", "CANDIDATE");
      binding.put("correlationMode", "RULE");
      Map<String, String> paths = new LinkedHashMap<>();
      paths.put("operation", "/args/0/bizRequestNo");
      paths.put("item", "/args/0/ruleCode");
      binding.put("keyPaths", paths);
      binding.put("observedAtPath", "/context/observedAt");
      List<Object> tasks = new ArrayList<>();
      for (String name : Arrays.asList("match", "diff", "reverse")) {
        Map<String, Object> task = new LinkedHashMap<>();
        task.put("name", name);
        task.put("binding", "limit");
        task.put("eventId", language + "-" + name);
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("bizRequestNo", "请求-" + name);
        input.put("ruleCode", "daily");
        task.put("args", input);
        task.put("result", Collections.singletonMap("pass", !name.equals("diff")));
        task.put("context", Collections.singletonMap("observedAt", 1796810400000L));
        task.put("duplicate", name.equals("match"));
        tasks.add(task);
      }
      Map<String, Object> job = new LinkedHashMap<>();
      job.put("url", base);
      job.put("protocol", protocol);
      job.put("registryType", registryType);
      job.put("registryAddress", registry.address);
      job.put("host", "127.0.0.1");
      job.put("port", ingress.port);
      job.put("principal", "trade-target");
      job.put("secret", "cross-language-rpc-secret");
      job.put("token", "cross-language-target-token");
      job.put("bindings", Collections.singletonList(binding));
      job.put("tasks", tasks);
      JsonNode output = runClient(root, job, language);
      receipts.put("reverse", baseline.send(baseline("reverse", plan.planId)));
      for (JsonNode item : output) {
        String name = item.get("name").asText();
        assertEquals(receipts.get(name).id, item.get("id").asText());
        assertEquals(baseline(name, plan.planId).matchKey, item.get("matchKey").asText());
        if (name.equals("match")) {
          assertEquals("DUPLICATE", item.get("duplicate").asText());
          assertEquals(409, item.get("conflictStatus").asInt());
        }
      }
      assertStatus(admin, receipts.get("match"), "MATCH");
      assertStatus(admin, receipts.get("diff"), "DIFF");
      assertStatus(admin, receipts.get("reverse"), "MATCH");
      assertStatus(admin, receipts.get("missing"), "MISSING");
      // 静态契约可下载，上报接口仍需认证，未知契约路径不在公开白名单。
      for (String path :
          Arrays.asList(
              "/contracts/openapi.json",
              "/contracts/evidence.schema.json",
              "/contracts/conformance-vectors.json")) {
        java.net.HttpURLConnection connection =
            (java.net.HttpURLConnection) new java.net.URL(base + path).openConnection();
        try {
          assertEquals(200, connection.getResponseCode());
          assertTrue(connection.getContentType().startsWith("application/json"));
        } finally {
          connection.disconnect();
        }
      }
      java.net.HttpURLConnection denied =
          (java.net.HttpURLConnection)
              new java.net.URL(base + "/contracts/unknown.json").openConnection();
      try {
        assertEquals(401, denied.getResponseCode());
      } finally {
        denied.disconnect();
      }
    }
  }

  /** 用现有Java取键器构造另一侧真实事件，禁止直接抄Python已生成的关联键。 */
  private EvidenceEvent baseline(String name, String planId) {
    CaptureBinding b = new CaptureBinding();
    b.keyPaths.put("operation", "/requestId");
    b.keyPaths.put("item", "/limitRuleId");
    Map<String, Object> input = new LinkedHashMap<>();
    input.put("requestId", "请求-" + name);
    input.put("limitRuleId", "daily");
    EvidenceEvent e = new EvidenceEvent();
    e.eventId = "java-" + name;
    e.appId = "trade-source";
    e.sceneId = "LIMIT_CHECK";
    e.planId = planId;
    e.runId = "cross-language";
    e.side = "BASELINE";
    e.matchKey = new RuleKeyResolver().resolve(b, Json.tree(input));
    e.observedAt = 1796810400000L;
    e.result = Json.tree(Collections.singletonMap("allowed", true));
    return e;
  }

  /** 独立语言进程使用真实SDK；Go使用本地工具链且禁止依赖下载，测试失败不静默跳过。 */
  private JsonNode runClient(Path root, Map<String, Object> job, String language) throws Exception {
    Path directory = Files.createTempDirectory("reconcile-cross-language-");
    Path in = directory.resolve("job.json"),
        out = directory.resolve("result.json"),
        log = directory.resolve("client.log");
    Process process = null;
    try {
      Files.write(in, Json.write(job).getBytes(StandardCharsets.UTF_8));
      ProcessBuilder command;
      if ("go".equals(language)) {
        String go = System.getenv().getOrDefault("VALIDATION_GO", "go");
        command =
            new ProcessBuilder(go, "run", "./internal/javabridge", in.toString(), out.toString());
        command.directory(
            root.resolve(
                    "HTTP".equals(job.get("protocol"))
                        ? "validation-sdk-go"
                        : "validation-transport-go-rpc")
                .toFile());
        command.environment().put("GOTOOLCHAIN", "local");
        command.environment().put("GOPROXY", "off");
        command.environment().put("GOSUMDB", "off");
        command.environment().put("GOWORK", "off");
      } else {
        String python = System.getenv().getOrDefault("VALIDATION_PYTHON", "python3");
        command =
            new ProcessBuilder(
                python,
                root.resolve(
                        "HTTP".equals(job.get("protocol"))
                            ? "validation-sdk-python/tests/java_bridge.py"
                            : "validation-sdk-python/tests/rpc_java_bridge.py")
                    .toString(),
                in.toString(),
                out.toString());
        command
            .environment()
            .put("PYTHONPATH", root.resolve("validation-sdk-python/src").toString());
        command.environment().put("PYTHONDONTWRITEBYTECODE", "1");
      }
      process = command.redirectErrorStream(true).redirectOutput(log.toFile()).start();
      assertTrue(
          language + " bridge timeout",
          process.waitFor("go".equals(language) ? 90 : 30, TimeUnit.SECONDS));
      assertEquals(
          new String(Files.readAllBytes(log), StandardCharsets.UTF_8), 0, process.exitValue());
      return Json.read(new String(Files.readAllBytes(out), StandardCharsets.UTF_8), JsonNode.class);
    } finally {
      if (process != null && process.isAlive()) {
        process.destroyForcibly();
        process.waitFor(5, TimeUnit.SECONDS);
      }
      Files.deleteIfExists(in);
      Files.deleteIfExists(out);
      Files.deleteIfExists(log);
      Files.deleteIfExists(directory);
    }
  }

  /** 等待平台后台规则/到期处理，不把上报ACCEPTED误判为最终对账成功。 */
  private void assertStatus(HttpJsonClient admin, Receipt receipt, String status) throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
    CaseView view;
    do {
      view = admin.post("/cases", receipt, CaseView.class);
      if (status.equals(view.status)) return;
      Thread.sleep(30);
    } while (System.nanoTime() < deadline);
    assertEquals(status, view.status);
  }
}
