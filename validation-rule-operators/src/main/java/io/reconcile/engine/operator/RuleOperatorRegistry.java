package io.reconcile.engine.operator;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/** 平台算子注册表。四类独立命名空间，启动时注册，执行器创建时冻结；禁止覆盖已发布的算子语义。 */
public final class RuleOperatorRegistry {
  /** 字段转换名称到只读线程安全实现的映射，默认包含平台内置能力。 */
  private final Map<String, ValueTransformer> transformers = new ConcurrentHashMap<>();
  /** 比较名称到只读线程安全实现的映射，默认包含平台内置能力。 */
  private final Map<String, ComparisonOperator> comparisons = new ConcurrentHashMap<>();
  /** 表达式名称到只读线程安全实现的映射，默认包含平台内置能力。 */
  private final Map<String, ExpressionOperator> expressions = new ConcurrentHashMap<>();
  /** 集合名称到只读线程安全实现的映射，默认包含平台内置能力。 */
  private final Map<String, AggregateOperator> aggregates = new ConcurrentHashMap<>();
  /** 算子元数据与计算对象分别保存，目录查询返回不可变快照。 */
  private final Map<String, OperatorDefinition> definitions = new LinkedHashMap<>();
  /** 启动注册完成标记；冻结后拒绝运行时改变已有任务的解释语义。 */
  private boolean frozen;
  /** 注册全部默认算子；额外能力应在构造规则执行器之前注册。 */
  public RuleOperatorRegistry() {
    BuiltinTransformers.register(this);
    BuiltinComparisons.register(this);
    BuiltinExpressions.register(this);
    BuiltinAggregates.register(this);
    for (OperatorDefinition definition : BuiltinOperatorDefinitions.definitions())
      describe(definition);
  }
  /** 固定本进程算子目录；幂等，执行期间不再接受新增或替换。 */
  public synchronized RuleOperatorRegistry freeze() {
    frozen = true;
    return this;
  }
  /** 校验注册名称和对象；同名覆盖及冻结后注册均作为启动配置错误。 */
  private <T> void register(Map<String, T> values, String name, T operator) {
    if (frozen) throw new IllegalStateException("Rule operators are frozen");
    if (name == null || !name.matches("[A-Za-z0-9_.:-]{1,128}"))
      throw new IllegalArgumentException("Invalid operator name");
    Objects.requireNonNull(operator, "operator");
    if (values.putIfAbsent(name, operator) != null)
      throw new IllegalArgumentException("Duplicate operator: " + name);
  }
  /** 只允许按已注册名称执行；未知算子明确失败，不回退为默认判断。 */
  private <T> T require(Map<String, T> values, String name) {
    T operator = name == null ? null : values.get(name);
    if (operator == null) throw new IllegalArgumentException("Unknown operator: " + name);
    return operator;
  }
  /** 注册字段转换算子；Spring 使用 Bean 名，非 Spring 在启动阶段显式调用。 */
  public synchronized void registerTransformer(String name, ValueTransformer operator) {
    register(transformers, name, operator);
    definitions.put(
        "TRANSFORMER:" + name,
        new OperatorDefinition(
            name,
            OperatorDefinition.Category.TRANSFORMER,
            "平台扩展，未提供参数说明",
            "UNSPECIFIED",
            "UNSPECIFIED",
            Collections.emptyList(),
            false));
  }
  /** 获取已注册字段转换算子，名称未知时拒绝执行。 */
  public ValueTransformer transformer(String name) {
    return require(transformers, name);
  }
  /** 注册比较算子；Spring 使用 Bean 名，非 Spring 在启动阶段显式调用。 */
  public synchronized void registerComparison(String name, ComparisonOperator operator) {
    register(comparisons, name, operator);
    definitions.put(
        "COMPARISON:" + name,
        new OperatorDefinition(
            name,
            OperatorDefinition.Category.COMPARISON,
            "平台扩展，未提供参数说明",
            "UNSPECIFIED",
            "UNSPECIFIED",
            Collections.emptyList(),
            false));
  }
  /** 获取已注册比较算子，名称未知时拒绝执行。 */
  public ComparisonOperator comparison(String name) {
    return require(comparisons, name);
  }
  /** 注册表达式算子；Spring 使用 Bean 名，非 Spring 在启动阶段显式调用。 */
  public synchronized void registerExpression(String name, ExpressionOperator operator) {
    register(expressions, name, operator);
    definitions.put(
        "EXPRESSION:" + name,
        new OperatorDefinition(
            name,
            OperatorDefinition.Category.EXPRESSION,
            "平台扩展，未提供参数说明",
            "UNSPECIFIED",
            "UNSPECIFIED",
            Collections.emptyList(),
            false));
  }
  /** 获取已注册表达式算子，名称未知时拒绝执行。 */
  public ExpressionOperator expression(String name) {
    return require(expressions, name);
  }
  /** 注册集合算子；Spring 使用 Bean 名，非 Spring 在启动阶段显式调用。 */
  public synchronized void registerAggregate(String name, AggregateOperator operator) {
    register(aggregates, name, operator);
    definitions.put(
        "AGGREGATE:" + name,
        new OperatorDefinition(
            name,
            OperatorDefinition.Category.AGGREGATE,
            "平台扩展，未提供参数说明",
            "UNSPECIFIED",
            "UNSPECIFIED",
            Collections.emptyList(),
            false));
  }
  /** 获取已注册集合算子，名称未知时拒绝执行。 */
  public AggregateOperator aggregate(String name) {
    return require(aggregates, name);
  }
  /** 在冻结前补充已注册算子的元数据；不能凭空公布未部署的算子。 */
  public synchronized void describe(OperatorDefinition definition) {
    if (frozen) throw new IllegalStateException("Rule operators are frozen");
    Objects.requireNonNull(definition);
    String key = definition.category.name() + ":" + definition.name;
    if (!definitions.containsKey(key))
      throw new IllegalArgumentException("Operator not registered: " + key);
    definitions.put(key, definition);
  }
  /** 获取稳定排序的目录；不暴露执行对象，调用者无法修改目录及参数列表。 */
  public synchronized List<OperatorDefinition> catalog() {
    List<OperatorDefinition> result = new ArrayList<>(definitions.values());
    result.sort(
        Comparator.comparing((OperatorDefinition d) -> d.category.name())
            .thenComparing(d -> d.name));
    return Collections.unmodifiableList(result);
  }
}
