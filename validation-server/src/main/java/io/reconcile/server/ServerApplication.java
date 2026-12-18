package io.reconcile.server;

import io.reconcile.server.config.ValidationServerConfiguration;
import io.reconcile.server.controller.ConsoleController;
import io.reconcile.server.controller.DesignerController;
import io.reconcile.server.controller.ObservabilityController;
import io.reconcile.server.controller.OperatorCatalogController;
import io.reconcile.server.controller.ValidationController;
import io.reconcile.server.controller.VueConsoleController;
import org.springframework.boot.*;
import org.springframework.boot.autoconfigure.*;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.context.annotation.Import;

/** 平台 Spring Boot 启动入口；业务 SDK 支持普通 Spring，不要求使用 Boot。 */
@SpringBootConfiguration
@EnableAutoConfiguration(exclude = DataSourceAutoConfiguration.class)
@Import({
  ValidationServerConfiguration.class,
  io.reconcile.server.config.HttpDiscoveryConfiguration.class,
  io.reconcile.server.config.SpringCloudHttpRegistrationConfiguration.class,
  ValidationController.class,
  io.reconcile.server.controller.NotificationController.class,
  ObservabilityController.class,
  io.reconcile.server.controller.WorkOperationsController.class,
  OperatorCatalogController.class,
  DesignerController.class,
  ConsoleController.class,
  io.reconcile.server.controller.ContractController.class,
  VueConsoleController.class
})
public class ServerApplication {
  /** 启动对应示例或服务；实际地址、凭据和数据源由部署配置注入。 */
  public static void main(String[] args) {
    SpringApplication.run(ServerApplication.class, args);
  }
}
