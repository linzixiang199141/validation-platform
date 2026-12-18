package io.reconcile.server.controller;

import io.reconcile.api.model.Models.Receipt;
import io.reconcile.api.model.ObservabilityModels.*;
import io.reconcile.server.service.ObservabilityService;
import io.reconcile.web.security.BearerAuthenticationFilter;
import org.springframework.web.bind.annotation.*;

/** Spring MVC 结果页面接口，身份只从认证过滤器获取。 */
@RestController
@RequestMapping("/observability")
public class ObservabilityController {
  /** 提供有界查询和统一授权的服务。 */
  private final ObservabilityService service;
  /** 注入平台只读服务。 */
  public ObservabilityController(ObservabilityService service) {
    this.service = service;
  }
  /** 查询实例列表，包含成功和失败结果；不执行全量 COUNT。 */
  @PostMapping("/cases")
  public Page cases(
      @RequestAttribute(BearerAuthenticationFilter.PRINCIPAL) String principal,
      @RequestBody Query query) {
    return service.list(principal, query);
  }
  /** 查询证据、规则结果和人工处理记录。 */
  @PostMapping("/detail")
  public Detail detail(
      @RequestAttribute(BearerAuthenticationFilter.PRINCIPAL) String principal,
      @RequestBody Receipt request) {
    return service.detail(principal, request.id);
  }
  /** 返回实例状态看板与异常规则分析；统计与列表使用相同权限和筛选。 */
  @PostMapping("/overview")
  public Overview overview(
      @RequestAttribute(BearerAuthenticationFilter.PRINCIPAL) String principal,
      @RequestBody Query query) {
    return service.overview(principal, query);
  }
}
