package io.reconcile.engine.executor;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import io.reconcile.api.model.Models.*;
import io.reconcile.api.support.Json;
import io.reconcile.engine.model.ValidationContext;
import io.reconcile.engine.spi.RuleValidator;
import java.util.*;

/** 平台原子规则集合。JSON Pointer 严格取值，缺失与 null 单独判定，数字使用 BigDecimal。 */
public final class BuiltinRules implements RuleValidator {
  /** 旧原子配置的执行函数，输入已完成共同的字段存在性检查。 */
  @FunctionalInterface
  private interface AtomicHandler {
    /** 执行本原子规则，保留原始状态码和实际/期望快照。 */
    CheckResult evaluate(String id, JsonNode actual, JsonNode expected, JsonNode params);
  }
  /** 原子名称到独立方法的映射，构造后不再变更。 */
  private final Map<String, AtomicHandler> handlers;

  /** 初始化原子派发表，兼容名称与表达式比较名称保持各自的稳定语义。 */
  public BuiltinRules() {
    Map<String, AtomicHandler> rules = new LinkedHashMap<>();
    rules.put("TYPE", this::type);
    rules.put("IN", this::in);
    rules.put("UNIQUE", this::unique);
    rules.put("SIZE", this::size);
    rules.put("RANGE", this::range);
    rules.put("EQ", (id, a, b, p) -> equality(id, a, b, p, false));
    rules.put("NE", (id, a, b, p) -> equality(id, a, b, p, true));
    rules.put("GT", (id, a, b, p) -> ordered(id, a, b, p, n -> n > 0));
    rules.put("GTE", (id, a, b, p) -> ordered(id, a, b, p, n -> n >= 0));
    rules.put("LT", (id, a, b, p) -> ordered(id, a, b, p, n -> n < 0));
    rules.put("LTE", (id, a, b, p) -> ordered(id, a, b, p, n -> n <= 0));
    rules.put("TOLERANCE", this::tolerance);
    handlers = Collections.unmodifiableMap(rules);
  }

  /** 平台内置原子算子白名单，未知算子拒绝而非自动执行任意表达式。 */
  public static final Set<String> TYPES =
      Collections.unmodifiableSet(
          new HashSet<>(
              Arrays.asList(
                  "EXISTS",
                  "TYPE",
                  "IN",
                  "EQ",
                  "NE",
                  "GT",
                  "GTE",
                  "LT",
                  "LTE",
                  "RANGE",
                  "TOLERANCE",
                  "UNIQUE",
                  "SIZE",
                  "WHEN")));

  /** 执行单条业务/原子校验并返回标准结果，不能修改真实业务数据。 */
  @Override
  public CheckResult validate(ValidationContext c) {
    ObjectNode root = (ObjectNode) Json.tree(c.task);
    root.set("supplemental", c.supplementalEvidence);
    return evaluate(c.check.checkId, c.check.ruleType, c.check.params, root, 0);
  }

  /** 递归执行白名单原子规则，限制嵌套深度，缺失输入不视为通过。 */
  private CheckResult evaluate(String id, String type, JsonNode p, JsonNode root, int depth) {
    if (type == null || !TYPES.contains(type) || depth > 8)
      return CheckResult.of(id, CheckStatus.ERROR, "INVALID_RULE");
    if ("WHEN".equals(type)) {
      JsonNode condition = p.path("condition"), assertion = p.path("assertion");
      CheckResult gate =
          evaluate(id, condition.path("type").asText(), condition.path("params"), root, depth + 1);
      if (gate.status == CheckStatus.FAIL)
        return CheckResult.of(id, CheckStatus.SKIP, "CONDITION_NOT_APPLICABLE");
      if (gate.status != CheckStatus.PASS) return gate;
      return evaluate(
          id, assertion.path("type").asText(), assertion.path("params"), root, depth + 1);
    }
    String path = p.path("actualPath").asText("");
    if (!path.startsWith("/")) return CheckResult.of(id, CheckStatus.ERROR, "INVALID_JSON_POINTER");
    JsonNode a = root.at(path);
    JsonNode b =
        p.has("expectedPath") ? root.at(p.get("expectedPath").asText()) : p.path("expected");
    if ("EXISTS".equals(type))
      return result(id, !a.isMissingNode() && !a.isNull(), a, BooleanNode.TRUE);
    if (a.isMissingNode() || a.isNull())
      return CheckResult.of(id, CheckStatus.UNCOMPARABLE, "MISSING_ACTUAL");
    AtomicHandler handler = handlers.get(type);
    if (handler == null) return CheckResult.of(id, CheckStatus.ERROR, "INVALID_RULE");
    return handler.evaluate(id, a, b, p);
  }
  /** 校验 JSON 类型，保持历史 ruleType 的错误码和空值语义。 */
  private CheckResult type(String id, JsonNode a, JsonNode b, JsonNode p) {
    boolean pass;
    pass = typeName(a).equals(p.path("expected").asText());

    return result(id, pass, a, b.isMissingNode() ? p : b);
  }
  /** 校验枚举取值，保持历史 ruleType 的错误码和空值语义。 */
  private CheckResult in(String id, JsonNode a, JsonNode b, JsonNode p) {
    boolean pass;
    if (!b.isArray()) return CheckResult.of(id, CheckStatus.ERROR, "EXPECTED_ARRAY_REQUIRED");
    pass = false;
    for (JsonNode option : b) if (equal(a, option)) pass = true;

    return result(id, pass, a, b.isMissingNode() ? p : b);
  }
  /** 校验数组键唯一性，保持历史 ruleType 的错误码和空值语义。 */
  private CheckResult unique(String id, JsonNode a, JsonNode b, JsonNode p) {
    boolean pass;
    if (!a.isArray()) return CheckResult.of(id, CheckStatus.UNCOMPARABLE, "ACTUAL_ARRAY_REQUIRED");
    Set<String> seen = new HashSet<>();
    pass = true;
    for (JsonNode item : a) {
      JsonNode key = p.has("itemPath") ? item.at(p.get("itemPath").asText()) : item;
      if (key.isMissingNode() || key.isNull())
        return CheckResult.of(id, CheckStatus.UNCOMPARABLE, "MISSING_ITEM_KEY");
      if (!seen.add(Json.digest(key))) pass = false;
    }

    return result(id, pass, a, b.isMissingNode() ? p : b);
  }
  /** 校验数组长度，保持历史 ruleType 的错误码和空值语义。 */
  private CheckResult size(String id, JsonNode a, JsonNode b, JsonNode p) {
    boolean pass;
    if (!a.isArray()) return CheckResult.of(id, CheckStatus.UNCOMPARABLE, "ACTUAL_ARRAY_REQUIRED");
    if (!b.isIntegralNumber())
      return CheckResult.of(id, CheckStatus.ERROR, "EXPECTED_SIZE_REQUIRED");
    pass = a.size() == b.intValue();

    return result(id, pass, a, b.isMissingNode() ? p : b);
  }
  /** 校验包含边界的数字范围，保持历史 ruleType 的错误码和空值语义。 */
  private CheckResult range(String id, JsonNode a, JsonNode b, JsonNode p) {
    boolean pass;
    if (!a.isNumber() || !p.path("min").isNumber() || !p.path("max").isNumber())
      return CheckResult.of(id, CheckStatus.UNCOMPARABLE, "NUMBER_REQUIRED");
    pass =
        a.decimalValue().compareTo(p.get("min").decimalValue()) >= 0
            && a.decimalValue().compareTo(p.get("max").decimalValue()) <= 0;

    return result(id, pass, a, b.isMissingNode() ? p : b);
  }
  /** 严格类型相等或不等，缺少期望值不参与比较。 */
  private CheckResult equality(String id, JsonNode a, JsonNode b, JsonNode p, boolean negate) {
    if (b.isMissingNode()) return CheckResult.of(id, CheckStatus.UNCOMPARABLE, "MISSING_EXPECTED");
    if (!typeName(a).equals(typeName(b)))
      return CheckResult.of(id, CheckStatus.UNCOMPARABLE, "TYPE_MISMATCH");
    boolean pass = equal(a, b);
    return result(id, negate ? !pass : pass, a, b);
  }
  /** 以独立谓词表达数值关系，不通过算子名称条件链派发。 */
  private CheckResult ordered(
      String id, JsonNode a, JsonNode b, JsonNode p, java.util.function.IntPredicate relation) {
    if (b.isMissingNode()) return CheckResult.of(id, CheckStatus.UNCOMPARABLE, "MISSING_EXPECTED");
    if (!a.isNumber() || !b.isNumber())
      return CheckResult.of(id, CheckStatus.UNCOMPARABLE, "NUMBER_REQUIRED");
    return result(id, relation.test(a.decimalValue().compareTo(b.decimalValue())), a, b);
  }
  /** 兼容旧容差参数校验错误码，数值比较仍为精确十进制。 */
  private CheckResult tolerance(String id, JsonNode a, JsonNode b, JsonNode p) {
    if (b.isMissingNode()) return CheckResult.of(id, CheckStatus.UNCOMPARABLE, "MISSING_EXPECTED");
    if (!a.isNumber() || !b.isNumber())
      return CheckResult.of(id, CheckStatus.UNCOMPARABLE, "NUMBER_REQUIRED");
    JsonNode tol = p.path("tolerance");
    if (!tol.isNumber() || tol.decimalValue().signum() < 0)
      return CheckResult.of(id, CheckStatus.ERROR, "INVALID_TOLERANCE");
    return result(
        id,
        a.decimalValue().subtract(b.decimalValue()).abs().compareTo(tol.decimalValue()) <= 0,
        a,
        b);
  }

  /** 构造原子判定结果并保留实际值/期望值，便于差异定位。 */
  private CheckResult result(String id, boolean pass, JsonNode a, JsonNode b) {
    CheckResult r =
        CheckResult.of(
            id,
            pass ? CheckStatus.PASS : CheckStatus.FAIL,
            pass ? "ASSERTION_PASSED" : "ASSERTION_FAILED");
    r.actual = a;
    r.expected = b;
    return r;
  }

  /** 数字按数学值比较，其他 JSON 类型保持严格语义。 */
  private boolean equal(JsonNode a, JsonNode b) {
    return a.isNumber() && b.isNumber()
        ? a.decimalValue().compareTo(b.decimalValue()) == 0
        : a.equals(b);
  }

  /** 将 JSON 节点映射为稳定类型名称，区分缺失、null、数字与字符串。 */
  private String typeName(JsonNode n) {
    return n.isNumber()
        ? "NUMBER"
        : n.isTextual()
            ? "STRING"
            : n.isBoolean()
                ? "BOOLEAN"
                : n.isArray() ? "ARRAY" : n.isObject() ? "OBJECT" : n.isNull() ? "NULL" : "MISSING";
  }
}
