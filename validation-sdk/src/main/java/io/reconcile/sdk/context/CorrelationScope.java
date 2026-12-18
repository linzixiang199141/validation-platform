package io.reconcile.sdk.context;

import com.alibaba.ttl.TransmittableThreadLocal;
import java.util.UUID;

/** 管理当前线程的关联作用域；使用 try/finally 或 try-with-resources 关闭，支持嵌套恢复。 */
public final class CorrelationScope implements AutoCloseable {
  /** 通过 TTL 包装的任务传播不可变关联上下文；以提交时的值为准，任务结束后恢复工作线程原值。 */
  private static final TransmittableThreadLocal<CorrelationContext> LOCAL =
      new TransmittableThreadLocal<CorrelationContext>() {
        /** 禁止新建线程隐式继承请求标识，避免线程池延迟创建工作线程时长期保留首个请求。 */
        @Override
        protected CorrelationContext childValue(CorrelationContext parentValue) {
          return null;
        }
      };
  /** 进入作用域前的值，关闭时恢复，兼容调用者线程执行策略。 */
  private final CorrelationContext previous;
  /** 创建作用域的线程，用于阻止跨线程关闭导致清理错误线程。 */
  private final Thread owner = Thread.currentThread();
  /** 防止重复关闭将已恢复的外层上下文覆盖。 */
  private boolean closed;
  /** 绑定给定上下文，null 表示任务不应继承工作线程上的旧值。 */
  private CorrelationScope(CorrelationContext context) {
    previous = LOCAL.get();
    restore(context);
  }
  /** 为一次比较创建新关联键；同一请求多次比较应分别建立作用域。 */
  public static CorrelationScope open(String scene) {
    return bind(new CorrelationContext(scene, UUID.randomUUID().toString()));
  }
  /** 恢复从线程任务、RPC 附件或消息中解析的上下文。 */
  public static CorrelationScope bind(CorrelationContext context) {
    return new CorrelationScope(context);
  }
  /** 读取当前作用域；返回 null 时采集器必须报缺失，不能自行给双边分别造键。 */
  public static CorrelationContext current() {
    return LOCAL.get();
  }
  /** 保存或删除当前线程的引用，避免线程池复用造成上下文泄漏。 */
  private static void restore(CorrelationContext context) {
    if (context == null) LOCAL.remove();
    else LOCAL.set(context);
  }
  /** 恢复上层上下文；只能在建立作用域的线程关闭。 */
  public void close() {
    if (Thread.currentThread() != owner)
      throw new IllegalStateException("Scope closed on another thread");
    if (!closed) {
      restore(previous);
      closed = true;
    }
  }
}
