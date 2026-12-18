package io.reconcile.server.tenant;

import com.zaxxer.hikari.HikariDataSource;
import io.reconcile.engine.operator.RuleOperatorRegistry;
import io.reconcile.server.schedule.*;
import io.reconcile.server.service.ValidationService;
import io.reconcile.store.Database;
import java.util.*;

/** 物理数据库与计算资源所有者；同一租户所有表和任务固定使用同一个资源实例。 */
public final class TenantResources implements AutoCloseable {
  /** 租户数据库固定映射。 */
  private final Map<String, Database> databases = new LinkedHashMap<>();
  /** 自有数据库连接池。 */
  private final List<HikariDataSource> pools = new ArrayList<>();
  /** 自有后台处理器。 */
  private final Map<String, PlatformWorker> workers = new LinkedHashMap<>();
  /** 各租户固定业务入口。 */
  private final Map<String, ValidationService> services = new LinkedHashMap<>();
  /** 手工创建的租户 Worker 服务也使用平台共享指标。 */
  private io.reconcile.server.monitoring.PlatformMetrics metrics =
      io.reconcile.server.monitoring.PlatformMetrics.DISABLED;
  /** 创建 Worker 前由部署配置装配共享注册表。 */
  public void setOperationalMetrics(io.reconcile.server.monitoring.PlatformMetrics metrics) {
    if (!workers.isEmpty())
      throw new IllegalStateException("Configure metrics before tenant workers");
    this.metrics = java.util.Objects.requireNonNull(metrics, "metrics");
  }
  /** 在创建任何租户Worker前配置通知渠道，避免后台结果绕过登记。 */
  private io.reconcile.server.notification.NotificationRegistry notificationRegistry;
  /** 仅部署时装配，禁止运行时修改。 */
  public synchronized void setNotificationRegistry(
      io.reconcile.server.notification.NotificationRegistry registry) {
    if (!workers.isEmpty())
      throw new IllegalStateException("Configure notifications before workers");
    notificationRegistry = registry;
  }
  /** 所有租户新建Worker共用部署级不可变重试预算；各队列次数仍分别计数。 */
  private WorkRetryPolicy retryPolicy = WorkRetryPolicy.DEFAULT;
  /** 每个租户库分别应用相同部署分工；线程池仍按租户独立创建。 */
  private WorkSchedulingOptions scheduling = new WorkSchedulingOptions();
  /** 创建任何租户 Worker 前冻结调度配置。 */
  public synchronized void setScheduling(WorkSchedulingOptions options) {
    if (!workers.isEmpty())
      throw new IllegalStateException("Configure scheduling before tenant workers");
    scheduling = Objects.requireNonNull(options).snapshot();
  }
  /** 创建任何Worker之前配置，同时覆盖MYSQL和RocketMQ租户装配。 */
  public synchronized void setRetryPolicy(WorkRetryPolicy policy) {
    if (!workers.isEmpty())
      throw new IllegalStateException("Configure retry before tenant workers");
    retryPolicy = java.util.Objects.requireNonNull(policy);
  }
  /** 所有初始化均显式配置；部分失败时回收已创建资源。 */
  public TenantResources(TenantProperties properties) {
    Set<String> urls = new HashSet<>();
    try {
      properties
          .getTenants()
          .forEach(
              (id, d) -> {
                if (d.getJdbcUrl() == null
                    || !urls.add(databaseIdentity(d.getJdbcUrl()))
                    || d.getPoolSize() < 1
                    || d.getPoolSize() > 256)
                  throw new IllegalArgumentException(
                      "Distinct tenant databases and bounded pools required");
                HikariDataSource ds = new HikariDataSource();
                pools.add(ds);
                ds.setJdbcUrl(d.getJdbcUrl());
                ds.setUsername(d.getDbUser());
                ds.setPassword(d.getDbPassword());
                ds.setMaximumPoolSize(d.getPoolSize());
                ds.setMinimumIdle(0);
                ds.setConnectionTimeout(3000);
                ds.setPoolName("tenant-" + id);
                Database db = new Database(ds);
                if (d.getInitializeSchema()) db.initialize(d.getSchema());
                else db.requireFlatSchema();
                databases.put(id, db);
              });
    } catch (RuntimeException e) {
      close();
      throw e;
    }
  }
  /** 规范化常见 URL 别名和连接参数，防止同库使用不同参数被误认为两个租户库。 MySQL 代理/域名是否指向同一后端仍由部署层保证，平台不探测其他数据库。 */
  private static String databaseIdentity(String url) {
    String base = url.split("[?;]", 2)[0];
    if (base.startsWith("jdbc:mysql://")) {
      try {
        java.net.URI u = java.net.URI.create(base.substring(5));
        String host = u.getHost();
        if (host == null || u.getPath() == null || u.getPath().length() < 2)
          throw new IllegalArgumentException("Explicit MySQL database required");
        return "mysql://"
            + java.net.InetAddress.getByName(host).getHostAddress()
            + ":"
            + (u.getPort() < 0 ? 3306 : u.getPort())
            + u.getPath();
      } catch (java.net.UnknownHostException e) {
        throw new IllegalArgumentException("Tenant database host unavailable", e);
      }
    }
    if (base.startsWith("jdbc:h2:mem:")) return base;
    throw new IllegalArgumentException(
        "Tenant storage currently supports explicit MySQL and H2 memory databases");
  }
  /** 启动时逐租户绑定同一个存储适配器，地址命名空间严格使用可信租户ID。 */
  public void configureArchives(io.reconcile.store.archive.ArchiveStorage storage) {
    databases.forEach((tenant, db) -> db.configureArchive(storage, tenant));
  }
  /** 提供路由数据库，覆盖所有现有 Mapper/XML 的管理、查询和写入入口。 */
  public Database routingDatabase() {
    return new Database(databases);
  }
  /** 每个租户固定数据库，不依赖请求线程的上下文。 */
  public Database database(String tenant) {
    Database db = databases.get(tenant);
    if (db == null) throw new IllegalArgumentException("Unknown tenant");
    return db;
  }
  /** 创建租户专属 Worker。消息调度时传入此租户独立 transport；普通模式为空。 */
  public synchronized PlatformWorker configureWorker(
      String tenant,
      int threads,
      RuleOperatorRegistry operators,
      PlatformScheduleTransport transport) {
    if (workers.containsKey(tenant))
      throw new IllegalStateException("Tenant worker already configured");
    ValidationService service =
        new ValidationService(
            database(tenant),
            System::currentTimeMillis,
            transport == null ? SchedulingMode.MYSQL : SchedulingMode.ROCKETMQ);
    service.setOperationalMetrics(metrics);
    if (notificationRegistry != null)
      service.setNotifications(
          new io.reconcile.server.notification.NotificationService(
              database(tenant), notificationRegistry, System::currentTimeMillis));
    PlatformWorker worker =
        new PlatformWorker(database(tenant), service, operators, transport, threads, tenant)
            .retryPolicy(retryPolicy)
            .scheduling(scheduling);
    workers.put(tenant, worker);
    services.put(tenant, service);
    return worker;
  }
  /** 获取供固定 Topic 调用的租户服务。 */
  public ValidationService service(String tenant) {
    ValidationService s = services.get(tenant);
    if (s == null) throw new IllegalStateException("Tenant worker not configured");
    return s;
  }
  /** 获取租户后台入口。 */
  public PlatformWorker worker(String tenant) {
    return workers.get(tenant);
  }
  /** 先停止后台，再释放数据库连接。 */
  public synchronized void close() {
    workers.values().forEach(PlatformWorker::close);
    workers.clear();
    pools.forEach(HikariDataSource::close);
    pools.clear();
  }
}
