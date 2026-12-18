package io.reconcile.server.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.reconcile.api.exception.ProtocolException;
import io.reconcile.api.model.Models.*;
import io.reconcile.api.support.Json;
import io.reconcile.designer.model.DesignModels.*;
import io.reconcile.sdk.capture.CaptureBinding;
import io.reconcile.sdk.capture.DeliveryOptions;
import io.reconcile.store.entity.ManagedRows.*;
import io.reconcile.store.mapper.ManagedMapper;
import java.util.*;

/** 在调用方事务内保存和读取不可变设计。固定语义字段显式映射，动态表达式保留JSON。 */
final class ManagedDesignStore {
  /** 当前事务的MyBatis代理。 */
  private final ManagedMapper mapper;
  /** 构造关系存储映射，不创建独立事务。 */
  ManagedDesignStore(ManagedMapper mapper) {
    this.mapper = mapper;
  }
  /** 设计与冻结生成物共同参与摘要；相同草稿和发布快照不会发生空产物冲突。 */
  String save(Design d, JsonNode reconcile, long now) {
    String key = Json.digest(Arrays.asList(d, reconcile));
    if (mapper.design(key) != null) return key;
    DesignRow r = new DesignRow();
    r.designKey = key;
    r.createdAt = now;
    r.reconcileJson = reconcile == null ? null : Json.write(reconcile);
    r.appId = d.plan.appId;
    length(r.appId, 128, "appId");
    r.sceneId = d.plan.sceneId;
    length(r.sceneId, 128, "sceneId");
    r.planId = d.plan.planId;
    length(r.planId, 128, "planId");
    r.validationType = name(d.plan.validationType);
    length(r.validationType, 32, "validationType");
    r.evidenceTimeoutMs = d.plan.evidenceTimeoutMs;
    r.runId = d.runId;
    length(r.runId, 128, "runId");
    r.stage = d.stage;
    length(r.stage, 128, "stage");
    r.sampleRate = d.sampleRate;
    r.correlationMode = name(d.correlationMode);
    length(r.correlationMode, 32, "correlationMode");
    r.scopeMethod = d.scopeMethod;
    length(r.scopeMethod, 2048, "scopeMethod");
    r.sharedContextProvided = d.sharedContextProvided;
    r.propagationJson = Json.write(d.propagation);
    r.deliveryMode = name(d.deliveryMode);
    length(r.deliveryMode, 32, "deliveryMode");
    r.overflowPolicy = name(d.overflowPolicy);
    length(r.overflowPolicy, 32, "overflowPolicy");
    r.workerThreads = d.workerThreads;
    r.queueCapacity = d.queueCapacity;
    r.sendAttempts = d.sendAttempts;
    r.sendTimeoutMs = d.sendTimeoutMs;
    r.maxSnapshotBytes = d.maxSnapshotBytes;
    r.maxSnapshotDepth = d.maxSnapshotDepth;
    r.shutdownTimeoutMs = d.shutdownTimeoutMs;
    r.sourcesJson = Json.write(d.plan.sources);
    r.fixturesJson = Json.write(d.fixtures);
    mapper.insertDesign(r);
    for (int i = 0; i < d.points.size(); i++) saveCapture(key, i, d.points.get(i));
    for (int i = 0; i < d.plan.checks.size(); i++) saveRule(key, i, d.plan.checks.get(i));
    for (Map.Entry<String, ExecutorSpec> entry : d.plan.executors.entrySet())
      saveExecutor(key, entry.getKey(), entry.getValue());
    return key;
  }
  /** 保存采集点原始编辑值，生成SDK时才统一覆盖场景级参数。 */
  private void saveCapture(String key, int ordinal, Point p) {
    CaptureRow r = new CaptureRow();
    r.designKey = key;
    r.ordinal = ordinal;
    r.bindingId = p.binding.bindingId;
    length(r.bindingId, 128, "bindingId");
    r.appId = p.binding.appId;
    length(r.appId, 128, "appId");
    r.sceneId = p.binding.sceneId;
    length(r.sceneId, 128, "sceneId");
    r.planId = p.binding.planId;
    length(r.planId, 128, "planId");
    r.side = p.binding.side;
    length(r.side, 128, "side");
    r.runId = p.binding.runId;
    length(r.runId, 128, "runId");
    r.stage = p.binding.stage;
    length(r.stage, 128, "stage");
    r.correlationMode = name(p.binding.correlationMode);
    length(r.correlationMode, 32, "correlationMode");
    r.keyPathsJson = Json.write(p.binding.keyPaths);
    r.keyTransformsJson = Json.write(p.binding.keyTransforms);
    r.resultPath = p.binding.resultPath;
    length(r.resultPath, 2048, "resultPath");
    r.contextPath = p.binding.contextPath;
    length(r.contextPath, 2048, "contextPath");
    r.observedAtPath = p.binding.observedAtPath;
    length(r.observedAtPath, 2048, "observedAtPath");
    r.sampleRate = p.binding.sampleRate;
    r.principal = p.principal;
    length(r.principal, 128, "principal");
    r.methodSignature = p.method;
    length(r.methodSignature, 2048, "methodSignature");
    r.timing = p.timing;
    length(r.timing, 32, "timing");
    r.sampleJson = Json.write(p.sample);
    mapper.insertCapture(r);
  }
  /** 文本脚本单独存放，非文本script原样保留供草稿纠错。 */
  private void saveRule(String key, int ordinal, CheckSpec s) {
    RuleRow r = new RuleRow();
    r.designKey = key;
    r.ordinal = ordinal;
    r.checkId = s.checkId;
    length(r.checkId, 128, "checkId");
    r.ruleMode = name(s.mode);
    length(r.ruleMode, 128, "ruleMode");
    r.validatorId = s.validatorId;
    length(r.validatorId, 128, "validatorId");
    r.ruleType = s.ruleType;
    length(r.ruleType, 128, "ruleType");
    r.executorRef = s.executorRef;
    length(r.executorRef, 128, "executorRef");
    r.requiredFlag = s.required;
    JsonNode params = s.params == null ? null : s.params.deepCopy();
    if (params != null && params.isObject() && params.path("script").isTextual()) {
      r.scriptContent = params.get("script").asText();
      ((ObjectNode) params).remove("script");
    }
    r.expressionJson = Json.write(params);
    mapper.insertRule(r);
  }
  /** 执行器按字典键保存，不依赖规则遍历顺序。 */
  private void saveExecutor(String key, String mapKey, ExecutorSpec e) {
    ExecutorRow r = new ExecutorRow();
    r.designKey = key;
    r.mapKey = mapKey;
    length(mapKey, 128, "executor map key");
    r.executorRef = e.executorRef;
    length(r.executorRef, 128, "executorRef");
    r.principal = e.principal;
    length(r.principal, 128, "principal");
    r.endpoint = e.endpoint;
    length(r.endpoint, 2048, "endpoint");
    r.executorType = name(e.type);
    length(r.executorType, 32, "executorType");
    r.timeoutMs = e.timeoutMs;
    mapper.insertExecutor(r);
  }
  /** 从分表快照还原完整可编辑草稿，不读取运行时实例。 */
  Design read(String key) {
    DesignRow r = mapper.design(key);
    if (r == null) throw new ProtocolException(404, "配置快照不存在");
    Design d = new Design();
    d.plan.appId = r.appId;
    d.plan.sceneId = r.sceneId;
    d.plan.planId = r.planId;
    d.plan.validationType =
        r.validationType == null ? null : ValidationType.valueOf(r.validationType);
    d.plan.evidenceTimeoutMs = r.evidenceTimeoutMs;
    d.runId = r.runId;
    d.stage = r.stage;
    d.sampleRate = r.sampleRate;
    d.correlationMode =
        r.correlationMode == null
            ? null
            : CaptureBinding.CorrelationMode.valueOf(r.correlationMode);
    d.scopeMethod = r.scopeMethod;
    d.sharedContextProvided = r.sharedContextProvided;
    if (r.propagationJson != null)
      d.propagation =
          Json.read(r.propagationJson, io.reconcile.sdk.context.PropagationOptions.class);
    d.deliveryMode =
        r.deliveryMode == null ? null : DeliveryOptions.DeliveryMode.valueOf(r.deliveryMode);
    d.overflowPolicy =
        r.overflowPolicy == null ? null : DeliveryOptions.OverflowPolicy.valueOf(r.overflowPolicy);
    d.workerThreads = r.workerThreads;
    d.queueCapacity = r.queueCapacity;
    d.sendAttempts = r.sendAttempts;
    d.sendTimeoutMs = r.sendTimeoutMs;
    d.maxSnapshotBytes = r.maxSnapshotBytes;
    d.maxSnapshotDepth = r.maxSnapshotDepth;
    d.shutdownTimeoutMs = r.shutdownTimeoutMs;
    d.plan.sources = Json.read("{\"sources\":" + r.sourcesJson + "}", ScenePlan.class).sources;
    d.fixtures = Json.read("{\"fixtures\":" + r.fixturesJson + "}", Design.class).fixtures;
    for (CaptureRow row : mapper.captures(key)) d.points.add(readCapture(row));
    for (RuleRow row : mapper.rules(key)) d.plan.checks.add(readRule(row));
    for (ExecutorRow row : mapper.executors(key))
      d.plan.executors.put(row.mapKey, readExecutor(row));
    return d;
  }
  /** 从发布快照直接读取冻结SDK产物，不重跑生成器。 */
  JsonNode artifact(String key) {
    DesignRow r = mapper.design(key);
    if (r == null || r.reconcileJson == null) throw new ProtocolException(409, "该快照尚未发布，没有已发布采集配置");
    return Json.read(r.reconcileJson, JsonNode.class);
  }
  /** 读取采集绑定与样例，保留空值与顺序。 */
  private Point readCapture(CaptureRow r) {
    Point p = new Point();
    p.binding.bindingId = r.bindingId;
    p.binding.appId = r.appId;
    p.binding.sceneId = r.sceneId;
    p.binding.planId = r.planId;
    p.binding.side = r.side;
    p.binding.runId = r.runId;
    p.binding.stage = r.stage;
    p.binding.correlationMode =
        r.correlationMode == null
            ? null
            : CaptureBinding.CorrelationMode.valueOf(r.correlationMode);
    p.binding.resultPath = r.resultPath;
    p.binding.contextPath = r.contextPath;
    p.binding.observedAtPath = r.observedAtPath;
    p.binding.sampleRate = r.sampleRate;
    p.principal = r.principal;
    p.method = r.methodSignature;
    p.timing = r.timing;
    p.binding.keyPaths =
        Json.read("{\"keyPaths\":" + r.keyPathsJson + "}", CaptureBinding.class).keyPaths;
    p.binding.keyTransforms =
        Json.read("{\"keyTransforms\":" + r.keyTransformsJson + "}", CaptureBinding.class)
            .keyTransforms;
    p.sample = Json.read(r.sampleJson, JsonNode.class);
    return p;
  }
  /** 合并单独存放的Lua正文与动态表达式。 */
  private CheckSpec readRule(RuleRow r) {
    CheckSpec s = new CheckSpec();
    s.checkId = r.checkId;
    s.mode = r.ruleMode == null ? null : RuleMode.valueOf(r.ruleMode);
    s.validatorId = r.validatorId;
    s.ruleType = r.ruleType;
    s.executorRef = r.executorRef;
    s.required = r.requiredFlag;
    s.params = Json.read(r.expressionJson, JsonNode.class);
    if (r.scriptContent != null) ((ObjectNode) s.params).put("script", r.scriptContent);
    return s;
  }
  /** 读取执行器地址、身份和超时。 */
  private ExecutorSpec readExecutor(ExecutorRow r) {
    ExecutorSpec e = new ExecutorSpec();
    e.executorRef = r.executorRef;
    e.principal = r.principal;
    e.endpoint = r.endpoint;
    e.type = r.executorType == null ? null : ExecutorType.valueOf(r.executorType);
    e.timeoutMs = r.timeoutMs;
    return e;
  }
  /** 允许未完成草稿的空枚举值。 */
  private String name(Enum<?> value) {
    return value == null ? null : value.name();
  }
  /** 写库前约束字段长度，避免由数据库截断配置。 */
  static void length(String value, int max, String field) {
    Json.require(value == null || value.length() <= max, field + " 超过长度上限 " + max);
  }
}
