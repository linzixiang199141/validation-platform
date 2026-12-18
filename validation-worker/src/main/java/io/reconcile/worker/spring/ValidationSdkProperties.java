package io.reconcile.worker.spring;

import java.util.*;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** 历史远程 worker 配置，不是普通采集 SDK 属性；数据库仅缓存规则、执行去重状态及结果，不存待发送消息。 */
@ConfigurationProperties(prefix = "validation.sdk")
public class ValidationSdkProperties {
  /** 对账计划所属应用/租户标识；跨应用双边使用相同值，身份另由 principal 校验。 */
  private String appId = "trade-source";

  /** 获取对账计划所属应用/租户标识；跨应用双边使用相同值，身份另由 principal 校验。 */
  public String getAppId() {
    return appId;
  }

  /** 配置对账计划所属应用/租户标识；跨应用双边使用相同值，身份另由 principal 校验。 */
  public void setAppId(String value) {
    this.appId = value;
  }

  /** 平台 HTTP 根地址；HTTP 接入由独立代理配置替代。 */
  private String platformUrl = "http://127.0.0.1:9080";

  /** 获取平台 HTTP 根地址；HTTP 接入由独立代理配置替代。 */
  public String getPlatformUrl() {
    return platformUrl;
  }

  /** 配置平台 HTTP 根地址；HTTP 接入由独立代理配置替代。 */
  public void setPlatformUrl(String value) {
    this.platformUrl = value;
  }

  /** 使用方调用平台的令牌，不输出日志。 */
  private String appToken = null;

  /** 获取使用方调用平台的令牌，不输出日志。 */
  public String getAppToken() {
    return appToken;
  }

  /** 配置使用方调用平台的令牌，不输出日志。 */
  public void setAppToken(String value) {
    this.appToken = value;
  }

  /** 平台调用可选远程校验服务时的验证令牌。 */
  private String platformToken = null;

  /** 获取平台调用可选远程校验服务时的验证令牌。 */
  public String getPlatformToken() {
    return platformToken;
  }

  /** 配置平台调用可选远程校验服务时的验证令牌。 */
  public void setPlatformToken(String value) {
    this.platformToken = value;
  }

  /** 数据源 JDBC 连接串；H2 默认值仅用于本地演示，生产配置 MySQL。 */
  private String jdbcUrl = "jdbc:h2:./data/sdk";

  /** 获取数据源 JDBC 连接串；H2 默认值仅用于本地演示，生产配置 MySQL。 */
  public String getJdbcUrl() {
    return jdbcUrl;
  }

  /** 配置数据源 JDBC 连接串；H2 默认值仅用于本地演示，生产配置 MySQL。 */
  public void setJdbcUrl(String value) {
    this.jdbcUrl = value;
  }

  /** 数据库连接用户名，按部署配置注入。 */
  private String dbUser = "sa";

  /** 获取数据库连接用户名，按部署配置注入。 */
  public String getDbUser() {
    return dbUser;
  }

  /** 配置数据库连接用户名，按部署配置注入。 */
  public void setDbUser(String value) {
    this.dbUser = value;
  }

  /** 数据库连接密码，不记录日志，生产由密钥配置注入。 */
  private String dbPassword = "";

  /** 获取数据库连接密码，不记录日志，生产由密钥配置注入。 */
  public String getDbPassword() {
    return dbPassword;
  }

  /** 配置数据库连接密码，不记录日志，生产由密钥配置注入。 */
  public void setDbPassword(String value) {
    this.dbPassword = value;
  }

  /** 本地初始化 DDL 资源路径；生产通过独立迁移执行建表。 */
  private String schema = "/worker-schema.sql";

  /** 获取本地初始化 DDL 资源路径；生产通过独立迁移执行建表。 */
  public String getSchema() {
    return schema;
  }

  /** 配置本地初始化 DDL 资源路径；生产通过独立迁移执行建表。 */
  public void setSchema(String value) {
    this.schema = value;
  }

  /** 是否自动执行初始化 DDL；生产默认应显式关闭并走迁移流程。 */
  private boolean initializeSchema = true;

  /** 获取是否自动执行初始化 DDL；生产默认应显式关闭并走迁移流程。 */
  public boolean getInitializeSchema() {
    return initializeSchema;
  }

  /** 配置是否自动执行初始化 DDL；生产默认应显式关闭并走迁移流程。 */
  public void setInitializeSchema(boolean value) {
    this.initializeSchema = value;
  }

  /** 执行线程数或执行器资源，设置有限容量避免请求无界占用。 */
  private int threads = 4;

  /** 获取执行线程数或执行器资源，设置有限容量避免请求无界占用。 */
  public int getThreads() {
    return threads;
  }

  /** 配置执行线程数或执行器资源，设置有限容量避免请求无界占用。 */
  public void setThreads(int value) {
    this.threads = value;
  }

  /** 执行容量限制或队列容量；用来控制同时处理数，避免无界积压。 */
  private int capacity = 64;

  /** 获取执行容量限制或队列容量；用来控制同时处理数，避免无界积压。 */
  public int getCapacity() {
    return capacity;
  }

  /** 配置执行容量限制或队列容量；用来控制同时处理数，避免无界积压。 */
  public void setCapacity(int value) {
    this.capacity = value;
  }

  /** 外部调用超时，毫秒；不代表整个业务请求超时。 */
  private int rpcTimeoutMs = 5000;

  /** 获取外部调用超时，毫秒；不代表整个业务请求超时。 */
  public int getRpcTimeoutMs() {
    return rpcTimeoutMs;
  }

  /** 配置外部调用超时，毫秒；不代表整个业务请求超时。 */
  public void setRpcTimeoutMs(int value) {
    this.rpcTimeoutMs = value;
  }
}
