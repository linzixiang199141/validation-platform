package io.reconcile.sdk.capture;

import java.util.LinkedHashMap;
import java.util.Map;

/** 一个采集点的绑定配置；按场景复用，创建 Collector 时被复制固定。 */
public class CaptureBinding {
  /** 可选租户提示，服务端必须通过认证归属验证。 */
  @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
  public String tenantId;
  /** 关联策略：CONTEXT 从公共入口读取；RULE 从双边字段映射得到统一键。 */
  public enum CorrelationMode {
    /** 公共入口创建关联键，线程/RPC/消息透传后双边复用。 */
    CONTEXT,
    /** 双方各自提取业务字段并标准化得到一致关联键。 */
    RULE
  }
  /** 采集点名称，注解通过该值选择绑定。 */
  public String bindingId;
  /** 对账计划所属应用/租户，不一定等于当前生产者身份。 */
  public String appId;
  /** 对账场景，同一应用可配置多个场景。 */
  public String sceneId;
  /** 平台已经发布的不可变规则计划标识。 */
  public String planId;
  /** 本轮对账/重验批次；重验时更换，双边必须相同。 */
  public String runId = "default";
  /** 当前采集点在对账计划中的数据侧，例如 BASELINE/CANDIDATE。 */
  public String side;
  /** 数据阶段，例如 CALCULATION/COMMITTED；平台按阶段隔离实例。 */
  public String stage = "CALCULATION";
  /** 默认从已存在的公共入口上下文中取得关联键。 */
  public CorrelationMode correlationMode = CorrelationMode.CONTEXT;
  /** RULE 模式的统一字段名到 JSON Pointer 的映射；根为 args/result/context。 */
  public Map<String, String> keyPaths = new LinkedHashMap<String, String>();
  /** 可选：统一字段名到转换方式，支持 STRING、DECIMAL；未指定时保持原类型。 */
  public Map<String, String> keyTransforms = new LinkedHashMap<String, String>();
  /** 结果快照的 JSON Pointer；空字符串表示整个根对象，默认只采集方法返回值。 */
  public String resultPath = "/result";
  /** 计算依据的 JSON Pointer；调用方可将当时次数、配置放在 context 中。 */
  public String contextPath = "/context";
  /** 可选的原始观测时间 JSON Pointer，值为 Unix 毫秒。消息/回填重试应配置稳定源时间，避免相同 eventId 内容冲突。 */
  public String observedAtPath;
  /** 基于关联键的确定性采样比例，范围 0..1；双边必须采用相同值。 */
  public double sampleRate = 1.0;
}
