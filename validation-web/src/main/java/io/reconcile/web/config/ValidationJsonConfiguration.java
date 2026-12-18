package io.reconcile.web.config;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import org.springframework.boot.autoconfigure.jackson.Jackson2ObjectMapperBuilderCustomizer;
import org.springframework.context.annotation.*;

/** Spring MVC 严格 JSON 解析配置，拒绝重复键和尾随内容。 */
@Configuration(proxyBeanMethods = false)
public class ValidationJsonConfiguration {
  /** 配置 MVC JSON 转换器，拒绝重复键及尾随 JSON 内容。 */
  @Bean
  public Jackson2ObjectMapperBuilderCustomizer strictValidationJson() {
    return builder ->
        builder.featuresToEnable(
            JsonParser.Feature.STRICT_DUPLICATE_DETECTION,
            DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES,
            DeserializationFeature.FAIL_ON_TRAILING_TOKENS,
            DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);
  }
}
