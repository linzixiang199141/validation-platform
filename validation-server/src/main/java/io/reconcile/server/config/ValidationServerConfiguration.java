package io.reconcile.server.config;

import com.zaxxer.hikari.HikariDataSource;
import io.reconcile.api.model.Models.ExecutorType;
import io.reconcile.server.controller.ConsoleController;
import io.reconcile.server.controller.VueConsoleController;
import io.reconcile.server.schedule.PlatformScheduleTransport;
import io.reconcile.server.schedule.PlatformWorker;
import io.reconcile.server.schedule.RpcTaskDispatcher;
import io.reconcile.server.schedule.SchedulingMode;
import io.reconcile.server.service.ManagedDesignService;
import io.reconcile.server.service.ObservabilityService;
import io.reconcile.server.service.ValidationService;
import io.reconcile.store.Database;
import io.reconcile.web.config.ValidationJsonConfiguration;
import io.reconcile.web.exception.ValidationExceptionHandler;
import io.reconcile.web.security.BearerAuthenticationFilter;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.*;

/** 平台 Spring Boot 装配。创建平台数据源、MyBatis-Plus 存储和异步规则调度器。 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(ValidationServerProperties.class)
@Import({
  io.reconcile.server.lifecycle.LifecycleConfiguration.class,
  ValidationExceptionHandler.class,
  ValidationService.class,
  io.reconcile.server.notification.NotificationConfiguration.class,
  ObservabilityService.class,
  io.reconcile.server.service.WorkOperationsService.class,
  ManagedDesignService.class,
  ValidationJsonConfiguration.class,
  io.reconcile.server.tenant.TenantServerConfiguration.class,
  RuleOperatorConfiguration.class,
  io.reconcile.server.monitoring.PlatformMonitoringConfiguration.class
})
public class ValidationServerConfiguration {
  /** 构造平台池化数据源，连接参数来自部署配置，容器关闭时释放。 */
  @org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(
      name = "validation.server.tenancy.enabled",
      havingValue = "false",
      matchIfMissing = true)
  @Bean(destroyMethod = "close")
  public HikariDataSource platformDataSource(ValidationServerProperties p) {
    HikariDataSource ds = new HikariDataSource();
    ds.setJdbcUrl(p.getJdbcUrl());
    ds.setUsername(p.getDbUser());
    ds.setPassword(p.getDbPassword());
    ds.setMaximumPoolSize(16);
    ds.setPoolName("validation-platform");
    return ds;
  }

  /** 创建 MyBatis-Plus 存储入口并按显式配置初始化本地 DDL。 */
  @org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(
      name = "validation.server.tenancy.enabled",
      havingValue = "false",
      matchIfMissing = true)
  @Bean
  public Database platformDatabase(
      @Qualifier("platformDataSource") javax.sql.DataSource ds,
      ValidationServerProperties p,
      io.reconcile.store.archive.ArchiveStorage archive,
      io.reconcile.server.lifecycle.LifecycleProperties lifecycle) {
    Database db = new Database(ds);
    if (p.getInitializeSchema()) db.initialize(p.getSchema());
    db.configureArchive(archive, lifecycle.getNamespace());
    return db;
  }

  /** 创建平台异步调度器，平台规则默认本地执行，远程适配仅显式配置时注册。 */
  @org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(
      name = "validation.server.tenancy.enabled",
      havingValue = "false",
      matchIfMissing = true)
  @Bean(initMethod = "start", destroyMethod = "close")
  public PlatformWorker platformWorker(
      @Qualifier("platformDatabase") Database db,
      ValidationService service,
      ValidationServerProperties p,
      io.reconcile.engine.operator.RuleOperatorRegistry operators,
      org.springframework.context.ApplicationContext context) {
    PlatformScheduleTransport transport = null;
    if (p.getSchedulingMode() == SchedulingMode.ROCKETMQ) {
      java.util.Map<String, PlatformScheduleTransport> transports =
          context.getBeansOfType(PlatformScheduleTransport.class);
      if (transports.size() != 1)
        throw new IllegalStateException(
            "ROCKETMQ scheduling requires exactly one PlatformScheduleTransport bean");
      transport = transports.values().iterator().next();
    }
    PlatformWorker worker =
        new PlatformWorker(db, service, operators, transport)
            .retryPolicy(p.getWorkRetry().toPolicy())
            .scheduling(p.getWorkScheduling());
    context
        .getBeansOfType(io.reconcile.engine.spi.RuleExecutor.class)
        .forEach((name, executor) -> worker.registerRule(name, executor));
    if (!p.getExecutorTokens().isEmpty()) {
      worker.register(ExecutorType.RPC, new RpcTaskDispatcher(service, p.getExecutorTokens()));
      worker.register(ExecutorType.REMOTE, new RpcTaskDispatcher(service, p.getExecutorTokens()));
    }
    return worker;
  }

  /** 注册容器关闭回调以停止平台后台执行线程。 */
  @org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(
      name = "validation.server.tenancy.enabled",
      havingValue = "false",
      matchIfMissing = true)
  @Bean
  public org.springframework.context.ApplicationListener<
          org.springframework.context.event.ContextClosedEvent>
      validationPlatformShutdown(PlatformWorker worker) {
    return event -> worker.close();
  }

  /** 为平台 HTTP 路由安装统一认证过滤器。 */
  @Bean
  public FilterRegistrationBean<BearerAuthenticationFilter> platformAuthentication(
      ValidationServerProperties p) {
    FilterRegistrationBean<BearerAuthenticationFilter> bean = new FilterRegistrationBean<>();
    // 两套工作台共用身份校验，仅将各自精确静态清单合并公开。
    java.util.Set<String> publicAssets =
        new java.util.LinkedHashSet<>(ConsoleController.PUBLIC_ASSETS);
    publicAssets.addAll(VueConsoleController.PUBLIC_ASSETS);
    publicAssets.addAll(io.reconcile.server.controller.ContractController.PUBLIC_ASSETS);
    // TODO(IDENTITY_PROVIDER): 工作台登录后续接OIDC 身份提供方，使用可信员工身份；当前令牌仅用于本地联调。
    // TODO(ACCESS_CONTROL): 人员访问与应用上报分开认证；业务SDK不能复用管理员或员工登录凭据。
    bean.setFilter(new BearerAuthenticationFilter(p.getTokens(), publicAssets));
    bean.addUrlPatterns("/*");
    bean.setOrder(-100);
    return bean;
  }
  /** 防止只打开协议开关却遗漏适配依赖，启动时明确反馈装配错误。 */
  @Bean
  public org.springframework.beans.factory.SmartInitializingSingleton requiredIngressModules(
      org.springframework.core.env.Environment environment,
      org.springframework.context.ApplicationContext context) {
    return () -> {
      for (String protocol :
          java.util.Arrays.asList("dubbo", "grpc", "thrift", "sofa", "brpc", "tars")) {
        if (environment.getProperty(
                "validation.server.ingress." + protocol + ".enabled", Boolean.class, false)
            && !context.containsBean(protocol + "EvidenceServer")) {
          throw new IllegalStateException(
              "Enabled ingress requires server adapter module: " + protocol);
        }
      }
    };
  }
}
