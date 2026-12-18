package io.reconcile.sdk.context;

import java.util.Map;

/** 与具体 RPC/ROCKETMQ 框架无关的上下文附件编解码；调用方的过滤器或消息适配器使用。 */
public final class ContextCarrier {
  /** 附件键：场景标识。 */
  public static final String SCENE = "reconcile.scene";
  /** 附件键：一次比较的关联键；不承担身份认证职责。 */
  public static final String KEY = "reconcile.key";
  /** 工具类不允许实例化。 */
  private ContextCarrier() {}
  /** 将当前上下文写入专用附件，未建立作用域时移除旧键。 */
  public static void inject(Map<String, String> headers) {
    CorrelationContext c = CorrelationScope.current();
    headers.remove(SCENE);
    headers.remove(KEY);
    if (c != null) {
      headers.put(SCENE, c.sceneId);
      headers.put(KEY, c.reconcileKey);
    }
  }
  /** 在消费端或 RPC 提供端建立作用域；调用结束后必须 close。 */
  public static CorrelationScope restore(Map<String, String> headers) {
    String s = headers.get(SCENE), k = headers.get(KEY);
    if (s == null && k == null) return CorrelationScope.bind(null);
    if (s == null || k == null || s.length() > 128 || k.length() > 512)
      throw new IllegalArgumentException("Invalid correlation headers");
    return CorrelationScope.bind(new CorrelationContext(s, k));
  }
}
