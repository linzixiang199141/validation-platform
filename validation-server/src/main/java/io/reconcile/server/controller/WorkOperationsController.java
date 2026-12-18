package io.reconcile.server.controller;

import io.reconcile.api.model.Models.Receipt;
import io.reconcile.api.model.WorkOperationsModels.*;
import io.reconcile.server.service.WorkOperationsService;
import io.reconcile.web.security.BearerAuthenticationFilter;
import java.util.List;
import org.springframework.web.bind.annotation.*;

/** 平台任务运维入口；服务端重新鉴权，禁止用业务token代替管理员。 */
@RestController
@RequestMapping("/operations/work")
public class WorkOperationsController {
  /** 原工作恢复与审计的事务服务。 */
  private final WorkOperationsService service;
  /** Spring注入服务。 */
  public WorkOperationsController(WorkOperationsService service) {
    this.service = service;
  }
  /** 按队列和状态查询。 */
  @PostMapping("/list")
  public Page list(
      @RequestAttribute(BearerAuthenticationFilter.PRINCIPAL) String p, @RequestBody Query q) {
    return service.list(p, q);
  }
  /** 读取固定工作详情与最近审计。 */
  @PostMapping("/detail")
  public Detail detail(
      @RequestAttribute(BearerAuthenticationFilter.PRINCIPAL) String p, @RequestBody Receipt q) {
    return service.detail(p, q.id);
  }
  /** 补投已修复故障的原死信任务。 */
  @PostMapping("/retry")
  public Audit retry(
      @RequestAttribute(BearerAuthenticationFilter.PRINCIPAL) String p, @RequestBody Retry q) {
    return service.retry(p, q);
  }
  /** 分页读取完整人工操作历史。 */
  @PostMapping("/history")
  public List<Audit> history(
      @RequestAttribute(BearerAuthenticationFilter.PRINCIPAL) String p,
      @RequestBody HistoryQuery q) {
    return service.history(p, q);
  }
}
