package io.reconcile.sdk.context;

/** 一次对账作用域的不可变标识；跨线程只传递标识，不共享可变业务请求。 */
public final class CorrelationContext {
  /** 对账场景，采集绑定必须与其一致，避免嵌套场景串组。 */
  public final String sceneId;
  /** 本次业务操作的关联键，新老两边必须复用；不是事件去重标识。 */
  public final String reconcileKey;
  /** 构造已经确定场景和关联键的上下文；键由公共入口生成或从可信附件恢复。 */
  public CorrelationContext(String sceneId, String reconcileKey) {
    if (sceneId == null || sceneId.isEmpty() || reconcileKey == null || reconcileKey.isEmpty())
      throw new IllegalArgumentException("scene/key required");
    this.sceneId = sceneId;
    this.reconcileKey = reconcileKey;
  }
}
