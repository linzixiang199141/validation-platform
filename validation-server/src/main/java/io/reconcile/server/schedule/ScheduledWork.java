package io.reconcile.server.schedule;

import java.util.Objects;

/** 平台内部调度事件，只传关联编号；规则、证据及真实截止时间仍由平台数据库保存。 */
public final class ScheduledWork {
  /** 调度动作，区分执行规则、检查缺边和检查缺报告。 */
  public enum Kind {
    /** 数据齐全后执行平台规则。 */
    DISPATCH,
    /** 实例采集期限到达后检查缺边。 */
    CASE_DEADLINE,
    /** 校验任务执行期限到达后检查缺报告。 */
    TASK_DEADLINE
  }
  /** 稳定事件标识，发送重试和消费重投时保持不变。 */
  public String eventId;
  /** 需要执行的调度动作。 */
  public Kind kind;
  /** 所属对账实例编号，包含应用与场景隔离信息生成的摘要。 */
  public String caseId;
  /** 校验任务编号；实例到期检查时为空。 */
  public String taskId;
  /** 最早执行时刻，Unix 毫秒；延迟消息使用此值，不能用消息过期时间替代。 */
  public long executeAt;

  /** 校验事件的必要字段和稳定编号，拒绝不完整或动作与编号不匹配的事件。 */
  public void validate() {
    if (kind == null || caseId == null || caseId.isEmpty() || executeAt <= 0)
      throw new IllegalArgumentException("Invalid scheduled work");
    String expected;
    if (kind == Kind.CASE_DEADLINE) {
      if (taskId != null) throw new IllegalArgumentException("Case deadline cannot carry taskId");
      expected = "case-deadline:" + caseId;
    } else {
      if (taskId == null || taskId.isEmpty()) throw new IllegalArgumentException("taskId required");
      expected = (kind == Kind.DISPATCH ? "dispatch:" : "task-deadline:") + taskId;
    }
    if (!Objects.equals(expected, eventId)) throw new IllegalArgumentException("Invalid eventId");
  }
}
