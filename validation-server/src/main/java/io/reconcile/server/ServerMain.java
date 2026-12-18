package io.reconcile.server;
/** 兼容命令行启动入口，委托平台 Spring Boot 管理生命周期。 */
public final class ServerMain {
  /** 启动对应示例或服务；实际地址、凭据和数据源由部署配置注入。 */
  public static void main(String[] args) {
    ServerApplication.main(args);
  }
}
