package io.reconcile.engine.operator;

import static org.junit.Assert.*;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.*;
import java.util.*;
import org.junit.Test;

/** 验证复杂集合取值的独立运行、作用域、边界和算子元数据，不依赖平台协议。 */
public class ComplexValueResolverTest {
  /** 测试 JSON 解析器，不影响生产目录。 */
  private final ObjectMapper mapper = new ObjectMapper();
  /** 将固定示例配置解析为节点。 */
  private JsonNode json(String text) throws Exception {
    return mapper.readTree(text);
  }
  /** 以默认算子创建解释器。 */
  private ValueResolver resolver() {
    return new ValueResolver(new RuleOperatorRegistry());
  }
  /** 多层对象和固定数组下标支持转义键，集合内显式 ROOT 引用保持原始输入。 */
  @Test
  public void nestedPointersAndRootScope() throws Exception {
    JsonNode root =
        json(
            "{\"results\":{\"BASELINE\":{\"result\":{\"groups\":[{\"limits\":[{\"id\":\"A\",\"used\":2,\"active\":true},{\"id\":\"X\",\"used\":9,\"active\":false}]},{\"limits\":[{\"id\":\"B\",\"used\":3,\"active\":true}]}]}},\"CANDIDATE\":{\"result\":{\"data\":{\"items\":[{\"limitCode\":\"B\",\"usage\":{\"count\":3},\"enabled\":true},{\"limitCode\":\"A\",\"usage\":{\"count\":2},\"enabled\":true}]}}}},\"context\":{\"ceiling\":4},\"a/b\":{\"~x\":[7]}}");
    assertEquals(7, resolver().resolve(json("{\"path\":\"/a~1b/~0x/0\"}"), root).asInt());
    assertTrue(
        resolver()
            .resolve(
                json(
                    "{\"source\":{\"select\":{\"source\":{\"path\":\"/results/CANDIDATE/result/data/items\"},\"steps\":[{\"operation\":\"PROJECT\",\"value\":{\"op\":\"LTE\",\"args\":[{\"path\":\"/usage/count\"},{\"path\":\"/context/ceiling\",\"scope\":\"ROOT\"}]}}]}},\"aggregate\":\"ALL\"}"),
                root)
            .booleanValue());
    ((ObjectNode) root.path("context")).put("ceiling", 2);
    assertFalse(
        resolver()
            .resolve(
                json(
                    "{\"source\":{\"select\":{\"source\":{\"path\":\"/results/CANDIDATE/result/data/items\"},\"steps\":[{\"operation\":\"PROJECT\",\"value\":{\"op\":\"LTE\",\"args\":[{\"path\":\"/usage/count\"},{\"path\":\"/context/ceiling\",\"scope\":\"ROOT\"}]}}]}},\"aggregate\":\"ALL\"}"),
                root)
            .booleanValue());
  }
  /** 展开、筛选、重命名和按键聚合能忽略顺序，同时保留真正的数值差异。 */
  @Test
  public void nestedCollectionsAlignDifferentSchemas() throws Exception {
    JsonNode root =
        json(
            "{\"results\":{\"BASELINE\":{\"result\":{\"groups\":[{\"limits\":[{\"id\":\"A\",\"used\":2,\"active\":true},{\"id\":\"X\",\"used\":9,\"active\":false}]},{\"limits\":[{\"id\":\"B\",\"used\":3,\"active\":true}]}]}},\"CANDIDATE\":{\"result\":{\"data\":{\"items\":[{\"limitCode\":\"B\",\"usage\":{\"count\":3},\"enabled\":true},{\"limitCode\":\"A\",\"usage\":{\"count\":2},\"enabled\":true}]}}}},\"context\":{\"ceiling\":4},\"a/b\":{\"~x\":[7]}}");
    JsonNode
        a =
            json(
                "{\"source\":{\"select\":{\"source\":{\"path\":\"/results/BASELINE/result/groups\"},\"steps\":[{\"operation\":\"FLATTEN\",\"value\":{\"path\":\"/limits\"}},{\"operation\":\"FILTER\",\"predicate\":{\"path\":\"/active\"}},{\"operation\":\"PROJECT\",\"value\":{\"object\":{\"key\":{\"path\":\"/id\"},\"count\":{\"path\":\"/used\"}}}}]}},\"aggregate\":\"KEYED_SET\",\"keyPath\":\"/key\",\"valuePath\":\"/count\"}"),
        b =
            json(
                "{\"source\":{\"select\":{\"source\":{\"path\":\"/results/CANDIDATE/result/data/items\"},\"steps\":[{\"operation\":\"FILTER\",\"predicate\":{\"path\":\"/enabled\"}},{\"operation\":\"PROJECT\",\"value\":{\"object\":{\"key\":{\"path\":\"/limitCode\"},\"count\":{\"path\":\"/usage/count\"}}}}]}},\"aggregate\":\"KEYED_SET\",\"keyPath\":\"/key\",\"valuePath\":\"/count\"}");
    String before = root.toString();
    assertEquals(resolver().resolve(a, root), resolver().resolve(b, root));
    assertEquals(before, root.toString());
    ((ObjectNode) root.at("/results/CANDIDATE/result/data/items/0/usage")).put("count", 8);
    assertNotEquals(resolver().resolve(a, root), resolver().resolve(b, root));
  }
  /** 缺项、错误筛选类型和空量化集合都不能默认为通过。 */
  @Test
  public void missingAndEmptyCollectionsAreExplicit() throws Exception {
    assertThrows(
        MissingRuleInputException.class,
        () ->
            resolver()
                .resolve(json("{\"source\":{\"literal\":[]},\"aggregate\":\"ALL\"}"), json("{}")));
    assertEquals(
        0,
        resolver()
            .resolve(json("{\"source\":{\"literal\":[]},\"aggregate\":\"SUM\"}"), json("{}"))
            .asInt());
    JsonNode invalid =
        json(
            "{\"select\":{\"source\":{\"literal\":[{}]},\"steps\":[{\"operation\":\"FILTER\",\"predicate\":{\"path\":\"/active\"}}]}}");
    assertThrows(MissingRuleInputException.class, () -> resolver().resolve(invalid, json("{}")));
    JsonNode wrong =
        json(
            "{\"select\":{\"source\":{\"literal\":[{\"active\":1}]},\"steps\":[{\"operation\":\"FILTER\",\"predicate\":{\"path\":\"/active\"}}]}}");
    assertThrows(MissingRuleInputException.class, () -> resolver().resolve(wrong, json("{}")));
  }
  /** 嵌套投影可以返回对象里的数组，CURRENT 随元素进入内层，ROOT 不变化。 */
  @Test
  public void nestedProjectionKeepsScopes() throws Exception {
    JsonNode value =
        resolver()
            .resolve(
                json(
                    "{\"select\":{\"source\":{\"path\":\"/groups\"},\"steps\":[{\"operation\":\"PROJECT\",\"value\":{\"object\":{\"name\":{\"path\":\"/name\"},\"values\":{\"select\":{\"source\":{\"path\":\"/items\"},\"steps\":[{\"operation\":\"PROJECT\",\"value\":{\"op\":\"ADD\",\"args\":[{\"path\":\"\"},{\"path\":\"/offset\",\"scope\":\"ROOT\"}]}}]}}}}}]}}"),
                json("{\"groups\":[{\"name\":\"limit\",\"items\":[1,2]}],\"offset\":10}"));
    assertEquals("limit", value.at("/0/name").asText());
    assertEquals(12, value.at("/0/values/1").asInt());
  }
  /** 展开总量和共享操作预算都有限制，嵌套集合不能反复重置计数绕过保护。 */
  @Test
  public void limitsRejectExpansionAndRepeatedWork() throws Exception {
    ObjectNode root = mapper.createObjectNode();
    ArrayNode large = mapper.createArrayNode();
    for (int i = 0; i < 6000; i++) large.add(i);
    root.set("groups", mapper.createArrayNode().add(large).add(large));
    JsonNode expansion =
        json(
            "{\"select\":{\"source\":{\"path\":\"/groups\"},\"steps\":[{\"operation\":\"FLATTEN\",\"value\":{\"path\":\"\"}}]}}");
    assertThrows(IllegalArgumentException.class, () -> resolver().resolve(expansion, root));
    ArrayNode rows = mapper.createArrayNode();
    for (int i = 0; i < 400; i++) rows.add(i);
    root.set("rows", rows);
    JsonNode expensive =
        json(
            "{\"select\":{\"source\":{\"path\":\"/rows\"},\"steps\":[{\"operation\":\"PROJECT\",\"value\":{\"source\":{\"path\":\"/rows\",\"scope\":\"ROOT\"},\"aggregate\":\"COUNT\"}}]}}");
    assertThrows(IllegalArgumentException.class, () -> resolver().resolve(expensive, root));
  }
  /** 未知步骤、歧义节点和超深表达式明确拒绝，不回退为旧路径。 */
  @Test
  public void invalidSyntaxIsRejected() throws Exception {
    assertThrows(
        IllegalArgumentException.class,
        () -> resolver().resolve(json("{\"literal\":1,\"path\":\"/a\"}"), json("{}")));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            resolver()
                .resolve(
                    json(
                        "{\"select\":{\"source\":{\"literal\":[]},\"steps\":[{\"operation\":\"UNKNOWN\"}]}}"),
                    json("{}")));
    JsonNode deep = mapper.createObjectNode().put("literal", 1);
    for (int i = 0; i < 18; i++) {
      ObjectNode next = mapper.createObjectNode().put("op", "ADD");
      next.set(
          "args",
          mapper.createArrayNode().add(deep).add(mapper.createObjectNode().put("literal", 1)));
      deep = next;
    }
    final JsonNode expression = deep;
    assertThrows(IllegalArgumentException.class, () -> resolver().resolve(expression, json("{}")));
  }
  /** 内置明细全部完整，目录不可修改；新扩展可补充自己的参数说明。 */
  @Test
  public void catalogDescribesActualRegistrations() {
    RuleOperatorRegistry registry = new RuleOperatorRegistry();
    assertEquals(22, registry.catalog().size());
    assertTrue(registry.catalog().stream().allMatch(d -> d.documented));
    assertThrows(UnsupportedOperationException.class, () -> registry.catalog().clear());
    registry.registerComparison("CUSTOM", (a, b, p) -> true);
    assertFalse(
        registry.catalog().stream()
            .filter(d -> d.name.equals("CUSTOM"))
            .findFirst()
            .get()
            .documented);
    registry.describe(
        new OperatorDefinition(
            "CUSTOM",
            OperatorDefinition.Category.COMPARISON,
            "扩展测试",
            "NUMBER, NUMBER",
            "BOOLEAN",
            Collections.emptyList(),
            true));
    registry.freeze();
    assertEquals(23, registry.catalog().size());
    assertThrows(IllegalStateException.class, () -> registry.describe(registry.catalog().get(0)));
  }
}
