package io.reconcile.server.schedule;

import io.reconcile.api.http.HttpJsonClient;
import io.reconcile.api.model.Models.*;
import io.reconcile.server.service.ValidationService;
import java.util.*;

/** 可选远程 HTTP 校验适配。平台同步取得回报并统一保存，默认内置规则不走此路径。 */
public final class RpcTaskDispatcher implements TaskDispatcher {
  /** 平台或远程执行服务实例，通过容器注入，统一处理权限和状态变更。 */
  private final ValidationService service;
  /** 外部执行器引用到调用令牌映射；平台内置规则不需要此项。 */
  private final Map<String, String> executorTokens;

  /** 构造RpcTaskDispatcher，固定所需依赖和运行参数；可选远程 HTTP 校验适配。平台同步取得回报并统一保存，默认内置规则不走此路径。 */
  public RpcTaskDispatcher(ValidationService service, Map<String, String> executorTokens) {
    this.service = service;
    this.executorTokens = new HashMap<>(executorTokens);
  }

  /** 执行或发送一个固定任务；结果交回平台，禁止直接写实例最终状态。 */
  public void dispatch(ValidationTask task) throws Exception {
    String token = executorTokens.get(task.executorRef);
    if (token == null) throw new IllegalStateException("Executor credential not configured");
    int budget =
        (int) Math.max(1, Math.min(305000, task.deadlineAt - System.currentTimeMillis() + 5000));
    ValidationReport report =
        new HttpJsonClient(task.executor.endpoint, token, budget)
            .post("/validate", task, ValidationReport.class);
    service.reportValidation(task.principal, report);
  }
}
