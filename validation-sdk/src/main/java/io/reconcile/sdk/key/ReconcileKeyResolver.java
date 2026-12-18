package io.reconcile.sdk.key;

import com.fasterxml.jackson.databind.JsonNode;
import io.reconcile.sdk.capture.CaptureBinding;

/** 复杂业务标识映射扩展；只决定数据关联，不执行结果校验。 */
public interface ReconcileKeyResolver {
  /** 从采集快照中计算稳定关联键；禁止使用每次变化的随机值，缺少依据应抛异常。 */
  String resolve(CaptureBinding binding, JsonNode snapshot);
}
