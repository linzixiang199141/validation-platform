package io.reconcile.designer;

import static io.reconcile.designer.model.DesignModels.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import io.reconcile.api.exception.ProtocolException;
import io.reconcile.api.model.Models.*;
import io.reconcile.api.support.Json;
import io.reconcile.engine.RuleEngine;
import io.reconcile.engine.operator.RuleOperatorRegistry;
import io.reconcile.engine.operator.ValueResolver;
import io.reconcile.engine.spi.RuleExecutor;
import io.reconcile.sdk.capture.CaptureBinding;
import io.reconcile.sdk.capture.DeliveryOptions;
import io.reconcile.sdk.context.PropagationOptions;
import io.reconcile.sdk.key.RuleKeyResolver;
import java.util.*;
import java.util.concurrent.Semaphore;

/** 无数据库的设计服务；生成采集配置、固定规则计划并调用真实引擎试算，不向业务侧发送消息。 */
public final class DesignService {
  /** 已部署规则引擎，与线上使用相同目录及平台扩展。 */
  private final RuleEngine engine;
  /** 发布前规则结构校验器。 */
  private final RuleDraftValidator validator;
  /** 有界轨迹取值器，只用于内置规则的试算说明。 */
  private final ValueResolver resolver;
  /** 样例关联键算法与业务 SDK 完全共用。 */
  private final RuleKeyResolver keys = new RuleKeyResolver();
  /** 避免页面重复提交导致无限并行试算；不替代生产租户限流。 */
  private final Semaphore slots = new Semaphore(2);
  /** 构造设计服务并注册平台已部署的可信扩展。 */
  public DesignService(RuleOperatorRegistry operators, Map<String, RuleExecutor> extensions) {
    this.engine = new RuleEngine(operators);
    extensions.forEach(engine::register);
    this.validator = new RuleDraftValidator(operators);
    this.resolver = new ValueResolver(operators);
  }
  /** 生成并试算；全流程最多两个并发，样例最多十组，单次请求最多二十秒的协作式预算。 */
  public Preview preview(Design incoming) {
    if (!slots.tryAcquire()) throw new ProtocolException(429, "试算繁忙，请稍后重试");
    try {
      return generate(Json.copy(incoming, Design.class));
    } finally {
      slots.release();
    }
  }
  /** 固定草稿、构造场景和 SDK 配置，并为每组样例执行全部规则。 */
  private Preview generate(Design d) {
    Preview out = new Preview();
    ScenePlan plan = d.plan;
    Json.require(plan != null, "缺少场景计划");
    Json.id(plan.appId);
    Json.id(plan.sceneId);
    Json.id(plan.planId);
    Json.id(d.runId);
    Json.id(d.stage);
    Json.require(plan.validationType != null, "请选择 ValidationType");
    Json.require(
        d.points != null && !d.points.isEmpty() && d.points.size() <= 16, "采集点数量必须为 1..16");
    Json.require(d.fixtures != null && d.fixtures.size() <= 9, "附加样例最多 9 组");
    d.validate();
    Json.require(d.propagation != null, "缺少上下文传递配置");
    d.propagation.validate();
    Json.require(
        Double.isFinite(d.sampleRate)
            && d.sampleRate >= 0
            && d.sampleRate <= 1
            && d.correlationMode != null,
        "采样比例或关联方式非法");
    Json.require(
        plan.evidenceTimeoutMs > 0 && plan.evidenceTimeoutMs <= 604800000L, "到期时间范围为 1ms..7天");
    Json.require(
        plan.checks != null && plan.executors != null && plan.checks.size() <= 100, "规则列表或执行器非法");
    Json.require(
        plan.validationType != ValidationType.SINGLE_VALIDATE || d.points.size() == 1,
        "单边校验只能有一个数据侧");
    Json.require(
        plan.validationType != ValidationType.PAIR_COMPARE || d.points.size() >= 2,
        "双边比对至少需要两个数据侧");
    Json.require(
        plan.validationType != ValidationType.OBSERVE_ONLY || plan.checks.isEmpty(),
        "仅观测不允许配置质量规则");
    Json.require(
        plan.validationType == ValidationType.OBSERVE_ONLY
            || plan.checks.stream().anyMatch(c -> c != null && c.required),
        "至少需要一条必需规则");
    if (d.correlationMode == CaptureBinding.CorrelationMode.CONTEXT)
      Json.require(
          d.sharedContextProvided || (d.scopeMethod != null && !d.scopeMethod.isEmpty()),
          "CONTEXT 模式必须配置公共入口或确认已有上下文传播");
    plan.sources = new LinkedHashMap<>();
    Json.require(!d.fileBuffer.enabled, "文件缓冲目录和身份只能由 SDK 部署配置启用");
    ObjectNode config = (ObjectNode) Json.tree(d.snapshot());
    // 文件目录属于实例部署，平台下载的采集规则不覆盖本地持久缓冲设置。
    config.remove("fileBuffer");
    config.set("propagation", Json.tree(d.propagation));
    for (PropagationOptions.Channel channel : d.propagation.channels.values())
      if (channel.mode != PropagationOptions.Mode.DISABLED)
        out.warnings.add("上下文通道仅生成配置；过滤器安装、客户端能力、多跳及消息重投须在接入环境验证");
    if (d.deliveryMode == DeliveryOptions.DeliveryMode.SYNC)
      out.warnings.add("SYNC：调用线程等待上报确认，将增加业务或事务回调耗时，等待预算为 sendTimeoutMs");
    else if (d.overflowPolicy == DeliveryOptions.OverflowPolicy.CALLER_RUNS)
      out.warnings.add("CALLER_RUNS：编排队列满时提交线程等待上报，将增加业务或事务回调耗时");
    ArrayNode bindings = config.putArray("bindings");
    ObjectNode methods = config.putObject("methods"), scopes = config.putObject("scopes");
    if (d.correlationMode == CaptureBinding.CorrelationMode.CONTEXT
        && d.scopeMethod != null
        && !d.scopeMethod.isEmpty()) {
      signature(d.scopeMethod);
      scopes.put(d.scopeMethod, plan.sceneId);
      Json.require(
          d.points.stream().noneMatch(p -> p != null && d.scopeMethod.equals(p.method)),
          "公共入口应包围采集点，不能分别在双边采集方法上创建作用域");
    }
    Set<String> bindingIds = new HashSet<>();
    for (Point p : d.points) {
      Json.require(p != null && p.binding != null, "采集点为空");
      CaptureBinding b = p.binding;
      Json.id(b.bindingId);
      Json.id(b.side);
      Json.id(p.principal);
      Json.require(bindingIds.add(b.bindingId) && !plan.sources.containsKey(b.side), "采集点标识或数据侧重复");
      plan.sources.put(b.side, p.principal);
      b.appId = plan.appId;
      b.sceneId = plan.sceneId;
      b.planId = plan.planId;
      b.runId = d.runId;
      b.stage = d.stage;
      b.sampleRate = d.sampleRate;
      b.correlationMode = d.correlationMode;
      RuleDraftValidator.pointer(b.resultPath);
      RuleDraftValidator.pointer(b.contextPath);
      if (b.observedAtPath != null) RuleDraftValidator.pointer(b.observedAtPath);
      Json.require(b.keyPaths != null && b.keyTransforms != null, "关联字段映射不能为空对象引用");
      b.keyPaths.values().forEach(RuleDraftValidator::pointer);
      for (Map.Entry<String, String> t : b.keyTransforms.entrySet())
        Json.require(
            b.keyPaths.containsKey(t.getKey())
                && Arrays.asList("STRING", "DECIMAL").contains(t.getValue()),
            "关联转换只支持 STRING/DECIMAL，且必须有对应字段");
      if (d.correlationMode == CaptureBinding.CorrelationMode.RULE)
        Json.require(!b.keyPaths.isEmpty(), "RULE 模式需要关联字段");
      Json.require(Arrays.asList("RETURN", "AFTER_COMMIT").contains(p.timing), "未知采集时机");
      if (p.method != null && !p.method.isEmpty()) {
        signature(p.method);
        Json.require(!methods.has(p.method), "一个方法只能绑定一个采集点");
        ObjectNode m = methods.putObject(p.method);
        m.put("binding", b.bindingId);
        m.put("timing", p.timing);
        Json.require(
            !b.contextPath.startsWith("/context/")
                && !b.keyPaths.values().stream().anyMatch(v -> v.startsWith("/context/")),
            "当前 AOP 的 context 为空，请从 args/result 提取计算依据；或使用显式 SDK 上报");
      } else
        out.warnings.add(b.bindingId + "：需通过 @ReconcileCapture 或显式 SDK 调用绑定，采集时机为 " + p.timing);
      if ("AFTER_COMMIT".equals(p.timing))
        out.warnings.add(b.bindingId + "：提交后发送依赖真实 Spring 事务；采集依据仍在方法返回时固定");
      bindings.add(Json.tree(b));
    }
    Set<String> ids = new HashSet<>();
    for (CheckSpec check : plan.checks) {
      Json.require(check != null, "规则不能为空");
      Json.id(check.checkId);
      Json.id(check.validatorId);
      Json.id(check.executorRef);
      Json.require(ids.add(check.checkId), "规则标识重复");
      ExecutorSpec executor = plan.executors.get(check.executorRef);
      Json.require(
          executor != null
              && executor.type != null
              && check.executorRef.equals(executor.executorRef),
          "规则引用了不存在的执行器");
      Json.id(executor.principal);
      Json.require(executor.timeoutMs > 0 && executor.timeoutMs <= 300000, "执行器超时范围为 1..300000ms");
      Json.require(check.params != null && Json.write(check.params).length() <= 65536, "规则参数超限");
      if (local(executor.type))
        Json.require("platform".equals(executor.principal), "平台执行器身份必须为 platform");
      else {
        Json.require(
            !"platform".equals(executor.principal)
                && executor.endpoint != null
                && !executor.endpoint.trim().isEmpty(),
            "外部执行器必须配置独立身份和可信地址");
        out.warnings.add(check.checkId + "：外部执行不会在工作台试算触发，需单独联调；当前试算不是外部校验成功证明");
      }
      if (executor.type == ExecutorType.BUILTIN)
        Json.require("BUILTIN".equals(check.validatorId), "内置规则 validatorId 必须为 BUILTIN");
      try {
        validator.validate(check, executor);
        if (executor.type == ExecutorType.BUILTIN && check.mode == RuleMode.COMPLETENESS)
          for (JsonNode side : check.params.path("sides"))
            Json.require(plan.sources.containsKey(side.asText()), "完整性规则引用了未声明的数据侧");
      } catch (IllegalArgumentException error) {
        out.errors.add(check.checkId + "：" + error.getMessage());
      }
    }
    out.plan = plan;
    out.reconcile = config;
    out.digest = Json.digest(Arrays.asList(plan, config));
    if (d.correlationMode == CaptureBinding.CorrelationMode.CONTEXT)
      out.warnings.add("上下文样例使用演示共享键；真实跨线程、RPC 和消息传播需在接入环境验证");
    out.warnings.add("只生成采集配置；不会启动旁路执行、改变业务路由或配置 ROCKETMQ/HTTP 传输凭据");
    Fixture first = new Fixture();
    first.name = "默认样例";
    for (Point p : d.points) first.samples.put(p.binding.side, p.sample);
    List<Fixture> fixtures = new ArrayList<>();
    fixtures.add(first);
    fixtures.addAll(d.fixtures);
    long budget = System.currentTimeMillis() + 20000;
    if (out.errors.isEmpty()) for (Fixture fixture : fixtures) trial(d, fixture, out, budget);
    out.valid = out.errors.isEmpty();
    return out;
  }
  /** 识别能够在平台直接执行的类型，其他类型不在设计环境反向调用。 */
  private boolean local(ExecutorType type) {
    return type == ExecutorType.BUILTIN
        || type == ExecutorType.SCRIPT
        || type == ExecutorType.EXTENSION;
  }
  /** 完整签名只做结构校验；类是否存在以及是否经过代理需在业务应用验证。 */
  private void signature(String method) {
    Json.require(
        method != null
            && method.matches("[A-Za-z_$][A-Za-z0-9_.$]*#[A-Za-z_$][A-Za-z0-9_$]*\\([^()\\s]*\\)"),
        "方法签名格式为 包名.类名#方法名(参数类型)");
  }
  /** 提取实际 SDK 快照、核对关联并使用固定任务执行规则；不向线上实例表写入测试数据。 */
  private void trial(Design d, Fixture f, Preview out, long budget) {
    Json.require(
        f != null
            && f.samples != null
            && f.expected != null
            && f.name != null
            && !f.name.trim().isEmpty(),
        "样例名称、数据和预期不能为空");
    Json.require(f.samples.keySet().equals(d.plan.sources.keySet()), "每组试算样例必须包含全部声明的数据侧");
    Set<String> checkIds = new HashSet<>();
    d.plan.checks.forEach(c -> checkIds.add(c.checkId));
    Json.require(
        checkIds.containsAll(f.expected.keySet()) && !f.expected.containsValue(null),
        "样例预期引用了未知规则或空状态");
    Trial t = new Trial();
    t.name = f.name;
    out.trials.add(t);
    try {
      for (Point p : d.points) {
        CaptureBinding b = p.binding;
        JsonNode root = f.samples.get(b.side);
        Json.require(
            root != null
                && root.isObject()
                && root.path("args").isArray()
                && root.has("result")
                && root.path("context").isObject(),
            "样例根必须包含 args 数组、result 和 context 对象");
        if (p.method != null && !p.method.isEmpty())
          Json.require(
              root.path("context").size() == 0, "配置式 AOP 样例 context 必须为空，请将计算依据放在 args/result");
        JsonNode result = root.at(b.resultPath), evidence = root.at(b.contextPath);
        Json.require(!result.isMissingNode() && !evidence.isMissingNode(), b.side + " 采集路径未命中样例");
        String key =
            d.correlationMode == CaptureBinding.CorrelationMode.RULE
                ? keys.resolve(b, root)
                : "DEMO_SHARED_CONTEXT";
        t.matchKeys.put(b.side, key);
        EvidenceEvent e = new EvidenceEvent();
        e.appId = d.plan.appId;
        e.sceneId = d.plan.sceneId;
        e.planId = d.plan.planId;
        e.runId = d.runId;
        e.stage = d.stage;
        e.side = b.side;
        e.matchKey = key;
        e.eventId = "preview:" + b.side;
        e.observedAt = System.currentTimeMillis();
        if (b.observedAtPath != null) {
          JsonNode time = root.at(b.observedAtPath);
          Json.require(
              time.isIntegralNumber() && time.canConvertToLong() && time.longValue() > 0,
              "观测时间必须为正整数毫秒");
          e.observedAt = time.longValue();
        }
        e.result = result.deepCopy();
        e.evidence = evidence.deepCopy();
        t.results.put(b.side, e);
      }
      Json.require(new HashSet<>(t.matchKeys.values()).size() == 1, "两侧关联键不一致，线上无法归为同一实例");
    } catch (IllegalArgumentException error) {
      out.errors.add(f.name + "：" + error.getMessage());
      return;
    }
    for (CheckSpec rule : d.plan.checks) {
      ExecutorSpec executor = d.plan.executors.get(rule.executorRef);
      if (!local(executor.type)) continue;
      if (System.currentTimeMillis() >= budget) {
        out.errors.add("试算总预算超过 20 秒，请减少样例或规则");
        return;
      }
      ValidationTask task = new ValidationTask();
      task.taskId = "designer-preview";
      task.caseId = "designer-preview";
      task.appId = d.plan.appId;
      task.sceneId = d.plan.sceneId;
      task.executor = executor;
      task.validationType = d.plan.validationType;
      task.executorRef = rule.executorRef;
      task.principal = executor.principal;
      task.results = t.results;
      task.checks.add(rule);
      task.deadlineAt = Math.min(budget, System.currentTimeMillis() + executor.timeoutMs);
      CheckResult result = engine.execute(task, rule);
      t.checks.add(result);
      boolean declared = f.expected.containsKey(rule.checkId);
      if (declared && f.expected.get(rule.checkId) != result.status)
        out.errors.add(
            f.name
                + "/"
                + rule.checkId
                + "：实际 "
                + result.status
                + " 与预期 "
                + f.expected.get(rule.checkId)
                + " 不一致");
      if (result.status == CheckStatus.ERROR
          || (!declared && result.status == CheckStatus.UNCOMPARABLE))
        out.errors.add(f.name + "/" + rule.checkId + "：" + result.reasonCode);
      if (result.status == CheckStatus.FAIL)
        out.warnings.add(f.name + "/" + rule.checkId + "：检测到差异，配置有效不表示业务结果正确");
      if (result.status == CheckStatus.SKIP)
        out.warnings.add(f.name + "/" + rule.checkId + "：样例未覆盖规则执行，请增加适用样例");
      if (executor.type == ExecutorType.BUILTIN) {
        List<Step> steps = new ArrayList<>();
        for (String operand : Arrays.asList("when", "left", "right", "assertion"))
          if (rule.params.has(operand))
            trace(rule.params.get(operand), Json.tree(task), operand, steps, budget);
        t.traces.put(rule.checkId, steps);
      }
    }
  }
  /** 记录顶层和二元子表达式；集合以整体结果展示，最多 64 项，避免明细轨迹膨胀。 */
  private void trace(
      JsonNode node, JsonNode root, String location, List<Step> output, long deadline) {
    if (output.size() >= 64 || System.currentTimeMillis() >= deadline) return;
    if (node.has("op"))
      for (int i = 0; i < node.path("args").size(); i++)
        trace(node.path("args").get(i), root, location + ".args[" + i + "]", output, deadline);
    Step step = new Step();
    step.location = location;
    step.expression = node;
    try {
      step.value = resolver.resolve(node, root);
    } catch (RuntimeException error) {
      step.error = error.getMessage();
    }
    output.add(step);
  }
}
