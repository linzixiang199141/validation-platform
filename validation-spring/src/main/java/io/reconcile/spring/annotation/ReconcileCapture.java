package io.reconcile.spring.annotation;

import io.reconcile.spring.aop.CaptureTiming;
import java.lang.annotation.*;

/** 标记结果采集点；只采集已执行结果，不自动调用新逻辑或切换灰度流量。 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface ReconcileCapture {
  /** 引用 Collector 中的采集绑定名称。 */
  String binding();
  /** RETURN 为计算结果；AFTER_COMMIT 必须存在事务且只在提交成功后上报。 */
  CaptureTiming timing() default CaptureTiming.RETURN;
}
