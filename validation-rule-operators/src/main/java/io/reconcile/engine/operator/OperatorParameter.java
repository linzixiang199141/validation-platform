package io.reconcile.engine.operator;
/** 算子参数说明；用于规则编辑与目录展示，实际参数检查仍由具体算子执行。 */
public final class OperatorParameter {
  /** 参数名称，对应 JSON 配置中的字段。 */
  public final String name;
  /** 参数中文名称；编辑器写入规则时仍使用 name。 */
  public final String displayName;
  /** 配置值类型，例如 NUMBER、STRING、OBJECT。 */
  public final String type;
  /** 是否必须显式配置；false 时具体默认语义见 description。 */
  public final boolean required;
  /** 参数用途、默认行为及边界。 */
  public final String description;
  /** 创建不可变的参数定义，不持有运行时规则值。 */
  public OperatorParameter(String name, String type, boolean required, String description) {
    this(name, name, type, required, description);
  }
  /** 定义可动态展示的中文参数名称，兼容原来的英文键和调用方式。 */
  public OperatorParameter(
      String name, String displayName, String type, boolean required, String description) {
    this.name = java.util.Objects.requireNonNull(name);
    if (displayName == null || displayName.trim().isEmpty())
      throw new IllegalArgumentException("Parameter displayName required");
    this.displayName = displayName;
    this.type = java.util.Objects.requireNonNull(type);
    this.required = required;
    this.description = java.util.Objects.requireNonNull(description);
  }
}
