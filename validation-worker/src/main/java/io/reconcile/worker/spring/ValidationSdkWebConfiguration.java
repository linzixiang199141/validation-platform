package io.reconcile.worker.spring;

import io.reconcile.web.config.ValidationJsonConfiguration;
import io.reconcile.web.exception.ValidationExceptionHandler;
import io.reconcile.web.security.BearerAuthenticationFilter;
import java.util.Collections;
import org.springframework.boot.autoconfigure.condition.*;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.*;

/** 历史远程 worker 的 HTTP 导出和认证装配，默认不开启。 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(
    prefix = "validation.sdk",
    name = {"enabled", "rpc-enabled"},
    havingValue = "true")
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
@Import({
  ValidationWorkerController.class,
  ValidationExceptionHandler.class,
  ValidationJsonConfiguration.class
})
public class ValidationSdkWebConfiguration {
  /** 为可选远程校验入口安装平台身份认证过滤器。 */
  @Bean
  public FilterRegistrationBean<BearerAuthenticationFilter> validationWorkerAuthentication(
      ValidationSdkProperties p) {
    FilterRegistrationBean<BearerAuthenticationFilter> bean = new FilterRegistrationBean<>();
    bean.setFilter(
        new BearerAuthenticationFilter(Collections.singletonMap("platform", p.getPlatformToken())));
    bean.addUrlPatterns("/validate");
    bean.setOrder(-100);
    return bean;
  }
}
