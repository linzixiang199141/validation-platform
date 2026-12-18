package io.reconcile.worker.spring;

import io.reconcile.engine.spi.EvidenceProvider;
import io.reconcile.engine.spi.RuleValidator;
import io.reconcile.worker.ValidatorRegistry;
import java.util.Map;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.context.ApplicationContext;
import org.springframework.core.annotation.AnnotatedElementUtils;

/** 可选远程 worker 的 Spring Bean 规则发现器，保留事务/AOP 代理对象。 */
public final class SpringRuleRegistrar implements SmartInitializingSingleton {
  /** 当前 Spring 应用上下文，用于发现和注册已经代理的业务 Bean。 */
  private final ApplicationContext context;
  /** 可选远程校验器注册表，平台默认规则不依赖业务注册表。 */
  private final ValidatorRegistry registry;

  /** 构造SpringRuleRegistrar，固定所需依赖和运行参数；可选远程 worker 的 Spring Bean 规则发现器，保留事务/AOP 代理对象。 */
  public SpringRuleRegistrar(ApplicationContext context, ValidatorRegistry registry) {
    this.context = context;
    this.registry = registry;
  }

  /** 在 Bean 初始化后发现规则注解并注册实际代理对象，避免绕开业务事务切面。 */
  @Override
  public void afterSingletonsInstantiated() {
    for (Map.Entry<String, RuleValidator> entry :
        context.getBeansOfType(RuleValidator.class).entrySet()) {
      RuleValidator bean = entry.getValue();
      ValidationRule rule =
          AnnotatedElementUtils.findMergedAnnotation(
              AopUtils.getTargetClass(bean), ValidationRule.class);
      if (rule != null)
        registry.register(
            rule.appId(),
            rule.sceneId(),
            rule.validatorId(),
            bean instanceof EvidenceProvider ? (EvidenceProvider) bean : null,
            bean);
    }
  }
}
