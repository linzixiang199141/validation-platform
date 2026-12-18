package io.reconcile;

import static org.junit.Assert.*;

import io.reconcile.api.model.Models.*;
import io.reconcile.api.support.Json;
import io.reconcile.engine.model.ValidationContext;
import io.reconcile.engine.spi.EvidenceProvider;
import io.reconcile.engine.spi.RuleValidator;
import io.reconcile.store.Database;
import io.reconcile.web.security.BearerAuthenticationFilter;
import io.reconcile.worker.SceneValidationService;
import io.reconcile.worker.ValidatorRegistry;
import io.reconcile.worker.spring.ValidationRule;
import io.reconcile.worker.spring.ValidationSdkConfiguration;
import io.reconcile.worker.transport.ReportTransport;
import java.util.*;
import org.junit.Test;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.context.annotation.*;
import org.springframework.core.env.MapPropertySource;
import org.springframework.mock.web.*;

public class SpringIntegrationTest {
  @ValidationRule(appId = "app", sceneId = "LIMIT", validatorId = "decision")
  public static class ProxiedRule implements RuleValidator, EvidenceProvider {
    public com.fasterxml.jackson.databind.JsonNode collect(ValidationContext c) {
      return Json.tree(Collections.singletonMap("snapshot", "db-record"));
    }

    public CheckResult validate(ValidationContext c) {
      return CheckResult.of(c.check.checkId, CheckStatus.PASS, "OK");
    }
  }

  @Configuration(proxyBeanMethods = false)
  @Import(ValidationSdkConfiguration.class)
  static class SdkApplication {
    @Bean
    public RuleValidator customRule() {
      ProxyFactory factory = new ProxyFactory(new ProxiedRule());
      factory.setInterfaces(RuleValidator.class, EvidenceProvider.class);
      return (RuleValidator) factory.getProxy();
    }

    /** 记录直接发送次数，验证无需定时刷新即可收到报告。 */
    @Bean
    public java.util.concurrent.atomic.AtomicInteger reportCalls() {
      return new java.util.concurrent.atomic.AtomicInteger();
    }

    @Bean
    public ReportTransport reportTransport(java.util.concurrent.atomic.AtomicInteger reportCalls) {
      return r -> {
        reportCalls.incrementAndGet();
        return new Receipt(r.taskId, "ACCEPTED");
      };
    }
  }

  @Test
  public void workerRegistersProxyAndReportsWithoutLocalMessageTable() {
    AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
    Map<String, Object> settings = new HashMap<>();
    settings.put("validation.sdk.enabled", "true");
    settings.put(
        "validation.sdk.jdbc-url",
        "jdbc:h2:mem:spring-sdk-" + UUID.randomUUID() + ";DB_CLOSE_DELAY=-1");
    context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("test", settings));
    context.register(SdkApplication.class);
    context.refresh();
    com.zaxxer.hikari.HikariDataSource dataSource =
        context.getBean("validationSdkDataSource", com.zaxxer.hikari.HikariDataSource.class);
    try {
      ValidatorRegistry registry = context.getBean(ValidatorRegistry.class);
      assertSame(
          context.getBean("customRule"), registry.find("app", "LIMIT", "decision").validator);
      assertNotNull(registry.find("app", "LIMIT", "decision").provider);
      assertNull(registry.find("app", "OTHER", "decision"));
      ValidationTask task = new ValidationTask();
      task.taskId = "spring-task";
      task.caseId = "spring-case";
      task.appId = "app";
      task.sceneId = "LIMIT";
      task.deadlineAt = System.currentTimeMillis() + 5000;
      CheckSpec check = new CheckSpec();
      check.checkId = "decision";
      check.validatorId = "decision";
      task.checks.add(check);
      Database db = context.getBean("validationSdkDatabase", Database.class);
      assertEquals(
          Integer.valueOf(0),
          new org.springframework.jdbc.core.JdbcTemplate(dataSource)
              .queryForObject(
                  "SELECT COUNT(*) FROM INFORMATION_SCHEMA.TABLES WHERE TABLE_NAME='DURABLE_WORK'",
                  Integer.class));
      ValidationReport report = context.getBean(SceneValidationService.class).execute(task);
      assertEquals(1, context.getBean(java.util.concurrent.atomic.AtomicInteger.class).get());
      assertFalse(context.containsBean("evidenceClient"));
      assertFalse(context.containsBean("sdkRuntime"));
      assertEquals(CheckStatus.PASS, report.checks.get(0).status);
      assertEquals("db-record", report.checks.get(0).evidence.path("snapshot").asText());
      assertEquals(
          "DONE",
          db.tx(
              c ->
                  db.mapper(io.reconcile.store.mapper.PlatformSqlMapper.class)
                      .selectSdkExecutionState(task.taskId)));
    } finally {
      context.close();
    }
    assertTrue(dataSource.isClosed());
  }

  @Test
  public void unconfiguredSdkIsNotActivatedByClasspathPresence() {
    try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
      context.register(ValidationSdkConfiguration.class);
      context.refresh();
      assertTrue(context.getBeansOfType(SceneValidationService.class).isEmpty());
    }
  }

  @Test
  public void springFilterRejectsMissingAuthAndOversizedBodies() throws Exception {
    BearerAuthenticationFilter filter =
        new BearerAuthenticationFilter(Collections.singletonMap("app", "spring-test-token"));
    MockHttpServletRequest request = new MockHttpServletRequest("POST", "/validate");
    MockHttpServletResponse response = new MockHttpServletResponse();
    filter.doFilter(request, response, new MockFilterChain());
    assertEquals(401, response.getStatus());
    request = new MockHttpServletRequest("POST", "/validate");
    request.addHeader("Authorization", "Bearer spring-test-token");
    request.setContent(new byte[2 * 1024 * 1024 + 1]);
    response = new MockHttpServletResponse();
    filter.doFilter(request, response, new MockFilterChain());
    assertEquals(413, response.getStatus());
  }

  @Test
  public void springFilterPreservesBodyAndAuthenticatedIdentity() throws Exception {
    BearerAuthenticationFilter filter =
        new BearerAuthenticationFilter(Collections.singletonMap("app", "spring-test-token"));
    MockHttpServletRequest request = new MockHttpServletRequest("POST", "/validate");
    request.addHeader("Authorization", "Bearer spring-test-token");
    request.setContent("{\"id\":1}".getBytes("UTF-8"));
    filter.doFilter(
        request,
        new MockHttpServletResponse(),
        (r, s) -> {
          assertEquals("app", r.getAttribute(BearerAuthenticationFilter.PRINCIPAL));
          assertEquals("{\"id\":1}", r.getReader().readLine());
        });
  }
}
