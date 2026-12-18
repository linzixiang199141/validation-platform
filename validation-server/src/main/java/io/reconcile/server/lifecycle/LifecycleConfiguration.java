package io.reconcile.server.lifecycle;

import io.reconcile.api.security.TenantContext;
import io.reconcile.server.monitoring.PlatformMetrics;
import io.reconcile.server.service.ValidationService;
import io.reconcile.server.tenant.*;
import io.reconcile.store.Database;
import io.reconcile.store.archive.*;
import java.nio.file.Paths;
import java.util.*;
import java.util.concurrent.*;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.*;

/** 独立生命周期线程，按租户隔离；不依赖业务SDK，不引入任何业务数据库表。 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(LifecycleProperties.class)
public class LifecycleConfiguration {
  /** 平台可用自定义ArchiveStorage Bean替换文件实现；即使停止迁移，详情回读仍需此Bean。 */
  @Bean
  @ConditionalOnMissingBean(ArchiveStorage.class)
  public ArchiveStorage archiveStorage(LifecycleProperties p) {
    p.validate();
    return new FileArchiveStorage(
        Paths.get(p.getDirectory()), p.getMaxEntryBytes(), p.getMaxBatchBytes());
  }
  /** 在全部单例准备完后启动，关闭时中断后续轮次；每租户两类任务互不阻塞。 */
  @Bean(destroyMethod = "close")
  public Runtime lifecycleRuntime(
      @Qualifier("platformDatabase") Database db,
      LifecycleProperties p,
      PlatformMetrics metrics,
      org.springframework.context.ApplicationContext context) {
    List<Runtime.Job> jobs = new ArrayList<>();
    if (context
        .getEnvironment()
        .getProperty("validation.server.tenancy.enabled", Boolean.class, false)) {
      TenantResources resources = context.getBean(TenantResources.class);
      context
          .getBean(TenantProperties.class)
          .getTenants()
          .forEach((id, t) -> jobs.add(new Runtime.Job(id, resources.database(id), p, metrics)));
    } else jobs.add(new Runtime.Job(null, db, p, metrics));
    return new Runtime(jobs, p, metrics);
  }
  /** 容器持有的有界后台运行时；单轮后固定等待，避免慢轮次积累触发次数。 */
  public static final class Runtime
      implements AutoCloseable, org.springframework.beans.factory.SmartInitializingSingleton {
    /** 日志不包含采集正文。 */
    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(Runtime.class);
    /** 租户任务及固定数据库。 */
    private final List<Job> jobs;
    /** 部署配置。 */
    private final LifecycleProperties policy;
    /** 异常监控。 */
    private final PlatformMetrics metrics;
    /** 自有线程，租户之间不共用执行队列。 */
    private final List<ScheduledExecutorService> pools = new ArrayList<>();
    /** 固定租户任务组合。 */
    static final class Job {
      /** 可信租户ID，单租户为空。 */
      final String tenant;
      /** 冷热迁移服务。 */
      final LifecycleService archive;
      /** 低频到期检查。 */
      final DeadlineCompensator compensation;
      /** 用固定数据库创建服务，通知由实际ValidationService装配，运行前设置。 */
      Job(String tenant, Database db, LifecycleProperties p, PlatformMetrics m) {
        this.tenant = tenant;
        archive = new LifecycleService(db, p, m);
        ValidationService service = new ValidationService(db, System::currentTimeMillis);
        compensation = new DeadlineCompensator(db, service, p, m);
        this.service = service;
      }
      /** 补偿产生异常应使用统一通知登记。 */
      final ValidationService service;
    }
    /** 保存容器资源并绑定通知，禁止单独绕过通知流程。 */
    Runtime(List<Job> jobs, LifecycleProperties policy, PlatformMetrics metrics) {
      this.jobs = jobs;
      this.policy = policy;
      this.metrics = metrics;
    }
    /** 应用上下文注入现有通知注册表及路由数据库。 */
    @org.springframework.beans.factory.annotation.Autowired
    void configureNotifications(
        io.reconcile.server.notification.NotificationRegistry registry,
        @Qualifier("platformDatabase") Database db) {
      for (Job job : jobs) {
        job.service.setOperationalMetrics(metrics);
        job.service.setNotifications(
            new io.reconcile.server.notification.NotificationService(
                db, registry, System::currentTimeMillis));
      }
    }
    /** 默认关闭不会启动任何线程；每种任务有单独定时器，无无限排队。 */
    public void afterSingletonsInstantiated() {
      for (Job job : jobs) {
        if (policy.getEnabled())
          start(
              job,
              () -> job.archive.runOnce(System.currentTimeMillis()),
              policy.getPollMs(),
              "archive");
        if (policy.getCompensationEnabled())
          start(
              job,
              () -> job.compensation.runOnce(System.currentTimeMillis()),
              policy.getCompensationIntervalMs(),
              "compensation");
      }
    }
    /** 固定延迟调度，每次显式建立租户上下文并恢复；异常不取消后续轮次。 */
    private void start(Job job, Runnable task, long interval, String name) {
      ScheduledExecutorService pool =
          Executors.newSingleThreadScheduledExecutor(
              r -> {
                Thread t = new Thread(r, "lifecycle-" + name + "-" + job.tenant);
                t.setDaemon(true);
                return t;
              });
      pools.add(pool);
      pool.scheduleWithFixedDelay(
          () -> {
            try {
              if (job.tenant == null) task.run();
              else
                try (TenantContext ignored = TenantContext.open(job.tenant)) {
                  task.run();
                }
            } catch (RuntimeException e) {
              metrics.work(PlatformMetrics.WorkEvent.SCHEDULER_ERROR);
              LOG.error("Lifecycle {} failed for tenant {}", name, job.tenant, e);
            }
          },
          interval,
          interval,
          TimeUnit.MILLISECONDS);
    }
    /** 停止后续轮次；运行中事务遵循提交/回滚，归档半成品不会清空在线数据。 */
    public void close() {
      pools.forEach(ExecutorService::shutdownNow);
    }
  }
}
