package io.reconcile.sdk.context;

import java.util.concurrent.atomic.AtomicLong;

/** 单通道指标；供业务监控定期读取，不携带请求正文或关联键。 */
public final class PropagationMetrics {
  /** 成功注入次数，不代表远端已收到。 */
  public final AtomicLong injected = new AtomicLong();
  /** 成功恢复上下文的次数。 */
  public final AtomicLong restored = new AtomicLong();
  /** 配置开启但未通过初始化能力检查的次数。 */
  public final AtomicLong unsupported = new AtomicLong();
  /** 缺少当前上下文或入站附件的次数。 */
  public final AtomicLong missing = new AtomicLong();
  /** 格式不合法、场景不允许、载体操作异常或链接不兼容的次数。 */
  public final AtomicLong failed = new AtomicLong();
  /** 通道或对应方向关闭的调用次数。 */
  public final AtomicLong skipped = new AtomicLong();
}
