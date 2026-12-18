package io.reconcile.sdk.context;

import com.alibaba.ttl.threadpool.TtlExecutors;
import java.util.Objects;
import java.util.concurrent.Executor;

/**
 * 使用 TTL 包装已有线程池，在任务提交时捕获、执行时重放、结束时恢复上下文。 普通 Spring 和 Spring Boot 均可将本类注册为 Executor Bean，无需 Java
 * Agent。
 */
public final class ContextAwareExecutor implements Executor {
  /** TTL 包装后的执行器；原线程池的生命周期和拒绝策略仍由使用方管理。 */
  private final Executor delegate;

  /**
   * 包装使用方提供的执行器，同时传播关联上下文及应用中其他 TTL 变量。
   *
   * @param delegate 实际执行任务的线程池或执行器，不允许为空
   */
  public ContextAwareExecutor(Executor delegate) {
    this.delegate = TtlExecutors.getTtlExecutor(Objects.requireNonNull(delegate, "delegate"));
  }

  /**
   * 在本次提交时捕获上下文；任务异常或在线程池拒绝策略中由调用线程执行时仍恢复执行前的值。
   *
   * @param task 本次待执行的任务，不允许为空；拒绝异常由底层执行器原样抛出
   */
  @Override
  public void execute(Runnable task) {
    delegate.execute(Objects.requireNonNull(task, "task"));
  }
}
