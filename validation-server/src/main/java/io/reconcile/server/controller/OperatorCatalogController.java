package io.reconcile.server.controller;

import io.reconcile.api.exception.ProtocolException;
import io.reconcile.engine.operator.OperatorDefinition;
import io.reconcile.engine.operator.RuleOperatorRegistry;
import io.reconcile.web.security.BearerAuthenticationFilter;
import java.util.List;
import org.springframework.web.bind.annotation.*;

/** 平台规则编辑使用的算子目录接口，只返回本节点已注册的定义，不暴露计算实现。 */
@RestController
public class OperatorCatalogController {
  /** 与后台规则执行器共享的冻结目录。 */
  private final RuleOperatorRegistry operators;
  /** 注入平台实际使用的算子目录。 */
  public OperatorCatalogController(RuleOperatorRegistry operators) {
    this.operators = operators;
  }
  /** 管理员读取算子名称、类别、输入输出及参数说明，遵循平台 POST 和 Bearer 认证约定。 */
  @PostMapping("/operators")
  public List<OperatorDefinition> catalog(
      @RequestAttribute(BearerAuthenticationFilter.PRINCIPAL) String principal) {
    if (!"admin".equals(principal)) throw new ProtocolException(403, "Administrator required");
    return operators.catalog();
  }
}
