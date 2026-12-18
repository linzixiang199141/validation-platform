package io.reconcile.worker.spring;

import java.lang.annotation.*;
import org.springframework.stereotype.Component;

/** 可选远程规则 Bean 注解；普通使用方配置平台内置规则时不需要添加。 */
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Documented
@Component
public @interface ValidationRule {
  /** 对账计划所属应用/租户标识；跨应用双边使用相同值，身份另由 principal 校验。 */
  String appId();

  /** 业务对账场景标识，例如 LIMIT_CHECK；与应用、计划共同限定规则范围。 */
  String sceneId();

  /** 平台扩展或可选远程校验器名称；普通内置规则使用 BUILTIN。 */
  String validatorId();
}
