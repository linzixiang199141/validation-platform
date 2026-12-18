package io.reconcile.server.config;

import io.reconcile.server.schedule.SchedulingMode;
import java.util.*;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** 平台部署参数。配置数据源、身份令牌和可选远程执行器凭据。 */
@ConfigurationProperties(prefix = "validation.server")
public class ValidationServerProperties {
  /** 平台队列领取、并行度和成功工作保留策略；不影响采集 SDK。 */
  private io.reconcile.server.schedule.WorkSchedulingOptions workScheduling =
      new io.reconcile.server.schedule.WorkSchedulingOptions();
  /** Spring 绑定前缀 validation.server.work-scheduling。 */
  public io.reconcile.server.schedule.WorkSchedulingOptions getWorkScheduling() {
    return workScheduling;
  }
  /** 替换部署配置，实际值在 Worker 装配时复制校验。 */
  public void setWorkScheduling(io.reconcile.server.schedule.WorkSchedulingOptions value) {
    workScheduling = java.util.Objects.requireNonNull(value);
  }

  /** 平台队列统一重试预算；不影响业务 SDK 或 Broker 的消费者重试参数。 */
  private WorkRetry workRetry = new WorkRetry();
  /** Spring 属性绑定入口，前缀 validation.server.work-retry。 */
  public WorkRetry getWorkRetry() {
    return workRetry;
  }
  /** 替换重试部署配置。 */
  public void setWorkRetry(WorkRetry value) {
    this.workRetry = java.util.Objects.requireNonNull(value);
  }
  /** 可绑定部署参数，实际 Worker 只持有校验后的不可变策略。 */
  public static class WorkRetry {
    /** 一轮自动执行次数，含首次。 */
    private int maxAttempts = 20;
    /** 首次退避毫秒。 */
    private long initialDelayMs = 500;
    /** 最大退避毫秒。 */
    private long maxDelayMs = 10000;
    /** 读取一轮次数上限。 */
    public int getMaxAttempts() {
      return maxAttempts;
    }
    /** 设置一轮次数上限。 */
    public void setMaxAttempts(int value) {
      maxAttempts = value;
    }
    /** 读取首次退避时间。 */
    public long getInitialDelayMs() {
      return initialDelayMs;
    }
    /** 设置首次退避时间。 */
    public void setInitialDelayMs(long value) {
      initialDelayMs = value;
    }
    /** 读取退避上限。 */
    public long getMaxDelayMs() {
      return maxDelayMs;
    }
    /** 设置退避上限。 */
    public void setMaxDelayMs(long value) {
      maxDelayMs = value;
    }
    /** 启动时验证并冻结，覆盖 MYSQL 与 ROCKETMQ 的平台待发队列。 */
    public io.reconcile.server.schedule.WorkRetryPolicy toPolicy() {
      return new io.reconcile.server.schedule.WorkRetryPolicy(
          maxAttempts, initialDelayMs, maxDelayMs);
    }
  }

  /** 平台内部调度模式，默认 MYSQL；ROCKETMQ 需显式注册发送适配器及消费监听器。 */
  private SchedulingMode schedulingMode = SchedulingMode.MYSQL;

  /** 获取任务登记和执行共同使用的调度模式。 */
  public SchedulingMode getSchedulingMode() {
    return schedulingMode;
  }

  /** 设置调度模式；空值在服务构造时拒绝。 */
  public void setSchedulingMode(SchedulingMode value) {
    this.schedulingMode = value;
  }

  /** 数据源 JDBC 连接串；H2 默认值仅用于本地演示，生产配置 MySQL。 */
  private String jdbcUrl = "jdbc:h2:./data/platform";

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
  private String schema = "/schema.sql";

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

  /** 认证主体到令牌映射；过滤器反向校验令牌后产生可信 principal。 */
  private Map<String, String> tokens = new LinkedHashMap<>();

  /** 获取认证主体到令牌映射；过滤器反向校验令牌后产生可信 principal。 */
  public Map<String, String> getTokens() {
    return tokens;
  }

  /** 配置认证主体到令牌映射；过滤器反向校验令牌后产生可信 principal。 */
  public void setTokens(Map<String, String> value) {
    this.tokens = value;
  }

  /** 外部执行器引用到调用令牌映射；平台内置规则不需要此项。 */
  private Map<String, String> executorTokens = new LinkedHashMap<>();

  /** 获取外部执行器引用到调用令牌映射；平台内置规则不需要此项。 */
  public Map<String, String> getExecutorTokens() {
    return executorTokens;
  }

  /** 配置外部执行器引用到调用令牌映射；平台内置规则不需要此项。 */
  public void setExecutorTokens(Map<String, String> value) {
    this.executorTokens = value;
  }
}
