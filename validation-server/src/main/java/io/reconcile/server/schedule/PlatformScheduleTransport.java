package io.reconcile.server.schedule;

/** 平台内部异步调度发送扩展点；由平台部署侧提供实现，业务采集 SDK 无需接入。 */
@FunctionalInterface
public interface PlatformScheduleTransport {
  /**
   * 向消息系统可靠提交事件；DISPATCH 使用普通消息，到期事件按 executeAt 延迟投递。 仅在 Broker 确认接收后返回；失败或状态不确定必须抛异常，平台会复用 eventId
   * 重试。 实现必须设置有限发送超时，并由部署侧管理生产者生命周期。
   */
  void publish(ScheduledWork work) throws Exception;
}
