package io.reconcile;

import static org.junit.Assert.*;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import io.reconcile.api.http.HttpJsonClient;
import io.reconcile.api.model.Models.*;
import io.reconcile.api.support.Json;
import io.reconcile.engine.operator.RuleOperatorRegistry;
import io.reconcile.server.ServerApplication;
import io.reconcile.server.controller.OperatorCatalogController;
import io.reconcile.server.schedule.PlatformWorker;
import io.reconcile.server.service.ValidationService;
import io.reconcile.store.Database;
import io.reconcile.web.exception.ValidationExceptionHandler;
import io.reconcile.web.security.BearerAuthenticationFilter;
import java.io.InputStream;
import java.util.*;
import org.junit.Test;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/** 复杂规则在真实后台任务和 MVC 目录接口中的集成验证。 */
public class ComplexCollectionPlatformTest {
  /** 读取交付给用户的完整配置，测试与文档共享同一份物料。 */
  private String resource(String path) {
    InputStream input = getClass().getResourceAsStream(path);
    if (input == null) throw new IllegalStateException(path);
    try (Scanner scanner = new Scanner(input, "UTF-8").useDelimiter("\\A")) {
      return scanner.next();
    }
  }
  /** 真实采样证据入库后自动执行多层明细比对，分别保存相等、差异和重复键不可比结果。 */
  @Test
  public void nestedCollectionPlanPersistsResults() throws Exception {
    ScenePlan plan = Json.read(resource("/plans/limit-nested-items.json"), ScenePlan.class);
    JsonNode input = Json.read(resource("/plans/limit-nested-input.json"), JsonNode.class);
    Database db = PlatformTest.database();
    ValidationService service = new ValidationService(db);
    service.registerScene("admin", plan);
    try (PlatformWorker worker = new PlatformWorker(db, service)) {
      worker.start();
      for (String mode : Arrays.asList("MATCH", "DIFF", "UNCOMPARABLE")) {
        JsonNode sample = input.deepCopy();
        ArrayNode items = (ArrayNode) sample.at("/results/CANDIDATE/result/data/items");
        if ("DIFF".equals(mode)) ((ObjectNode) items.get(0).path("usage")).put("count", 9);
        if ("UNCOMPARABLE".equals(mode)) items.add(items.get(0).deepCopy());
        Receipt receipt = null;
        for (String side : Arrays.asList("BASELINE", "CANDIDATE")) {
          EvidenceEvent e = new EvidenceEvent();
          e.appId = plan.appId;
          e.sceneId = plan.sceneId;
          e.planId = plan.planId;
          e.runId = "complex";
          e.matchKey = mode;
          e.side = side;
          e.eventId = UUID.randomUUID().toString();
          e.observedAt = System.currentTimeMillis();
          e.result = sample.at("/results/" + side + "/result");
          receipt = service.submitEvidence(plan.appId, e);
        }
        long end = System.currentTimeMillis() + 5000;
        CaseView view;
        do {
          Thread.sleep(20);
          view = service.queryCase(plan.appId, receipt.id);
        } while ("WAIT".equals(view.status) && System.currentTimeMillis() < end);
        assertEquals(mode, view.status);
        assertEquals(!"MATCH".equals(mode), service.queryFinding(plan.appId, receipt.id) != null);
      }
    }
  }
  /** 算子目录复用 Bearer 身份，非管理员不能读取平台目录。 */
  @Test
  public void operatorCatalogUsesPlatformAuthorization() throws Exception {
    Map<String, String> tokens = new HashMap<>();
    tokens.put("admin", "admin-catalog-token");
    tokens.put("app", "app-catalog-token");
    org.springframework.test.web.servlet.MockMvc mvc =
        MockMvcBuilders.standaloneSetup(
                new OperatorCatalogController(new RuleOperatorRegistry().freeze()))
            .setControllerAdvice(new ValidationExceptionHandler())
            .addFilters(new BearerAuthenticationFilter(tokens))
            .build();
    assertEquals(
        401,
        mvc.perform(MockMvcRequestBuilders.post("/operators"))
            .andReturn()
            .getResponse()
            .getStatus());
    assertEquals(
        403,
        mvc.perform(
                MockMvcRequestBuilders.post("/operators")
                    .header("Authorization", "Bearer app-catalog-token"))
            .andReturn()
            .getResponse()
            .getStatus());
    org.springframework.mock.web.MockHttpServletResponse response =
        mvc.perform(
                MockMvcRequestBuilders.post("/operators")
                    .header("Authorization", "Bearer admin-catalog-token"))
            .andReturn()
            .getResponse();
    assertEquals(200, response.getStatus());
    assertEquals(22, Json.read(response.getContentAsString(), JsonNode.class).size());
  }
  /** 用真实服务启动入口验证目录已导出，避免只在 MockMvc 中注册而线上路由缺失。 */
  @Test
  public void applicationExportsOperatorCatalog() throws Exception {
    try (org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext context =
        (org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext)
            new org.springframework.boot.builder.SpringApplicationBuilder(ServerApplication.class)
                .run(
                    "--server.port=0",
                    "--server.address=127.0.0.1",
                    "--validation.server.jdbc-url=jdbc:h2:mem:catalog-"
                        + UUID.randomUUID()
                        + ";DB_CLOSE_DELAY=-1",
                    "--validation.server.tokens.admin=admin-catalog-token")) {
      String address = "http://127.0.0.1:" + context.getWebServer().getPort();
      JsonNode catalog =
          new HttpJsonClient(address, "admin-catalog-token", 5000)
              .post("/operators", Collections.emptyMap(), JsonNode.class);
      assertEquals(22, catalog.size());
    }
  }
}
