package io.reconcile.server.notification;

import io.reconcile.server.config.ValidationServerProperties;
import io.reconcile.server.monitoring.PlatformMetrics;
import io.reconcile.server.tenant.*;
import io.reconcile.store.Database;
import java.util.*;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.*;

/** 通知模块装配；通过同一配置同时支持单租户与独立租户资源，不依赖业务SDK。 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(NotificationProperties.class)
public class NotificationConfiguration {
  /** 内置通用Webhook。扩展渠道另行声明NotificationChannel Bean。 */
  @Bean
  public WebhookNotificationChannel webhookNotificationChannel() {
    return new WebhookNotificationChannel();
  }
  /** 冻结所有已配置渠道。 */
  @Bean
  public NotificationRegistry notificationRegistry(
      NotificationProperties p, List<NotificationChannel> channels) {
    return new NotificationRegistry(p, channels);
  }
  /** HTTP路由用服务同时被ValidationService作为事务内登记入口使用。 */
  @Bean
  public NotificationService notificationService(
      @Qualifier("platformDatabase") Database db, NotificationRegistry registry) {
    return new NotificationService(db, registry, System::currentTimeMillis);
  }
  /** 启用时为每个租户创建独立发送器；启动失败时释放已建资源。 */
  @Bean(initMethod = "start", destroyMethod = "close")
  public Runtime notificationRuntime(
      @Qualifier("platformDatabase") Database db,
      NotificationRegistry registry,
      NotificationProperties p,
      ValidationServerProperties server,
      PlatformMetrics metrics,
      org.springframework.context.ApplicationContext context) {
    List<NotificationWorker> workers = new ArrayList<>();
    if (registry.enabled()) {
      if (context
          .getEnvironment()
          .getProperty("validation.server.tenancy.enabled", Boolean.class, false)) {
        TenantResources resources = context.getBean(TenantResources.class);
        TenantProperties tenants = context.getBean(TenantProperties.class);
        tenants
            .getTenants()
            .forEach(
                (id, t) -> {
                  Database fixed = resources.database(id);
                  checkSchema(fixed);
                  workers.add(
                      new NotificationWorker(
                          id,
                          fixed,
                          registry,
                          server.getWorkRetry().toPolicy(),
                          System::currentTimeMillis,
                          metrics));
                });
      } else {
        checkSchema(db);
        workers.add(
            new NotificationWorker(
                "default",
                db,
                registry,
                server.getWorkRetry().toPolicy(),
                System::currentTimeMillis,
                metrics));
      }
    }
    return new Runtime(workers, p.getPollMs());
  }
  /** 部署开启通知前验证3张表和持久工作均可读，缺表直接启动失败。 */
  private static void checkSchema(Database db) {
    db.read(
        c -> {
          for (String table :
              Arrays.asList(
                  "notification_subscription",
                  "notification_delivery",
                  "notification_event",
                  "durable_work")) {
            try (java.sql.Statement s = c.createStatement();
                java.sql.ResultSet r = s.executeQuery("SELECT 1 FROM " + table + " WHERE 1=0")) {}
          }
          return null;
        });
  }
  /** 容器持有的通知生命周期；与规则Worker分开关闭。 */
  public static final class Runtime implements AutoCloseable {
    /** 所有固定租户发送器。 */
    private final List<NotificationWorker> workers;
    /** 串行轮询间隔毫秒。 */
    private final long pollMs;
    /** 保存已完整校验的部署资源。 */
    public Runtime(List<NotificationWorker> w, long p) {
      workers = w;
      pollMs = p;
    }
    /** 启动发送线程。 */
    public void start() {
      workers.forEach(w -> w.start(pollMs));
    }
    /** 关闭全部自有线程。 */
    public void close() {
      workers.forEach(NotificationWorker::close);
    }
  }
}
