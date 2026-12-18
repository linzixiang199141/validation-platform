package io.reconcile.server.schedule;

/** 平台内部调度模式；采集通道、规则执行器类型不受该选项影响。 */
public enum SchedulingMode {
  /** 默认方式：平台从持久队列领取比对任务和到期检查。 */
  MYSQL,
  /** 预留方式：同事务登记待发事件，由适配器发送普通消息和延迟消息。 */
  ROCKETMQ
}
