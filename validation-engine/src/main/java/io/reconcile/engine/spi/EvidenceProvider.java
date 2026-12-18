package io.reconcile.engine.spi;

import com.fasterxml.jackson.databind.JsonNode;
import io.reconcile.engine.model.ValidationContext;

/** 可选远程校验的证据补充接口；必须保留数据时点，不能修改业务状态。 */
@FunctionalInterface
public interface EvidenceProvider {
  /** 收集可追溯的校验依据，记录其业务时点，不用当前值冒充采集时快照。 */
  JsonNode collect(ValidationContext context) throws Exception;
}
