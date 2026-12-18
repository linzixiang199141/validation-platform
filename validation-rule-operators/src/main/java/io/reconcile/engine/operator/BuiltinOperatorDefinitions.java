package io.reconcile.engine.operator;

import static io.reconcile.engine.operator.BuiltinOperatorCode.*;
import static io.reconcile.engine.operator.OperatorDefinition.Category.*;

import java.util.*;

/** 内置算子明细独立目录；注册表只暴露已注册的算子，未知扩展不会伪造输入约束。 */
final class BuiltinOperatorDefinitions {
  /** 不创建目录实例。 */
  private BuiltinOperatorDefinitions() {}
  /** 创建当前内置定义，和执行目录分别维护并由目录测试核对。 */
  static List<OperatorDefinition> definitions() {
    List<OperatorDefinition> result = new ArrayList<>();
    result.add(def(DECIMAL, TRANSFORMER, "数值或数字文本转为精确十进制", "SCALAR", "NUMBER"));
    result.add(def(STRING, TRANSFORMER, "标量转文本，对象与数组不可转换", "SCALAR", "STRING"));
    result.add(def(TRIM, TRANSFORMER, "移除字符串首尾空白", "STRING", "STRING"));
    result.add(
        def(
            MAP,
            TRANSFORMER,
            "按字典映射值，未匹配返回无法比较",
            "SCALAR",
            "JSON",
            param("mapping", "映射字典", "OBJECT", true, "输入文本值到输出值的字典")));
    result.add(def(EQUAL, COMPARISON, "类型严格相等；数字按数学值比较，数组保留顺序", "JSON, JSON", "BOOLEAN"));
    result.add(def(NOT_EQUAL, COMPARISON, "严格不等，类型不匹配为无法比较", "JSON, JSON", "BOOLEAN"));
    result.add(def(LTE, COMPARISON, "左值小于等于右值", "NUMBER, NUMBER", "BOOLEAN"));
    result.add(def(GTE, COMPARISON, "左值大于等于右值", "NUMBER, NUMBER", "BOOLEAN"));
    result.add(
        def(
            TOLERANCE,
            COMPARISON,
            "绝对差不超过非负容差",
            "NUMBER, NUMBER",
            "BOOLEAN",
            param("tolerance", "允许的绝对误差", "NUMBER", true, "非负绝对误差")));
    result.add(def(ADD, EXPRESSION, "精确加法", "NUMBER, NUMBER", "NUMBER"));
    result.add(def(SUBTRACT, EXPRESSION, "精确减法", "NUMBER, NUMBER", "NUMBER"));
    result.add(def(MULTIPLY, EXPRESSION, "精确乘法", "NUMBER, NUMBER", "NUMBER"));
    result.add(def(EQUAL, EXPRESSION, "严格相等判断", "JSON, JSON", "BOOLEAN"));
    result.add(def(LTE, EXPRESSION, "小于等于判断", "NUMBER, NUMBER", "BOOLEAN"));
    result.add(def(GTE, EXPRESSION, "大于等于判断", "NUMBER, NUMBER", "BOOLEAN"));
    result.add(def(AND, EXPRESSION, "逻辑与；两侧均求值", "BOOLEAN, BOOLEAN", "BOOLEAN"));
    result.add(def(OR, EXPRESSION, "逻辑或；两侧均求值", "BOOLEAN, BOOLEAN", "BOOLEAN"));
    result.add(def(COUNT, AGGREGATE, "数组计数，空集合返回零", "ARRAY", "NUMBER"));
    result.add(
        def(
            SUM,
            AGGREGATE,
            "指定字段求和，空集合返回零",
            "ARRAY",
            "NUMBER",
            param("itemPath", "求和字段路径", "STRING", false, "相对每项的 JSON Pointer，默认空路径即项本身")));
    result.add(
        def(
            KEYED_SET,
            AGGREGATE,
            "按唯一键对齐，忽略明细顺序；重复键无法比较",
            "ARRAY",
            "OBJECT",
            param("keyPath", "唯一键字段路径", "STRING", true, "项中标量键的 JSON Pointer"),
            param("valuePath", "比对内容路径", "STRING", false, "项中比较内容的 JSON Pointer，默认整个项")));
    result.add(def(ALL, AGGREGATE, "非空布尔数组全部为真；空集合无法比较", "ARRAY<BOOLEAN>", "BOOLEAN"));
    result.add(def(ANY, AGGREGATE, "非空布尔数组至少一个为真；空集合无法比较", "ARRAY<BOOLEAN>", "BOOLEAN"));
    return result;
  }
  /** 创建带参数的内置定义。 */
  private static OperatorDefinition def(
      BuiltinOperatorCode code,
      OperatorDefinition.Category category,
      String description,
      String input,
      String output,
      OperatorParameter... parameters) {
    return new OperatorDefinition(
        code.name(),
        code.displayName,
        category,
        description,
        input,
        output,
        Arrays.asList(parameters),
        true,
        OperatorDefinition.Origin.BUILTIN);
  }
  /** 创建一项配置说明。 */
  private static OperatorParameter param(
      String name, String displayName, String type, boolean required, String description) {
    return new OperatorParameter(name, displayName, type, required, description);
  }
}
