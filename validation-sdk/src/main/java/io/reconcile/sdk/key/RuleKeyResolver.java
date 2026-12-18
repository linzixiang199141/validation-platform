package io.reconcile.sdk.key;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.reconcile.api.support.Json;
import io.reconcile.sdk.capture.CaptureBinding;
import java.math.BigDecimal;
import java.util.Map;

/** 用 JSON Pointer 白名单字段提取生成规范化复合键，不执行任意表达式或 Bean 调用。 */
public final class RuleKeyResolver implements ReconcileKeyResolver {
  /** 提取每个业务键分量并规范化；空值、缺失值、对象值均拒绝，避免错误关联。 */
  public String resolve(CaptureBinding binding, JsonNode snapshot) {
    if (binding.keyPaths.isEmpty()) throw new IllegalArgumentException("keyPaths required");
    ObjectNode key = com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.objectNode();
    for (Map.Entry<String, String> e : binding.keyPaths.entrySet()) {
      JsonNode v = snapshot.at(e.getValue());
      if (v.isMissingNode() || v.isNull() || v.isContainerNode() || v.asText().isEmpty())
        throw new IllegalArgumentException("Missing/scalar key required: " + e.getKey());
      String transform = binding.keyTransforms.get(e.getKey());
      if ("STRING".equals(transform)) key.put(e.getKey(), v.asText());
      else if ("DECIMAL".equals(transform))
        key.put(e.getKey(), new BigDecimal(v.asText()).stripTrailingZeros().toPlainString());
      else if (transform == null) key.set(e.getKey(), v);
      else throw new IllegalArgumentException("Unsupported key transform: " + transform);
    }
    return Json.digest(key);
  }
}
