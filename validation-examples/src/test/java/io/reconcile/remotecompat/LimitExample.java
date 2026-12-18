package io.reconcile.remotecompat;

import io.reconcile.api.http.HttpJsonClient;
import io.reconcile.api.model.Models.*;
import io.reconcile.api.support.Json;
import io.reconcile.engine.spi.RuleValidator;
import io.reconcile.server.ServerApplication;
import io.reconcile.server.service.ValidationService;
import io.reconcile.worker.transport.RpcValidationClient;
import java.util.*;

/** 可选远程校验兼容示例。默认平台配置式执行参见 PlatformRulesExample。 */
public final class LimitExample {
  /** 仅本地演示的管理员令牌，生产必须通过配置覆盖。 */
  public static final String ADMIN_TOKEN = "example-admin-credential";
  /** 仅本地演示的接入方令牌，生产必须通过配置覆盖。 */
  public static final String APP_TOKEN = "example-app-credential";
  /** 仅本地演示的平台调用令牌，生产必须通过配置覆盖。 */
  public static final String PLATFORM_TOKEN = "example-platform-credential";

  /** 构造限次远程扩展示例计划；常规接入优先使用平台配置式规则。 */
  public static ScenePlan plan(String endpoint) {
    ScenePlan p = new ScenePlan();
    p.appId = "trade-source";
    p.sceneId = "LIMIT_CHECK";
    p.planId = "limit-acceptance-1";
    p.validationType = ValidationType.SINGLE_VALIDATE;
    p.sources.put("CANDIDATE", p.appId);
    ExecutorSpec builtin = new ExecutorSpec();
    builtin.executorRef = "platform";
    builtin.principal = "platform";
    p.executors.put(builtin.executorRef, builtin);
    ExecutorSpec external = new ExecutorSpec();
    external.executorRef = "limit-worker";
    external.principal = p.appId;
    external.type = ExecutorType.RPC;
    external.endpoint = endpoint;
    p.executors.put(external.executorRef, external);
    CheckSpec contract = new CheckSpec();
    contract.checkId = "RESULT_CONTRACT";
    contract.ruleType = "IN";
    contract.params =
        Json.read(
            "{\"actualPath\":\"/results/CANDIDATE/result/decision\",\"expected\":[\"PASS\",\"REJECT\"]}",
            com.fasterxml.jackson.databind.JsonNode.class);
    p.checks.add(contract);
    CheckSpec decision = new CheckSpec();
    decision.checkId = "LIMIT_DECISION";
    decision.validatorId = "LIMIT_DECISION";
    decision.executorRef = "limit-worker";
    p.checks.add(decision);
    return p;
  }

  /** 构造或接收单侧限次结果快照，固定采集时输入和结果。 */
  public static EvidenceEvent evidence(String key, String decision) {
    EvidenceEvent e = new EvidenceEvent();
    e.eventId = UUID.randomUUID().toString();
    e.appId = "trade-source";
    e.sceneId = "LIMIT_CHECK";
    e.planId = "limit-acceptance-1";
    e.runId = "demo-run";
    e.matchKey = key;
    e.side = "CANDIDATE";
    e.observedAt = System.currentTimeMillis();
    e.input =
        Json.tree(
            new LinkedHashMap<String, Object>() {
              {
                put("usedCount", 3);
                put("maxCount", 3);
              }
            });
    e.result = Json.tree(Collections.singletonMap("decision", decision));
    return e;
  }

  /** 提供限次远程校验示例，按固定次数快照计算期望，不访问变化中的业务状态。 */
  public static RuleValidator limitValidator() {
    return context -> {
      EvidenceEvent e = context.task.results.get("CANDIDATE");
      if (!e.input.path("usedCount").isIntegralNumber()
          || !e.input.path("maxCount").isIntegralNumber())
        return CheckResult.of(
            context.check.checkId, CheckStatus.UNCOMPARABLE, "MISSING_COUNT_SNAPSHOT");
      String expected =
          e.input.get("usedCount").longValue() >= e.input.get("maxCount").longValue()
              ? "REJECT"
              : "PASS";
      CheckResult result =
          CheckResult.of(
              context.check.checkId,
              expected.equals(e.result.path("decision").asText())
                  ? CheckStatus.PASS
                  : CheckStatus.FAIL,
              "LIMIT_BOUNDARY");
      result.expected = Json.tree(expected);
      result.actual = e.result.path("decision");
      return result;
    };
  }

  /** 启动对应示例或服务；实际地址、凭据和数据源由部署配置注入。 */
  public static void main(String[] args) throws Exception {
    String suffix = UUID.randomUUID().toString();
    try (org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext platform =
        (org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext)
            new org.springframework.boot.builder.SpringApplicationBuilder(ServerApplication.class)
                .run(
                    "--server.port=0",
                    "--server.address=127.0.0.1",
                    "--spring.main.banner-mode=off",
                    "--validation.server.initialize-schema=true",
                    "--validation.server.schema=/schema.sql",
                    "--validation.server.db-user=sa",
                    "--validation.server.db-password=",
                    "--spring.config.import=",
                    "--validation.server.jdbc-url=jdbc:h2:mem:platform-"
                        + suffix
                        + ";DB_CLOSE_DELAY=-1",
                    "--validation.server.tokens.admin=" + ADMIN_TOKEN,
                    "--validation.server.tokens.trade-source=" + APP_TOKEN,
                    "--validation.server.executor-tokens.limit-worker=" + PLATFORM_TOKEN)) {
      String url = "http://127.0.0.1:" + platform.getWebServer().getPort();
      try (org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext
          application =
              (org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext)
                  new org.springframework.boot.builder.SpringApplicationBuilder(
                          WorkerApplication.class)
                      .run(
                          "--server.port=0",
                          "--server.address=127.0.0.1",
                          "--spring.main.banner-mode=off",
                          "--validation.sdk.enabled=true",
                          "--validation.sdk.rpc-enabled=true",
                          "--validation.sdk.platform-url=" + url,
                          "--validation.sdk.app-token=" + APP_TOKEN,
                          "--validation.sdk.platform-token=" + PLATFORM_TOKEN,
                          "--validation.sdk.jdbc-url=jdbc:h2:mem:sdk-"
                              + suffix
                              + ";DB_CLOSE_DELAY=-1")) {
        String endpoint = "http://127.0.0.1:" + application.getWebServer().getPort();
        ScenePlan scene = plan(endpoint);
        for (ExecutorSpec executor : scene.executors.values()) executor.timeoutMs = 15000;
        new HttpJsonClient(url, ADMIN_TOKEN, 5000).post("/scenes", scene, Receipt.class);
        RpcValidationClient client = new RpcValidationClient(url, APP_TOKEN, 5000);
        Receipt receipt = client.submitEvidence(evidence("limit-example", "PASS"));
        CaseView cv;
        long until = System.currentTimeMillis() + 20000;
        do {
          Thread.sleep(50);
          cv = client.queryCase(receipt.id);
        } while ("WAIT".equals(cv.status) && System.currentTimeMillis() < until);
        System.out.println("case=" + cv.caseId + " outcome=" + cv.status);
        System.out.println(
            Json.write(
                platform.getBean(ValidationService.class).queryFinding("trade-source", cv.caseId)));
        if (!"DIFF".equals(cv.status))
          throw new IllegalStateException("Expected wrong limit decision to produce DIFF");
      }
    }
  }
}
