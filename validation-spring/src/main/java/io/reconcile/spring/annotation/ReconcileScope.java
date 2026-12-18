package io.reconcile.spring.annotation;

import java.lang.annotation.*;

/** 标记一次比较的公共入口；由 SDK 创建关联键，不能与采集注解放在同一方法。 */
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface ReconcileScope {
  /** 本次比较所属场景，必须与双边绑定一致。 */
  String scene();
}
