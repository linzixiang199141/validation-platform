package io.reconcile.designer;

import static io.reconcile.engine.operator.OperatorDefinition.Category.*;

import com.fasterxml.jackson.core.JsonPointer;
import com.fasterxml.jackson.databind.JsonNode;
import io.reconcile.api.model.Models.*;
import io.reconcile.api.support.Json;
import io.reconcile.engine.operator.OperatorDefinition;
import io.reconcile.engine.operator.OperatorParameter;
import io.reconcile.engine.operator.RuleOperatorRegistry;
import io.reconcile.engine.operator.ValueResolver;
import java.util.*;
import java.util.function.Consumer;

/** 发布前遍历全部规则分支，校验节点、已部署算子和必填参数，避免条件未命中掩盖配置错误。 */
public final class RuleDraftValidator {
  /** 当前服务实际部署的算子目录。 */
  private final RuleOperatorRegistry operators;
  /** 模式处理映射，新增模式不使用 switch。 */
  private final Map<RuleMode, Consumer<JsonNode>> modes = new EnumMap<>(RuleMode.class);
  /** 固定目录并注册已支持的规则形态。 */
  public RuleDraftValidator(RuleOperatorRegistry operators) {
    this.operators = operators;
    modes.put(RuleMode.FIELD_COMPARE, this::comparison);
    modes.put(RuleMode.AGGREGATE_COMPARE, this::comparison);
    modes.put(
        RuleMode.ASSERTION,
        p -> {
          if (p.has("when")) node(p.get("when"), 0);
          node(p.path("assertion"), 0);
        });
    modes.put(
        RuleMode.COMPLETENESS,
        p -> {
          Json.require(p.path("sides").isArray() && p.path("sides").size() > 0, "完整性规则必须指定 sides");
          p.path("sides").forEach(s -> Json.id(s.asText()));
        });
  }
  /** 内置规则校验全部分支；脚本和扩展参数交由对应执行器处理。 */
  public void validate(CheckSpec check, ExecutorSpec executor) {
    Json.require(check.mode != null, "请选择 RuleMode");
    Json.require(check.params != null && check.params.isObject(), "规则参数必须是对象");
    if (executor.type == ExecutorType.BUILTIN) {
      Consumer<JsonNode> mode = modes.get(check.mode);
      Json.require(mode != null, "未支持的规则模式");
      mode.accept(check.params);
    }
    if (executor.type == ExecutorType.SCRIPT) {
      Json.require(
          check.params.path("script").isTextual()
              && !check.params.path("script").asText().trim().isEmpty()
              && check.params.path("script").asText().length() <= 16384,
          "Lua 脚本必须为 1..16384 字符");
    }
  }
  /** 比较操作两边均为合法取值节点，并且比较算子已经部署。 */
  private void comparison(JsonNode params) {
    node(params.path("left"), 0);
    node(params.path("right"), 0);
    operator(COMPARISON, params.path("operator").asText("EQUAL"), params);
  }
  /** 检查 JSON Pointer，限制错误转义，禁止伪装成 JSONPath 的路径。 */
  public static void pointer(String value) {
    Json.require(
        value != null
            && (value.isEmpty() || value.startsWith("/"))
            && !value.matches(".*~(?![01]).*"),
        "字段路径必须是合法 JSON Pointer");
    JsonPointer.compile(value);
  }
  /** 递归检查表达式、聚合、对象投影和集合流水线，深度与运行引擎保持相同上限。 */
  private void node(JsonNode n, int depth) {
    Json.require(depth <= ValueResolver.MAX_DEPTH && n.isObject(), "取值节点非法或嵌套超过 16 层");
    List<String> kinds = Arrays.asList("literal", "path", "op", "object", "select", "aggregate");
    Json.require(kinds.stream().filter(n::has).count() == 1, "每个取值节点必须只有一种结构");
    if (n.has("path")) {
      Json.require(n.get("path").isTextual(), "path 必须为文本");
      pointer(n.get("path").asText());
      Json.require(
          Arrays.asList("CURRENT", "ROOT").contains(n.path("scope").asText("CURRENT")), "非法取值作用域");
    }
    if (n.has("op")) {
      operator(EXPRESSION, n.path("op").asText(), n);
      Json.require(n.path("args").isArray() && n.path("args").size() == 2, "表达式需要两个操作数");
      n.path("args").forEach(a -> node(a, depth + 1));
    }
    if (n.has("object")) {
      Json.require(
          n.path("object").isObject() && n.path("object").size() <= 1000, "投影字段必须为对象且不超过 1000 个");
      n.path("object").forEach(a -> node(a, depth + 1));
    }
    if (n.has("aggregate")) {
      operator(AGGREGATE, n.path("aggregate").asText(), n);
      node(n.path("source"), depth + 1);
      for (String key : Arrays.asList("itemPath", "keyPath", "valuePath"))
        if (n.has(key)) pointer(n.path(key).asText());
    }
    if (n.has("select")) {
      JsonNode s = n.path("select");
      node(s.path("source"), depth + 1);
      Json.require(s.path("steps").isArray() && s.path("steps").size() <= 32, "集合步骤必须为数组且不超过 32 个");
      for (JsonNode step : s.path("steps")) {
        String op = step.path("operation").asText();
        Json.require(Arrays.asList("FILTER", "PROJECT", "FLATTEN").contains(op), "未知集合步骤");
        node(step.path("FILTER".equals(op) ? "predicate" : "value"), depth + 1);
      }
    }
    if (n.has("transform")) {
      Json.require(!n.has("literal"), "常量节点不支持附加转换，请直接填写目标类型常量");
      operator(TRANSFORMER, n.path("transform").asText(), n);
    }
  }
  /** 校验实际目录与元数据参数；元数据描述以外的业务类型仍由试算和线上引擎判定。 */
  private void operator(OperatorDefinition.Category category, String name, JsonNode options) {
    OperatorDefinition d =
        operators.catalog().stream()
            .filter(x -> x.category == category && x.name.equals(name))
            .findFirst()
            .orElseThrow(() -> new IllegalArgumentException("未部署算子：" + category + "/" + name));
    for (OperatorParameter p : d.parameters) {
      JsonNode v = options.get(p.name);
      Json.require(!p.required || (v != null && !v.isNull()), "算子 " + name + " 缺少参数 " + p.name);
      if (v == null) continue;
      if ("STRING".equals(p.type)) Json.require(v.isTextual(), p.name + " 必须为文本");
      if ("NUMBER".equals(p.type)) Json.require(v.isNumber(), p.name + " 必须为数值");
      if ("OBJECT".equals(p.type)) Json.require(v.isObject(), p.name + " 必须为对象");
    }
  }
}
