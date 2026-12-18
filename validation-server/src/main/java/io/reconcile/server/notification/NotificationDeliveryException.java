package io.reconcile.server.notification;
/** 渠道失败的有限安全错误类型；不携带地址、凭据、远端响应或任意第三方异常消息。 */
public final class NotificationDeliveryException extends java.io.IOException {
  /** 可写入投递记录的错误分类。 */
  public enum Code {
    /** 固定渠道配置不存在。 */
    CHANNEL_UNAVAILABLE,
    /** 部署目标已改变，旧任务禁止改投。 */
    CHANNEL_TARGET_CHANGED,
    /** 总开关关闭。 */
    NOTIFICATIONS_DISABLED,
    /** HTTP响应不是2xx，含重定向。 */
    CHANNEL_HTTP_REJECTED
  }
  /** 限定诊断代码。 */
  private final Code code;
  /** HTTP状态码；非HTTP错误为0。 */
  private final int httpStatus;
  /** 构造安全错误，不接受自由文本。 */
  public NotificationDeliveryException(Code code, int httpStatus) {
    super(code.name());
    this.code = code;
    this.httpStatus = httpStatus;
  }
  /** 只返回枚举及有效数字状态码。 */
  public String safeCode() {
    return code.name() + (httpStatus >= 100 && httpStatus <= 599 ? "_" + httpStatus : "");
  }
}
