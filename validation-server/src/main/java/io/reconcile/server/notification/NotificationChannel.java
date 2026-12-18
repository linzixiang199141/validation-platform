package io.reconcile.server.notification;

import io.reconcile.api.model.NotificationModels.Packet;

/** 平台侧通知渠道SPI；实现应有网络超时，并要求接收端按deliveryId幂等，禁止回调业务比对代码。 */
public interface NotificationChannel {
  /** 固定类型名，用于部署目标的类型匹配。 */
  String type();
  /** 启动时检查目标是否受支持；不得发送测试消息。 */
  void validate(NotificationProperties.Target target);
  /** 数据库事务外同步发送一次，失败抛异常交给平台有限重试；不得记录凭据或业务正文。 */
  void send(NotificationProperties.Target target, Packet packet) throws Exception;
}
