package io.reconcile.spring.config;

import io.reconcile.sdk.context.ContextPropagation;
import io.reconcile.sdk.context.ContextTransportAdapter;
import org.springframework.beans.factory.*;
import org.springframework.context.*;

/** 普通 Spring/XML 共用的上下文组件工厂，只发现显式注册的中间件适配器 Bean。 */
public final class ContextPropagationFactory
    implements FactoryBean<ContextPropagation>, ApplicationContextAware, InitializingBean {
  /** 初始化时读取的配置。 */
  private final CollectionOptions options;
  /** 用于查找适配器，绝不反向调用业务校验接口。 */
  private ApplicationContext applicationContext;
  /** 容器内唯一收发入口。 */
  private ContextPropagation instance;
  /** 注入统一采集配置；无需数据源或额外消息表。 */
  public ContextPropagationFactory(CollectionOptions options) {
    this.options = options;
  }
  /** 接收 Spring 容器，不向 SDK 引入 Spring 依赖。 */
  public void setApplicationContext(ApplicationContext applicationContext) {
    this.applicationContext = applicationContext;
  }
  /** 构建固定组件并执行能力检查；适配器不应反向依赖此工厂以免循环依赖。 */
  public void afterPropertiesSet() {
    instance =
        new ContextPropagation(
            options.propagation,
            applicationContext.getBeansOfType(ContextTransportAdapter.class).values());
  }
  /** 返回已初始化的收发入口。 */
  public ContextPropagation getObject() {
    return instance;
  }
  /** 暴露实际 Bean 类型，支持注入 ContextPropagation。 */
  public Class<?> getObjectType() {
    return ContextPropagation.class;
  }
  /** 同一容器共享通道配置与监控计数。 */
  public boolean isSingleton() {
    return true;
  }
}
