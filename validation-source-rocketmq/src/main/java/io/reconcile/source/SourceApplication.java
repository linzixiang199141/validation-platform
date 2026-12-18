package io.reconcile.source;

import io.reconcile.source.config.SourceConfiguration;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

/** 独立数据源采集进程；不启动业务应用或对账服务端，不访问业务数据库。 */
public final class SourceApplication {
  /** 工具入口不允许实例化。 */
  private SourceApplication() {}
  /** 环境变量配置源、平台身份和 Broker 地址，Spring 负责消费器的关闭。 */
  public static void main(String[] args) {
    AnnotationConfigApplicationContext context =
        new AnnotationConfigApplicationContext(SourceConfiguration.class);
    context.registerShutdownHook();
  }
}
