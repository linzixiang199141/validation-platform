package io.reconcile;

import static org.junit.Assert.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import io.reconcile.api.support.Json;
import io.reconcile.engine.operator.RuleOperatorRegistry;
import java.math.BigDecimal;
import java.util.Arrays;
import org.junit.Test;

/** 独立算子模块不依赖平台 API，集成侧验证新旧键摘要仍然兼容。 */
public class OperatorModuleCompatibilityTest {
  /** 数字、字符串、布尔和精确小数的集合键保持历史输出，避免迁移后产生虚假差异。 */
  @Test
  public void aggregateKeysMatchExistingPlatformDigest() {
    RuleOperatorRegistry registry = new RuleOperatorRegistry().freeze();
    ObjectNode options = JsonNodeFactory.instance.objectNode();
    options.put("keyPath", "/id");
    options.put("valuePath", "/count");
    for (JsonNode key :
        Arrays.asList(
            IntNode.valueOf(1),
            TextNode.valueOf("1"),
            BooleanNode.TRUE,
            DecimalNode.valueOf(new BigDecimal("1.2300")),
            LongNode.valueOf(Long.MAX_VALUE))) {
      ObjectNode row = JsonNodeFactory.instance.objectNode();
      row.set("id", key);
      row.put("count", 3);
      ArrayNode rows = JsonNodeFactory.instance.arrayNode().add(row);
      JsonNode actual = registry.aggregate("KEYED_SET").aggregate(rows, options);
      assertEquals("Key: " + key.toString(), 3, actual.path(Json.digest(key)).asInt());
    }
  }
}
