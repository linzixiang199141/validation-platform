package io.reconcile.engine.operator;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import java.util.*;

/** 独立有界取值解释器；组合 JSON Pointer、表达式、对象构造、集合流水线和聚合，不依赖平台任务协议。 */
public final class ValueResolver {
  /** 单个数组和展开后数组允许的最大长度。 */
  public static final int MAX_ITEMS = 10000;
  /** 配置表达式最大嵌套深度。 */
  public static final int MAX_DEPTH = 16;
  /** 一次取值允许的节点和逐项操作预算，防止多层集合组合放大工作量。 */
  public static final int MAX_OPERATIONS = 100000;
  /** 启动时固定的计算算子目录。 */
  private final RuleOperatorRegistry operators;
  /** 取值节点按结构名分派，不使用 switch。 */
  private final Map<String, NodeResolver> nodes;
  /** 集合步骤按明确操作名分派，禁止任意脚本或反射调用。 */
  private final Map<String, CollectionStep> steps;

  /** 节点解释接口，预算和根数据始终从当前执行帧继承。 */
  @FunctionalInterface
  private interface NodeResolver {
    /** 解析当前配置节点。 */
    JsonNode resolve(JsonNode spec, Frame frame, int depth);
  }
  /** 集合步骤接口，每一步产生一个有界数组。 */
  @FunctionalInterface
  private interface CollectionStep {
    /** 在当前集合范围执行一个筛选、投影或展开步骤。 */
    JsonNode apply(JsonNode rows, JsonNode spec, Frame frame, int depth);
  }
  /** 单次调用的共享工作预算，不跨线程共享，也不在嵌套取值时重置。 */
  private static final class Budget {
    /** 剩余节点和逐项操作次数。 */
    private int remaining = MAX_OPERATIONS;
    /** 消费一次工作额度，超限属于规则执行错误。 */
    private void spend() {
      if (--remaining < 0)
        throw new IllegalArgumentException("Evaluation operation limit exceeded");
    }
  }
  /** 当前作用域：ROOT 始终是最初输入，CURRENT 在集合中指向当前元素。 */
  private static final class Frame {
    /** 整个输入文档，显式 ROOT 取值使用。 */
    private final JsonNode root;
    /** 当前集合元素，顶层与 root 相同。 */
    private final JsonNode current;
    /** 当前调用共享预算。 */
    private final Budget budget;
    /** 创建只读执行帧。 */
    private Frame(JsonNode root, JsonNode current, Budget budget) {
      this.root = root;
      this.current = current;
      this.budget = budget;
    }
    /** 进入集合元素时保留根输入及剩余预算。 */
    private Frame item(JsonNode value) {
      return new Frame(root, value, budget);
    }
  }

  /** 注入目录并冻结；节点处理器只编排取值，具体计算仍来自可扩展算子。 */
  public ValueResolver(RuleOperatorRegistry operators) {
    this.operators = Objects.requireNonNull(operators).freeze();
    Map<String, NodeResolver> n = new LinkedHashMap<>();
    n.put("literal", (spec, frame, depth) -> spec.get("literal"));
    n.put("path", this::path);
    n.put("op", this::expression);
    n.put("object", this::object);
    n.put("select", this::select);
    n.put("aggregate", this::aggregate);
    nodes = Collections.unmodifiableMap(n);
    Map<String, CollectionStep> s = new LinkedHashMap<>();
    s.put("FILTER", this::filter);
    s.put("PROJECT", this::project);
    s.put("FLATTEN", this::flatten);
    steps = Collections.unmodifiableMap(s);
  }
  /** 开始一次独立求值，调用结束后不会保留业务数据引用。 */
  public JsonNode resolve(JsonNode spec, JsonNode root) {
    Objects.requireNonNull(root, "root");
    return resolve(spec, new Frame(root, root, new Budget()), 0);
  }
  /** 明确选择唯一节点类型；多种结构同时出现时拒绝，避免配置歧义。 */
  private JsonNode resolve(JsonNode spec, Frame frame, int depth) {
    frame.budget.spend();
    if (depth > MAX_DEPTH) throw new IllegalArgumentException("Expression too deep");
    if (!spec.isObject()) throw new IllegalArgumentException("Value node must be an object");
    NodeResolver resolver = null;
    for (Map.Entry<String, NodeResolver> entry : nodes.entrySet())
      if (spec.has(entry.getKey())) {
        if (resolver != null) throw new IllegalArgumentException("Ambiguous value node");
        resolver = entry.getValue();
      }
    if (resolver == null) throw new IllegalArgumentException("Unknown value node");
    JsonNode value =
        Objects.requireNonNull(resolver.resolve(spec, frame, depth), "Operator returned null");
    if (value.isMissingNode()) throw new MissingRuleInputException("MISSING_VALUE");
    checkSize(value);
    // 原 literal 语义保留：字面量直接使用，不执行附加 transform。
    if (!spec.has("literal") && spec.has("transform")) {
      String name = spec.path("transform").asText();
      if (!name.isEmpty())
        value =
            Objects.requireNonNull(
                operators.transformer(name).transform(value, spec), "Transformer returned null");
    }
    checkSize(value);
    return value;
  }
  /** 支持任意层级对象和固定数组下标；JSON Pointer 的 ~0/~1 转义由 Jackson 处理。 */
  private JsonNode path(JsonNode spec, Frame frame, int depth) {
    if (!spec.path("path").isTextual())
      throw new IllegalArgumentException("Text JSON Pointer required");
    String pointer = spec.path("path").asText();
    if (!pointer.isEmpty() && !pointer.startsWith("/"))
      throw new IllegalArgumentException("JSON Pointer required");
    String scope = spec.path("scope").asText("CURRENT");
    if (!"CURRENT".equals(scope) && !"ROOT".equals(scope))
      throw new IllegalArgumentException("Unknown value scope");
    JsonNode value = ("ROOT".equals(scope) ? frame.root : frame.current).at(pointer);
    if (value.isMissingNode() || value.isNull())
      throw new MissingRuleInputException("MISSING_INPUT:" + pointer);
    return value;
  }
  /** 求解两个可嵌套操作数，保持原 AND/OR 两侧均求值的语义。 */
  private JsonNode expression(JsonNode spec, Frame frame, int depth) {
    JsonNode args = spec.path("args");
    if (!args.isArray() || args.size() != 2)
      throw new IllegalArgumentException("Binary expression required");
    JsonNode a = resolve(args.get(0), frame, depth + 1), b = resolve(args.get(1), frame, depth + 1);
    return operators.expression(spec.path("op").asText()).evaluate(a, b, spec);
  }
  /** 构建统一字段对象，可嵌套对象或集合，解决新老明细字段名称不一致的问题。 */
  private JsonNode object(JsonNode spec, Frame frame, int depth) {
    JsonNode fields = spec.path("object");
    if (!fields.isObject() || fields.size() > 1000)
      throw new IllegalArgumentException("Invalid projection object");
    ObjectNode result = JsonNodeFactory.instance.objectNode();
    Iterator<Map.Entry<String, JsonNode>> iterator = fields.fields();
    while (iterator.hasNext()) {
      Map.Entry<String, JsonNode> entry = iterator.next();
      result.set(entry.getKey(), resolve(entry.getValue(), frame, depth + 1));
    }
    return result;
  }
  /** 解释显式集合步骤，来源可以是另一次选择或聚合计算结果。 */
  private JsonNode select(JsonNode spec, Frame frame, int depth) {
    JsonNode selection = spec.path("select"), pipeline = selection.path("steps");
    if (!pipeline.isArray() || pipeline.size() > 32)
      throw new IllegalArgumentException("Selection steps required, max 32");
    JsonNode rows = resolve(selection.path("source"), frame, depth + 1);
    array(rows);
    for (JsonNode step : pipeline) {
      frame.budget.spend();
      CollectionStep handler = steps.get(step.path("operation").asText());
      if (handler == null) throw new IllegalArgumentException("Unknown collection step");
      rows = handler.apply(rows, step, frame, depth + 1);
      array(rows);
    }
    return rows;
  }
  /** 对每项求布尔条件，缺字段或非布尔不会被静默当成不匹配。 */
  private JsonNode filter(JsonNode rows, JsonNode spec, Frame frame, int depth) {
    ArrayNode output = JsonNodeFactory.instance.arrayNode();
    for (JsonNode row : rows) {
      frame.budget.spend();
      if (RuleValues.bool(resolve(spec.path("predicate"), frame.item(row), depth)))
        append(output, row, frame);
    }
    return output;
  }
  /** 为每项构建值或对象，嵌套选择时 CURRENT 会进入内层元素，ROOT 保持不变。 */
  private JsonNode project(JsonNode rows, JsonNode spec, Frame frame, int depth) {
    ArrayNode output = JsonNodeFactory.instance.arrayNode();
    for (JsonNode row : rows) {
      frame.budget.spend();
      append(output, resolve(spec.path("value"), frame.item(row), depth), frame);
    }
    return output;
  }
  /** 展开每项中的一个数组；多层数组显式串联多个 FLATTEN，不执行隐式无限递归。 */
  private JsonNode flatten(JsonNode rows, JsonNode spec, Frame frame, int depth) {
    ArrayNode output = JsonNodeFactory.instance.arrayNode();
    for (JsonNode row : rows) {
      frame.budget.spend();
      JsonNode nested = resolve(spec.path("value"), frame.item(row), depth);
      array(nested);
      for (JsonNode child : nested) append(output, child, frame);
    }
    return output;
  }
  /** 聚合可以出现在表达式、投影或比较操作数中，统一走输入上限检查。 */
  private JsonNode aggregate(JsonNode spec, Frame frame, int depth) {
    JsonNode rows = resolve(spec.path("source"), frame, depth + 1);
    array(rows);
    for (JsonNode ignored : rows) frame.budget.spend();
    return operators.aggregate(spec.path("aggregate").asText()).aggregate(rows, spec);
  }
  /** 每次输出元素都累计预算并限制展开后的总长度。 */
  private void append(ArrayNode output, JsonNode value, Frame frame) {
    frame.budget.spend();
    if (output.size() >= MAX_ITEMS)
      throw new IllegalArgumentException("Collection output too large");
    output.add(value);
  }
  /** 检查数组形态，空数组允许流转，最终语义交给 COUNT/SUM/ALL/ANY 等算子。 */
  private void array(JsonNode value) {
    if (!value.isArray()) throw new MissingRuleInputException("ARRAY_REQUIRED");
    checkSize(value);
  }
  /** 扩展的输出数组也不得超出上限。 */
  private void checkSize(JsonNode value) {
    if (value.isArray() && value.size() > MAX_ITEMS)
      throw new IllegalArgumentException("Collection input too large");
  }
}
