package io.reconcile.remotecompat;

import io.reconcile.api.model.Models.CheckResult;
import io.reconcile.engine.model.ValidationContext;
import org.springframework.stereotype.Service;

/** 限次校验的远程扩展示例，使用固定快照计算，不写业务状态。 */
@Service
public class LimitAcceptanceService {
  /** 执行单条业务/原子校验并返回标准结果，不能修改真实业务数据。 */
  public CheckResult validate(ValidationContext context) throws Exception {
    return LimitExample.limitValidator().validate(context);
  }
}
