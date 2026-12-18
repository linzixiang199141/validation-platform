package io.reconcile.remotecompat;

import org.springframework.boot.*;
import org.springframework.boot.autoconfigure.*;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.context.annotation.Import;

/** 可选远程校验示例应用，普通业务采集不需要启动此应用。 */
@SpringBootConfiguration
@EnableAutoConfiguration(exclude = DataSourceAutoConfiguration.class)
@Import({LimitDecisionValidator.class, LimitAcceptanceService.class})
public class WorkerApplication {
  /** 启动对应示例或服务；实际地址、凭据和数据源由部署配置注入。 */
  public static void main(String[] args) {
    SpringApplication.run(WorkerApplication.class, args);
  }
}
