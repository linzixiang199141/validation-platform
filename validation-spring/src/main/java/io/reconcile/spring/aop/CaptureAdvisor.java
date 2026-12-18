package io.reconcile.spring.aop;

import io.reconcile.api.model.Models.EvidenceEvent;
import io.reconcile.sdk.capture.Collector;
import io.reconcile.sdk.context.CorrelationScope;
import io.reconcile.spring.annotation.ReconcileCapture;
import io.reconcile.spring.annotation.ReconcileScope;
import java.lang.reflect.Method;
import java.util.*;
import org.aopalliance.intercept.*;
import org.springframework.aop.support.*;
import org.springframework.core.annotation.AnnotationUtils;
import org.springframework.transaction.support.*;

/** Spring 3.2+ 通用 Advisor；支持注解和完整方法签名配置，不要求 AspectJ 或 Spring Boot。 */
public class CaptureAdvisor extends StaticMethodMatcherPointcutAdvisor {
  /** 采集器只负责快照和上报，不包含平台校验器。 */
  private final Collector collector;
  /** 方法签名到采集配置，例如包名.Service#check(包名.Request)。 */
  private final Map<String, MethodCapture> methods;
  /** 方法签名到公共入口场景，支持不修改业务源码的上下文创建。 */
  private final Map<String, String> scopes;
  /** 注入采集器与可选方法映射，配置仅在初始化时读取。 */
  public CaptureAdvisor(
      Collector collector, Map<String, MethodCapture> methods, Map<String, String> scopes) {
    this.collector = collector;
    this.methods = new HashMap<String, MethodCapture>(methods);
    this.scopes = new HashMap<String, String>(scopes);
    setOrder(100);
    setAdvice(
        new MethodInterceptor() {
          /** 在 Spring 代理调用链中执行采集，业务方法始终只执行一次。 */
          public Object invoke(MethodInvocation call) throws Throwable {
            return intercept(call);
          }
        });
  }
  /** 只代理有注解或被配置的方法；必须经 Spring 代理调用，this 内部调用不会进入。 */
  public boolean matches(Method method, Class<?> targetClass) {
    Method actual = AopUtils.getMostSpecificMethod(method, targetClass);
    return capture(actual, method, targetClass) != null
        || scope(actual, method, targetClass) != null;
  }
  /** 使用完整参数类型区分重载；返回配置文件中采用的稳定方法标识。 */
  public static String signature(Class<?> type, Method method) {
    StringBuilder b =
        new StringBuilder(type.getName()).append('#').append(method.getName()).append('(');
    Class<?>[] types = method.getParameterTypes();
    for (int i = 0; i < types.length; i++) {
      if (i > 0) b.append(',');
      b.append(types[i].getName());
    }
    return b.append(')').toString();
  }
  /** 实现类注解优先，其次接口注解，最后读取显式方法映射。 */
  private MethodCapture capture(Method actual, Method invoked, Class<?> target) {
    ReconcileCapture a = AnnotationUtils.findAnnotation(actual, ReconcileCapture.class);
    if (a == null) a = AnnotationUtils.findAnnotation(invoked, ReconcileCapture.class);
    return a == null
        ? methods.get(signature(target, actual))
        : new MethodCapture(a.binding(), a.timing());
  }
  /** 获取公共入口场景；支持实现类、接口注解和无注解配置。 */
  private String scope(Method actual, Method invoked, Class<?> target) {
    ReconcileScope a = AnnotationUtils.findAnnotation(actual, ReconcileScope.class);
    if (a == null) a = AnnotationUtils.findAnnotation(invoked, ReconcileScope.class);
    return a == null ? scopes.get(signature(target, actual)) : a.scene();
  }
  /** 入口建立作用域，采集点固定结果；采集错误不得覆盖业务返回或异常。 */
  private Object intercept(MethodInvocation call) throws Throwable {
    MethodCapture capture = null;
    CorrelationScope opened = null;
    try {
      Class<?> target = AopUtils.getTargetClass(call.getThis());
      Method actual = AopUtils.getMostSpecificMethod(call.getMethod(), target);
      String scene = scope(actual, call.getMethod(), target);
      // 下游同场景入口复用接收的关联键，避免注解覆盖上游透传的键。
      if (scene != null
          && (CorrelationScope.current() == null
              || !scene.equals(CorrelationScope.current().sceneId)))
        opened = CorrelationScope.open(scene);
      capture = capture(actual, call.getMethod(), target);
    } catch (RuntimeException preparationFailure) {
      collector.recordFailure();
    }
    Object result = null;
    Throwable failure = null;
    try {
      result = call.proceed();
      return result;
    } catch (Throwable e) {
      failure = e;
      throw e;
    } finally {
      try {
        if (capture != null) collect(capture, call.getArguments(), result, failure);
      } catch (RuntimeException e) {
        collector.recordFailure();
      } finally {
        if (opened != null) {
          try {
            opened.close();
          } catch (RuntimeException cleanupFailure) {
            collector.recordFailure();
          }
        }
      }
    }
  }
  /** 返回时立即固定快照；事务模式延迟发送而不延迟取值，防止提交后上下文丢失。 */
  private void collect(MethodCapture capture, Object[] args, Object result, Throwable error) {
    if (capture.timing == CaptureTiming.AFTER_COMMIT
        && (error != null
            || !TransactionSynchronizationManager.isActualTransactionActive()
            || !TransactionSynchronizationManager.isSynchronizationActive())) {
      collector.recordFailure();
      return;
    }
    final EvidenceEvent event =
        collector.prepare(capture.binding, args, result, Collections.emptyMap(), error, null);
    if (event == null) return;
    if (capture.timing == CaptureTiming.RETURN) {
      collector.publish(event);
      return;
    }
    TransactionSynchronizationManager.registerSynchronization(
        new TransactionSynchronizationAdapter() {
          /** 仅事务真实提交后投递；回滚不会执行。 */
          @Override
          public void afterCommit() {
            try {
              collector.publish(event);
            } catch (RuntimeException e) {
              collector.recordFailure();
            }
          }
        });
  }
}
