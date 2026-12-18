package io.reconcile.store.entity;

import com.baomidou.mybatisplus.annotation.*;

/** 实例元数据实体；证据、规则和报告由独立关系表保存。 */
@TableName("validation_case")
public class CaseRecord {
  /** 实例唯一标识。 */
  @TableId(type = IdType.INPUT)
  private String caseId;
  /** 获取实例唯一标识。 */
  public String getCaseId() {
    return caseId;
  }
  /** 设置实例唯一标识。 */
  public void setCaseId(String value) {
    this.caseId = value;
  }
  /** 场景归属应用及租户路由维度。 */
  private String appId;
  /** 获取场景归属应用及租户路由维度。 */
  public String getAppId() {
    return appId;
  }
  /** 设置场景归属应用及租户路由维度。 */
  public void setAppId(String value) {
    this.appId = value;
  }
  /** 业务对账场景。 */
  private String sceneId;
  /** 获取业务对账场景。 */
  public String getSceneId() {
    return sceneId;
  }
  /** 设置业务对账场景。 */
  public void setSceneId(String value) {
    this.sceneId = value;
  }
  /** 不可变方案主键。 */
  private String planKey;
  /** 获取不可变方案主键。 */
  public String getPlanKey() {
    return planKey;
  }
  /** 设置不可变方案主键。 */
  public void setPlanKey(String value) {
    this.planKey = value;
  }
  /** 业务配置的方案标识。 */
  private String planId;
  /** 获取业务配置的方案标识。 */
  public String getPlanId() {
    return planId;
  }
  /** 设置业务配置的方案标识。 */
  public void setPlanId(String value) {
    this.planId = value;
  }
  /** 采样批次或复验轮次。 */
  private String runId;
  /** 获取采样批次或复验轮次。 */
  public String getRunId() {
    return runId;
  }
  /** 设置采样批次或复验轮次。 */
  public void setRunId(String value) {
    this.runId = value;
  }
  /** 计算或提交等数据阶段。 */
  private String stage;
  /** 获取计算或提交等数据阶段。 */
  public String getStage() {
    return stage;
  }
  /** 设置计算或提交等数据阶段。 */
  public void setStage(String value) {
    this.stage = value;
  }
  /** 两侧共同的业务关联键。 */
  private String matchKey;
  /** 获取两侧共同的业务关联键。 */
  public String getMatchKey() {
    return matchKey;
  }
  /** 设置两侧共同的业务关联键。 */
  public void setMatchKey(String value) {
    this.matchKey = value;
  }
  /** PAIR_COMPARE、SINGLE_VALIDATE或OBSERVE_ONLY。 */
  private String validationType;
  /** 获取PAIR_COMPARE、SINGLE_VALIDATE或OBSERVE_ONLY。 */
  public String getValidationType() {
    return validationType;
  }
  /** 设置PAIR_COMPARE、SINGLE_VALIDATE或OBSERVE_ONLY。 */
  public void setValidationType(String value) {
    this.validationType = value;
  }
  /** 实例整体认定状态。 */
  private String status;
  /** 获取实例整体认定状态。 */
  public String getStatus() {
    return status;
  }
  /** 设置实例整体认定状态。 */
  public void setStatus(String value) {
    this.status = value;
  }
  /** 等待各侧数据的截止时间，Unix毫秒。 */
  private long deadlineAt;
  /** 获取等待各侧数据的截止时间，Unix毫秒。 */
  public long getDeadlineAt() {
    return deadlineAt;
  }
  /** 设置等待各侧数据的截止时间，Unix毫秒。 */
  public void setDeadlineAt(long value) {
    this.deadlineAt = value;
  }
  /** 实例内递增认定事件序号。 */
  private long eventSeq;
  /** 获取实例内递增认定事件序号。 */
  public long getEventSeq() {
    return eventSeq;
  }
  /** 设置实例内递增认定事件序号。 */
  public void setEventSeq(long value) {
    this.eventSeq = value;
  }
  /** 实例建立时间，Unix毫秒。 */
  private long createdAt;
  /** 获取实例建立时间，Unix毫秒。 */
  public long getCreatedAt() {
    return createdAt;
  }
  /** 设置实例建立时间，Unix毫秒。 */
  public void setCreatedAt(long value) {
    this.createdAt = value;
  }
  /** 最近状态写入时间，Unix毫秒。 */
  private long updatedAt;
  /** 获取最近状态写入时间，Unix毫秒。 */
  public long getUpdatedAt() {
    return updatedAt;
  }
  /** 设置最近状态写入时间，Unix毫秒。 */
  public void setUpdatedAt(long value) {
    this.updatedAt = value;
  }
  /** 归档段对象键；为空表示大字段仍在在线表。 */
  private String archiveKey;
  /** 获取归档段对象键；为空表示大字段仍在在线表。 */
  public String getArchiveKey() {
    return archiveKey;
  }
  /** 设置归档段对象键；为空表示大字段仍在在线表。 */
  public void setArchiveKey(String value) {
    archiveKey = value;
  }
  /** 归档段内本实例的字节偏移。 */
  private long archiveOffset;
  /** 获取归档段内本实例的字节偏移。 */
  public long getArchiveOffset() {
    return archiveOffset;
  }
  /** 设置归档段内本实例的字节偏移。 */
  public void setArchiveOffset(long value) {
    archiveOffset = value;
  }
  /** 归档快照字节长度。 */
  private int archiveLength;
  /** 获取归档快照字节长度。 */
  public int getArchiveLength() {
    return archiveLength;
  }
  /** 设置归档快照字节长度。 */
  public void setArchiveLength(int value) {
    archiveLength = value;
  }
  /** 归档快照的SHA-256字节摘要。 */
  private String archiveDigest;
  /** 获取归档快照的SHA-256字节摘要。 */
  public String getArchiveDigest() {
    return archiveDigest;
  }
  /** 设置归档快照的SHA-256字节摘要。 */
  public void setArchiveDigest(String value) {
    archiveDigest = value;
  }
  /** 完成归档及在线大字段清空的时间，Unix毫秒；0表示尚未归档。 */
  private long archivedAt;
  /** 获取完成归档及在线大字段清空的时间，Unix毫秒；0表示尚未归档。 */
  public long getArchivedAt() {
    return archivedAt;
  }
  /** 设置完成归档及在线大字段清空的时间，Unix毫秒；0表示尚未归档。 */
  public void setArchivedAt(long value) {
    archivedAt = value;
  }
}
