package io.reconcile.engine.operator;

import static org.junit.Assert.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.IntNode;
import java.util.*;
import org.junit.Test;

/** 验证内置目录的展示完整性及开放扩展编码，确保中文文案不参与规则寻址。 */
public class OperatorCatalogTest {
  /** 每个实际注册的内置算子及参数都有中文名，稳定编码仍与执行目录对应。 */
  @Test
  public void builtinCatalogContainsChineseNamesAndStableCodes() {
    RuleOperatorRegistry registry = new RuleOperatorRegistry().freeze();
    Set<String> names = new HashSet<>();
    for (OperatorDefinition definition : registry.catalog()) {
      assertEquals(OperatorDefinition.Origin.BUILTIN, definition.origin);
      assertTrue(definition.displayName.matches(".*[\u4e00-\u9fff].*"));
      assertEquals(
          BuiltinOperatorCode.valueOf(definition.name).displayName, definition.displayName);
      names.add(definition.name);
      for (OperatorParameter parameter : definition.parameters) {
        assertTrue(parameter.displayName.matches(".*[\u4e00-\u9fff].*"));
        assertFalse(parameter.description.isEmpty());
      }
    }
    assertEquals(BuiltinOperatorCode.values().length, names.size());
  }

  /** 任意平台扩展编码可附带中文名下发，不要求加入内置枚举，同名的不同类别保持独立。 */
  @Test
  public void customMetadataIsSerializedWithoutChangingExecutionName() throws Exception {
    RuleOperatorRegistry registry = new RuleOperatorRegistry();
    registry.registerComparison("LIMIT_CUSTOM", (left, right, options) -> left.equals(right));
    registry.registerExpression("LIMIT_CUSTOM", (left, right, options) -> left);
    registry.describe(
        new OperatorDefinition(
            "LIMIT_CUSTOM",
            "次数一致校验",
            OperatorDefinition.Category.COMPARISON,
            "比较当前两边次数",
            "NUMBER, NUMBER",
            "BOOLEAN",
            Collections.singletonList(
                new OperatorParameter("limit", "次数上限", "NUMBER", false, "可选次数阈值")),
            true,
            OperatorDefinition.Origin.PLATFORM_EXTENSION));
    registry.describe(
        new OperatorDefinition(
            "LIMIT_CUSTOM",
            "取原始次数",
            OperatorDefinition.Category.EXPRESSION,
            "返回左侧次数",
            "NUMBER, NUMBER",
            "NUMBER",
            Collections.emptyList(),
            true,
            OperatorDefinition.Origin.PLATFORM_EXTENSION));
    registry.freeze();
    String json = new ObjectMapper().writeValueAsString(registry.catalog());
    assertTrue(json.contains("次数一致校验"));
    assertTrue(json.contains("取原始次数"));
    assertTrue(json.contains("次数上限"));
    assertTrue(
        registry.comparison("LIMIT_CUSTOM").compare(IntNode.valueOf(3), IntNode.valueOf(3), null));
    assertThrows(IllegalArgumentException.class, () -> registry.comparison("次数一致校验"));
  }

  /** 未部署实现不得只靠目录新增，避免前端看得到却无法执行。 */
  @Test
  public void metadataAloneCannotRegisterExecutableOperator() {
    RuleOperatorRegistry registry = new RuleOperatorRegistry();
    assertThrows(
        IllegalArgumentException.class,
        () ->
            registry.describe(
                new OperatorDefinition(
                    "NOT_DEPLOYED",
                    "未部署",
                    OperatorDefinition.Category.COMPARISON,
                    "测试",
                    "JSON",
                    "BOOLEAN",
                    Collections.emptyList(),
                    true,
                    OperatorDefinition.Origin.PLATFORM_EXTENSION)));
  }
}
