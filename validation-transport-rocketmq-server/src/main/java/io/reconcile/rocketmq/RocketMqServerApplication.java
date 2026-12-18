package io.reconcile.rocketmq;

import io.reconcile.rocketmq.server.config.RocketMqServerConfiguration;
import io.reconcile.rocketmq.server.config.RocketMqServerOptions;
import io.reconcile.server.ServerApplication;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.*;

/** 可直接运行的 RocketMQ 平台入口；默认入口仍可独立使用 MySQL 调度及 HTTP 采集。 */
@SpringBootConfiguration
@Import({ServerApplication.class, RocketMqServerConfiguration.class})
public class RocketMqServerApplication {
  /** 从环境变量或 YAML 绑定公共中间件配置，不包含任何私有基础设施客户端。 */
  @Bean
  @ConfigurationProperties(prefix = "validation.rocketmq")
  public RocketMqServerOptions rocketMqServerOptions() {
    return new RocketMqServerOptions();
  }
  /** 启动消息平台，使用者须设置 validation.server.scheduling-mode=ROCKETMQ。 */
  public static void main(String[] args) {
    SpringApplication.run(RocketMqServerApplication.class, args);
  }
}
