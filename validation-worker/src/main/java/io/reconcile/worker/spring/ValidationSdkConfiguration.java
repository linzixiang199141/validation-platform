package io.reconcile.worker.spring;

import com.zaxxer.hikari.HikariDataSource;
import io.reconcile.store.Database;
import io.reconcile.worker.SceneValidationService;
import io.reconcile.worker.ValidatorRegistry;
import io.reconcile.worker.transport.ReportTransport;
import io.reconcile.worker.transport.RpcValidationClient;
import io.reconcile.worker.transport.ValidationReportClient;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.*;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.*;

/** 历史远程 worker 的 Boot 装配，仅用于自定义远程校验；普通采集使用 CollectionAutoConfiguration。 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "validation.sdk", name = "enabled", havingValue = "true")
@EnableConfigurationProperties(ValidationSdkProperties.class)
public class ValidationSdkConfiguration {
  /** 为可选远程 worker 创建池化数据源，普通采集 SDK 不需要此 Bean。 */
  @Bean(name = "validationSdkDataSource", destroyMethod = "close")
  @ConditionalOnMissingBean(name = "validationSdkDataSource")
  public HikariDataSource dataSource(ValidationSdkProperties p) {
    HikariDataSource ds = new HikariDataSource();
    ds.setJdbcUrl(p.getJdbcUrl());
    ds.setUsername(p.getDbUser());
    ds.setPassword(p.getDbPassword());
    ds.setMaximumPoolSize(8);
    ds.setPoolName("validation-sdk");
    return ds;
  }

  /** 为可选远程 worker 创建持久执行存储。 */
  @Bean(name = "validationSdkDatabase")
  public Database database(
      @Qualifier("validationSdkDataSource") javax.sql.DataSource ds, ValidationSdkProperties p) {
    Database db = new Database(ds);
    if (p.getInitializeSchema()) db.initialize(p.getSchema());
    return db;
  }

  /** 创建可选远程规则注册表，按应用/场景隔离。 */
  @Bean
  public ValidatorRegistry validatorRegistry() {
    return new ValidatorRegistry();
  }

  /** 发现可选远程规则 Bean 并注册代理对象。 */
  @Bean
  public SpringRuleRegistrar springRuleRegistrar(
      ApplicationContext context, ValidatorRegistry registry) {
    return new SpringRuleRegistrar(context, registry);
  }

  /** 创建可选远程 worker 到平台的报告传输通道。 */
  @Bean
  @ConditionalOnMissingBean(ReportTransport.class)
  public ReportTransport reportTransport(ValidationSdkProperties p) {
    if (p.getAppToken() == null || p.getAppToken().length() < 16)
      throw new IllegalArgumentException("validation.sdk.app-token required");
    return new RpcValidationClient(p.getPlatformUrl(), p.getAppToken(), p.getRpcTimeoutMs());
  }

  /** 创建无消息表、无扫表线程的远程报告客户端。 */
  @Bean
  public ValidationReportClient validationReportClient(ReportTransport transport) {
    return new ValidationReportClient(transport);
  }

  /** 创建带去重、超时和容量控制的可选远程规则服务。 */
  @Bean(destroyMethod = "close")
  public SceneValidationService sceneValidationService(
      ValidatorRegistry registry,
      @Qualifier("validationSdkDatabase") Database db,
      ValidationReportClient reports,
      ValidationSdkProperties p) {
    return new SceneValidationService(registry, db, reports, p.getThreads(), p.getCapacity());
  }
}
