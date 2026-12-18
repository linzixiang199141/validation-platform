package io.reconcile.worker.spring;

import io.reconcile.api.exception.ProtocolException;
import io.reconcile.api.model.Models.*;
import io.reconcile.worker.SceneValidationService;
import org.springframework.web.bind.annotation.*;

/** 可选远程规则 Spring MVC 入口，校验平台认证后执行固定任务。 */
@RestController
public class ValidationWorkerController {
  /** 平台或远程执行服务实例，通过容器注入，统一处理权限和状态变更。 */
  private final SceneValidationService service;
  /** 通过部署配置注入的组件参数，不在代码中硬编码生产地址/密钥。 */
  private final ValidationSdkProperties properties;

  /** 构造ValidationWorkerController，固定所需依赖和运行参数；可选远程规则 Spring MVC 入口，校验平台认证后执行固定任务。 */
  public ValidationWorkerController(
      SceneValidationService service, ValidationSdkProperties properties) {
    this.service = service;
    this.properties = properties;
  }

  /** 执行单条业务/原子校验并返回标准结果，不能修改真实业务数据。 */
  @PostMapping(value = "/validate", produces = "application/json")
  public ValidationReport validate(@RequestBody ValidationTask task) {
    if (!properties.getAppId().equals(task.principal))
      throw new ProtocolException(403, "Wrong executor principal");
    return service.execute(task);
  }
}
