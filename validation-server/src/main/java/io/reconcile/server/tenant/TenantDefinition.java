package io.reconcile.server.tenant;
/** 一个租户的物理存储、身份与运行资源配置；配置修改需要重启，避免任务迁移中途串库。 */
public final class TenantDefinition {
  /** 此租户独立 JDBC 库地址，禁止与另一租户复用同一物理库。 */
  private String jdbcUrl = null;
  /** 读取此租户独立 JDBC 库地址，禁止与另一租户复用同一物理库。 */
  public String getJdbcUrl() {
    return jdbcUrl;
  }
  /** 配置此租户独立 JDBC 库地址，禁止与另一租户复用同一物理库。 */
  public void setJdbcUrl(String value) {
    jdbcUrl = value;
  }
  /** 数据库账号。 */
  private String dbUser = "";
  /** 读取数据库账号。 */
  public String getDbUser() {
    return dbUser;
  }
  /** 配置数据库账号。 */
  public void setDbUser(String value) {
    dbUser = value;
  }
  /** 数据库密码，仅从私有配置注入。 */
  private String dbPassword = "";
  /** 读取数据库密码，仅从私有配置注入。 */
  public String getDbPassword() {
    return dbPassword;
  }
  /** 配置数据库密码，仅从私有配置注入。 */
  public void setDbPassword(String value) {
    dbPassword = value;
  }
  /** 显式初始化空库；默认关闭，不改动已有数据。 */
  private boolean initializeSchema = false;
  /** 读取显式初始化空库；默认关闭，不改动已有数据。 */
  public boolean getInitializeSchema() {
    return initializeSchema;
  }
  /** 配置显式初始化空库；默认关闭，不改动已有数据。 */
  public void setInitializeSchema(boolean value) {
    initializeSchema = value;
  }
  /** 显式初始化时使用的 DDL 资源。 */
  private String schema = "/schema-mysql.sql";
  /** 读取显式初始化时使用的 DDL 资源。 */
  public String getSchema() {
    return schema;
  }
  /** 配置显式初始化时使用的 DDL 资源。 */
  public void setSchema(String value) {
    schema = value;
  }
  /** 租户最大数据库连接数。 */
  private int poolSize = 8;
  /** 读取租户最大数据库连接数。 */
  public int getPoolSize() {
    return poolSize;
  }
  /** 配置租户最大数据库连接数。 */
  public void setPoolSize(int value) {
    poolSize = value;
  }
  /** 租户独立规则执行线程数。 */
  private int workerThreads = 2;
  /** 读取租户独立规则执行线程数。 */
  public int getWorkerThreads() {
    return workerThreads;
  }
  /** 配置租户独立规则执行线程数。 */
  public void setWorkerThreads(int value) {
    workerThreads = value;
  }
  /** 本节点租户接收速率上限，集群总限额需外部网关协调。 */
  private int ingestQps = 1000;
  /** 读取本节点租户接收速率上限，集群总限额需外部网关协调。 */
  public int getIngestQps() {
    return ingestQps;
  }
  /** 配置本节点租户接收速率上限，集群总限额需外部网关协调。 */
  public void setIngestQps(int value) {
    ingestQps = value;
  }
  /** 本节点租户同时执行的入口请求上限。 */
  private int maxConcurrent = 16;
  /** 读取本节点租户同时执行的入口请求上限。 */
  public int getMaxConcurrent() {
    return maxConcurrent;
  }
  /** 配置本节点租户同时执行的入口请求上限。 */
  public void setMaxConcurrent(int value) {
    maxConcurrent = value;
  }
  /** 认证主体到租户内部身份映射，管理员显式映射为 admin。 */
  private java.util.Map<String, String> principals = new java.util.LinkedHashMap<>();
  /** 读取认证主体到租户内部身份映射，管理员显式映射为 admin。 */
  public java.util.Map<String, String> getPrincipals() {
    return principals;
  }
  /** 配置认证主体到租户内部身份映射，管理员显式映射为 admin。 */
  public void setPrincipals(java.util.Map<String, String> value) {
    principals = value;
  }
  /** 允许的场景归属应用；为空时不额外收窄租户内应用。 */
  private java.util.Set<String> appIds = new java.util.LinkedHashSet<>();
  /** 读取允许的场景归属应用；为空时不额外收窄租户内应用。 */
  public java.util.Set<String> getAppIds() {
    return appIds;
  }
  /** 配置允许的场景归属应用；为空时不额外收窄租户内应用。 */
  public void setAppIds(java.util.Set<String> value) {
    appIds = value;
  }
}
