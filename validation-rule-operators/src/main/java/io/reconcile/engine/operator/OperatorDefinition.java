package io.reconcile.engine.operator;

import java.util.*;

/** 可查询的算子定义，计算实现与名称、类型说明和参数说明分离；不包含任意可执行代码。 */
public final class OperatorDefinition {
  /** 算子类别，与四个注册命名空间对应。 */
  public enum Category {
    /** 单值转换。 */
    TRANSFORMER,
    /** 左右值比较。 */
    COMPARISON,
    /** 二元表达式求值。 */
    EXPRESSION,
    /** 明细数组汇总。 */
    AGGREGATE
  }
  /** 算子实现来源；表示平台已具备的执行能力，不由前端声明决定。 */
  public enum Origin {
    /** 平台随模块提供的内置实现。 */
    BUILTIN,
    /** 平台部署时注册的扩展实现；采集方无需提供实现。 */
    PLATFORM_EXTENSION
  }
  /** 中文展示名称；可与稳定编码分别维护，不参与规则寻址。 */
  public final String displayName;
  /** 目录中的实现来源，便于区分内置与平台扩展。 */
  public final Origin origin;
  /** 算子在其类别内的唯一名称，规则通过该值引用。 */
  public final String name;
  /** 算子类别；同名可存在于不同类别。 */
  public final Category category;
  /** 可读说明，包括特殊的缺值或空集合语义。 */
  public final String description;
  /** 输入值类型约定，用于编辑器提示，不代替运行时检查。 */
  public final String inputType;
  /** 输出值类型约定。 */
  public final String outputType;
  /** 不可变参数目录，只描述算子专属参数。 */
  public final List<OperatorParameter> parameters;
  /** 是否由平台提供完整元数据；旧式只注册函数的扩展返回 false。 */
  public final boolean documented;
  /** 固定定义内容，复制参数列表避免发布后被调用方修改。 */
  public OperatorDefinition(
      String name,
      Category category,
      String description,
      String inputType,
      String outputType,
      List<OperatorParameter> parameters,
      boolean documented) {
    this(
        name,
        name,
        category,
        description,
        inputType,
        outputType,
        parameters,
        documented,
        Origin.PLATFORM_EXTENSION);
  }

  /** 完整目录定义：支持任意已注册编码及中文名称，前端无需发布代码即可展示平台扩展。 */
  public OperatorDefinition(
      String name,
      String displayName,
      Category category,
      String description,
      String inputType,
      String outputType,
      List<OperatorParameter> parameters,
      boolean documented,
      Origin origin) {
    this.name = Objects.requireNonNull(name);
    if (displayName == null || displayName.trim().isEmpty())
      throw new IllegalArgumentException("Operator displayName required");
    this.displayName = displayName;
    this.origin = Objects.requireNonNull(origin);
    this.category = Objects.requireNonNull(category);
    this.description = Objects.requireNonNull(description);
    this.inputType = Objects.requireNonNull(inputType);
    this.outputType = Objects.requireNonNull(outputType);
    this.parameters = Collections.unmodifiableList(new ArrayList<>(parameters));
    for (OperatorParameter parameter : this.parameters) Objects.requireNonNull(parameter);
    this.documented = documented;
  }
}
