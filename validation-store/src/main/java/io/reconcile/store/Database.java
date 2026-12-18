package io.reconcile.store;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.sql.*;
import javax.sql.DataSource;
import org.springframework.jdbc.datasource.AbstractDataSource;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DataSourceUtils;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** MyBatis-Plus 初始化与 Spring 事务边界。业务数据 SQL 使用 Mapper/XML，只有初始化 DDL 直接执行 JDBC。 */
public final class Database {
  /** 固定数据库对应的冷存储，查询路由自动跟随租户；不可配置时归档读明确失败。 */
  private io.reconcile.store.archive.ArchiveStorage archiveStorage;
  /** 非请求提供的归档命名空间。 */
  private String archiveNamespace;
  /** 服务启动时绑定；运行中不得切换到其它目录。 */
  public void configureArchive(
      io.reconcile.store.archive.ArchiveStorage storage, String namespace) {
    if (tenants != null || archiveStorage != null)
      throw new IllegalStateException("Configure each fixed database once");
    archiveStorage = java.util.Objects.requireNonNull(storage);
    archiveNamespace = java.util.Objects.requireNonNull(namespace);
  }
  /** 取得当前可信租户冷存储。 */
  public io.reconcile.store.archive.ArchiveStorage archiveStorage() {
    if (tenants != null) return routed().archiveStorage();
    if (archiveStorage == null)
      throw new IllegalStateException("Archive storage is not configured");
    return archiveStorage;
  }
  /** 取得当前可信租户命名空间。 */
  public String archiveNamespace() {
    if (tenants != null) return routed().archiveNamespace();
    if (archiveNamespace == null)
      throw new IllegalStateException("Archive namespace is not configured");
    return archiveNamespace;
  }
  /** 多租户物理数据库路由；为空时为原有单库实例。 */
  private java.util.Map<String, Database> tenants;
  /** 创建固定租户数据库集合。路由不接受 JDBC URL，不存在默认库回退。 */
  public Database(java.util.Map<String, Database> tenants) {
    if (tenants == null
        || tenants.isEmpty()
        || tenants.values().stream().anyMatch(java.util.Objects::isNull))
      throw new IllegalArgumentException("Tenant databases required");
    this.tenants = java.util.Collections.unmodifiableMap(new java.util.LinkedHashMap<>(tenants));
    this.dataSource = null;
    this.sessions = null;
    this.transactions = null;
    this.reads = null;
  }
  /** 根据认证上下文选库；未知租户在执行 SQL 前拒绝。 */
  private Database routed() {
    Database target = tenants.get(io.reconcile.api.security.TenantContext.required());
    if (target == null)
      throw new io.reconcile.api.exception.ProtocolException(403, "Unknown tenant database");
    return target;
  }
  /** 数据源连接工厂，主要用于本地测试；生产通过池化 DataSource 接入。 */
  public interface Connections {
    /** 打开连接或协议入口；调用方必须遵守所属组件的事务/认证边界。 */
    Connection open() throws SQLException;
  }

  /** 事务内数据库操作回调。允许因死锁/唯一键冲突重试，不应包含外部网络副作用。 */
  public interface Work<T> {
    /** 执行事务或后台回调；异常交给外层重试/错误处理，避免直接吞掉失败。 */
    T run(Connection c) throws Exception;
  }

  /** Spring 管理的数据源，所有 Mapper 操作复用当前事务连接。 */
  private final DataSource dataSource;
  /** MyBatis-Plus SqlSessionTemplate 复用当前 Spring 事务中的连接。 */
  private final org.mybatis.spring.SqlSessionTemplate sessions;
  /** REQUIRES_NEW 事务模板，每次数据库冲突重试建立新事务；事务回调不得发送网络请求。 */
  private final TransactionTemplate transactions;
  /** 多表只读查询使用一致性快照，避免实例状态与任务报告来自不同提交时刻。 */
  private final TransactionTemplate reads;

  /**
   * 构造Database，固定所需依赖和运行参数；MyBatis-Plus 初始化与 Spring 事务边界。业务数据 SQL 使用 Mapper/XML，只有初始化 DDL 直接执行
   * JDBC。
   */
  public Database(Connections connections) {
    this(
        new AbstractDataSource() {
          /** 获取connection 属性。 */
          @Override
          public Connection getConnection() throws SQLException {
            return connections.open();
          }

          /** 获取connection 属性。 */
          @Override
          public Connection getConnection(String user, String password) throws SQLException {
            throw new UnsupportedOperationException("Use configured credentials");
          }
        });
  }

  /**
   * 构造Database，固定所需依赖和运行参数；MyBatis-Plus 初始化与 Spring 事务边界。业务数据 SQL 使用 Mapper/XML，只有初始化 DDL 直接执行
   * JDBC。
   */
  public Database(DataSource dataSource) {
    this.dataSource = dataSource;
    try {
      com.baomidou.mybatisplus.extension.spring.MybatisSqlSessionFactoryBean factory =
          new com.baomidou.mybatisplus.extension.spring.MybatisSqlSessionFactoryBean();
      factory.setDataSource(dataSource);
      com.baomidou.mybatisplus.core.MybatisConfiguration configuration =
          new com.baomidou.mybatisplus.core.MybatisConfiguration();
      configuration.setMapUnderscoreToCamelCase(true);
      configuration.setLocalCacheScope(org.apache.ibatis.session.LocalCacheScope.STATEMENT);
      factory.setConfiguration(configuration);
      factory.setMapperLocations(
          new org.springframework.core.io.support.PathMatchingResourcePatternResolver()
              .getResources("classpath*:mapper/reconcile/*.xml"));
      sessions = new org.mybatis.spring.SqlSessionTemplate(factory.getObject());
    } catch (Exception e) {
      throw new IllegalStateException("MyBatis-Plus initialization failed", e);
    }
    this.transactions = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
    // Each retried unit must start a fresh transaction; never retry in a rollback-only outer one.
    this.transactions.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    // Writes lock the case first and must see child rows committed by the previous lock holder.
    this.transactions.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
    this.reads = new TransactionTemplate(new DataSourceTransactionManager(dataSource));
    this.reads.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    this.reads.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
    this.reads.setReadOnly(true);
  }

  /** 为本地或测试创建 DriverManager 数据源；生产传入池化 DataSource。 */
  public static Database driver(String url, String user, String password) {
    return new Database(() -> DriverManager.getConnection(url, user, password));
  }

  /** 执行独立事务；数据库死锁/唯一键竞争有限重试，回调内禁止外部网络副作用。 */
  public <T> T tx(Work<T> work) {
    if (tenants != null) return routed().tx(work);
    // Only transaction-local database work belongs in this callback: retries never repeat network
    // calls.
    for (int attempt = 0; ; attempt++) {
      try {
        return once(work, transactions);
      } catch (RuntimeException e) {
        Throwable cause = e;
        boolean retry = false;
        while (cause != null) {
          if (cause instanceof SQLException) {
            String state = ((SQLException) cause).getSQLState();
            retry =
                state != null
                    && (state.startsWith("40") || "23505".equals(state) || "23000".equals(state));
            if (retry) break;
          }
          cause = cause.getCause();
        }
        if (!retry || attempt >= 4) throw e;
      }
    }
  }

  /** 在只读一致性快照内组装多表查询结果，不能用于写入或领取任务。 */
  public <T> T read(Work<T> work) {
    if (tenants != null) return routed().read(work);
    return once(work, reads);
  }

  /** 执行一次 Spring 事务并归还连接，运行时异常触发回滚。 */
  private <T> T once(Work<T> work, TransactionTemplate template) {
    return template.execute(
        status -> {
          Connection connection = DataSourceUtils.getConnection(dataSource);
          try {
            return work.run(connection);
          } catch (RuntimeException e) {
            throw e;
          } catch (Exception e) {
            throw new IllegalStateException("Database transaction failed", e);
          } finally {
            DataSourceUtils.releaseConnection(connection, dataSource);
          }
        });
  }

  /** 执行资源中的初始化 DDL；仅用于本地演示/测试，生产使用独立迁移。 */
  public void initialize(String resource) {
    if (tenants != null)
      throw new IllegalStateException("Initialize each tenant database explicitly");
    requireFlatSchema();
    try (InputStream in = Database.class.getResourceAsStream(resource)) {
      if (in == null) throw new IllegalArgumentException("Missing schema: " + resource);
      ByteArrayOutputStream bytes = new ByteArrayOutputStream();
      byte[] b = new byte[4096];
      int n;
      while ((n = in.read(b)) != -1) bytes.write(b, 0, n);
      String sql = new String(bytes.toByteArray(), StandardCharsets.UTF_8);
      tx(
          c -> {
            for (String statement : sql.split(";")) {
              if (!statement.trim().isEmpty())
                try (Statement st = c.createStatement()) {
                  st.execute(statement);
                }
            }
            return null;
          });
    } catch (IOException e) {
      throw new IllegalStateException(e);
    }
  }

  /** 识别旧聚合结构并在任何DDL或运行期写入前拒绝混用。不会删除或自动覆盖已有数据； 旧库需离线备份及迁移到新库后切换数据源。空库可继续初始化。 */
  public void requireFlatSchema() {
    if (tenants != null) {
      tenants.values().forEach(Database::requireFlatSchema);
      return;
    }
    tx(
        c -> {
          for (String table :
              new String[] {
                "scene_plan",
                "validation_case",
                "validation_task",
                "validation_finding",
                "validation_outcome",
                "durable_work",
                "sdk_execution"
              }) {
            // JDBC metadata patterns vary by database casing. Escape underscores to match literal
            // table names.
            String escape = c.getMetaData().getSearchStringEscape();
            for (String name : new String[] {table, table.toUpperCase(java.util.Locale.ROOT)}) {
              String pattern = name.replace("_", escape + "_");
              try (ResultSet columns =
                  c.getMetaData().getColumns(c.getCatalog(), null, pattern, "%")) {
                while (columns.next()) {
                  String column =
                      columns.getString("COLUMN_NAME").toLowerCase(java.util.Locale.ROOT);
                  if (java.util.Arrays.asList("body", "task_body", "report_body").contains(column))
                    throw new IllegalStateException(
                        "Legacy aggregate schema detected: "
                            + table
                            + "."
                            + column
                            + ". Back up and migrate to a separate database before starting; no data was changed.");
                }
              }
            }
          }
          return null;
        });
  }

  /** 获取 MyBatis-Plus Mapper；所有动态值由参数绑定处理，禁止传入任意 SQL。 */
  public <T> T mapper(Class<T> type) {
    if (tenants != null)
      return type.cast(
          java.lang.reflect.Proxy.newProxyInstance(
              type.getClassLoader(),
              new Class<?>[] {type},
              (proxy, method, args) -> {
                if (method.getDeclaringClass() == Object.class) {
                  if ("toString".equals(method.getName()))
                    return "TenantMapper(" + type.getName() + ")";
                  if ("hashCode".equals(method.getName())) return System.identityHashCode(proxy);
                  return proxy == args[0];
                }
                try {
                  return method.invoke(routed().mapper(type), args);
                } catch (java.lang.reflect.InvocationTargetException e) {
                  throw e.getCause();
                }
              }));
    return sessions.getMapper(type);
  }
}
