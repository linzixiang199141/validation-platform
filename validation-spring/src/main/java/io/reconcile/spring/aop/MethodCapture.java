package io.reconcile.spring.aop;

/** 无注解接入的单个方法配置，可由 XML、Java 配置或 Boot 属性生成。 */
public class MethodCapture {
  /** 与 Collector 绑定表中的 bindingId 对应。 */
  public String binding;
  /** 方法返回或事务提交后采集，默认返回后。 */
  public CaptureTiming timing = CaptureTiming.RETURN;
  /** 无参构造用于 JSON/XML 配置绑定。 */
  public MethodCapture() {}
  /** 显式配置一个采集点及采集时机。 */
  public MethodCapture(String binding, CaptureTiming timing) {
    this.binding = binding;
    this.timing = timing;
  }
}
