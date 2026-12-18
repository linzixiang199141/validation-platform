package io.reconcile.server.controller;

import io.reconcile.api.exception.ProtocolException;
import io.reconcile.api.model.Models.*;
import io.reconcile.server.service.ValidationService;
import io.reconcile.web.security.BearerAuthenticationFilter;
import org.springframework.web.bind.annotation.*;

/** 平台 Spring MVC 接口。身份来自认证过滤器，注册、上报、查询和差异处理统一调用服务层。 */
@RestController
public class ValidationController {
  /** 平台或远程执行服务实例，通过容器注入，统一处理权限和状态变更。 */
  private final ValidationService service;

  /** 构造ValidationController，固定所需依赖和运行参数；平台 Spring MVC 接口。身份来自认证过滤器，注册、上报、查询和差异处理统一调用服务层。 */
  public ValidationController(ValidationService service) {
    this.service = service;
  }

  /** 管理员发布不可变计划；校验来源和执行器配置，相同内容幂等，不允许原地覆盖。 */
  @PostMapping("/scenes")
  public Receipt registerScene(
      @RequestAttribute(BearerAuthenticationFilter.PRINCIPAL) String principal,
      @RequestBody ScenePlan body) {
    service.registerScene(principal, body);
    return new Receipt("scene", "ACCEPTED");
  }

  /** 打开连接或协议入口；调用方必须遵守所属组件的事务/认证边界。 */
  @PostMapping("/cases/open")
  public Receipt open(
      @RequestAttribute(BearerAuthenticationFilter.PRINCIPAL) String principal,
      @RequestBody EvidenceEvent body) {
    return service.openCase(principal, body);
  }

  /** 构造或接收单侧限次结果快照，固定采集时输入和结果。 */
  @PostMapping("/evidence")
  public Receipt evidence(
      @RequestAttribute(BearerAuthenticationFilter.PRINCIPAL) String principal,
      @RequestBody EvidenceEvent body) {
    return service.submitEvidence(principal, body);
  }

  /** 批量 HTTP 200 只表示已返回逐条结果，客户端必须逐项校验后确认连续前缀。 */
  @PostMapping("/evidence/batch")
  public io.reconcile.api.transport.EvidenceBatch.Response evidenceBatch(
      @RequestAttribute(BearerAuthenticationFilter.PRINCIPAL) String principal,
      @RequestBody io.reconcile.api.transport.EvidenceBatch.Request body) {
    return service.submitEvidenceBatch(principal, body);
  }

  /** 接收或发送完整校验回报，最终权限校验与状态归并由平台负责。 */
  @PostMapping("/reports")
  public Receipt report(
      @RequestAttribute(BearerAuthenticationFilter.PRINCIPAL) String principal,
      @RequestBody ValidationReport body) {
    return service.reportValidation(principal, body);
  }

  /** 通过可信主体查询实例，委托服务层执行授权检查。 */
  @PostMapping("/cases")
  public CaseView query(
      @RequestAttribute(BearerAuthenticationFilter.PRINCIPAL) String principal,
      @RequestBody Receipt body) {
    return service.queryCase(principal, body.id);
  }

  /** 查询差异及人工处理状态，权限由平台服务检查。 */
  @PostMapping("/findings")
  public Finding finding(
      @RequestAttribute(BearerAuthenticationFilter.PRINCIPAL) String principal,
      @RequestBody Receipt body) {
    return service.queryFinding(principal, body.id);
  }

  /** 处理已解析 HTTP 请求或差异操作，具体授权由对应服务入口执行。 */
  @PostMapping("/findings/handle")
  public Receipt handle(
      @RequestAttribute(BearerAuthenticationFilter.PRINCIPAL) String principal,
      @RequestBody Handling body) {
    service.handleFinding(principal, body);
    return new Receipt("handling", "ACCEPTED");
  }

  /** 按游标和有界条数读取结果变更流水，供数仓/分析增量消费；要求管理员权限。 */
  @PostMapping("/outcomes")
  public Object outcomes(
      @RequestAttribute(BearerAuthenticationFilter.PRINCIPAL) String principal,
      @RequestBody OutcomeQuery q) {
    return service.outcomes(principal, q.after, q.limit);
  }

  /** 读取平台诊断统计；当前为低频数据库计数，不代表已实现高吞吐监控系统。 */
  @PostMapping("/metrics")
  public Object metrics(@RequestAttribute(BearerAuthenticationFilter.PRINCIPAL) String principal) {
    if (!"admin".equals(principal)) throw new ProtocolException(403, "Administrator required");
    return service.metrics();
  }
}
