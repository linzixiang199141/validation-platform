package io.reconcile.server.controller;

import io.reconcile.api.model.NotificationModels.*;
import io.reconcile.server.notification.NotificationService;
import io.reconcile.web.security.BearerAuthenticationFilter;
import java.util.List;
import org.springframework.web.bind.annotation.*;

/** 业务通知管理与只读投递页面接口；租户由前置认证绑定，不能从正文指定。 */
@RestController
@RequestMapping("/notifications")
public final class NotificationController {
  /** 事务与权限服务。 */
  private final NotificationService service;
  /** 装配通知入口。 */
  public NotificationController(NotificationService service) {
    this.service = service;
  }
  /** 返回安全的渠道/事件目录。 */
  @PostMapping("/catalog")
  public Catalog catalog(@RequestAttribute(BearerAuthenticationFilter.PRINCIPAL) String p) {
    return service.catalog(p);
  }
  /** 按应用场景查看订阅。 */
  @PostMapping("/subscriptions")
  public List<Subscription> subscriptions(
      @RequestAttribute(BearerAuthenticationFilter.PRINCIPAL) String p, @RequestBody Query q) {
    return service.subscriptions(p, q.appId, q.sceneId);
  }
  /** 管理员保存；乐观锁冲突要求重新读取。 */
  @PostMapping("/save")
  public Subscription save(
      @RequestAttribute(BearerAuthenticationFilter.PRINCIPAL) String p,
      @RequestBody Subscription s) {
    return service.save(p, s);
  }
  /** 查询投递及状态。 */
  @PostMapping("/list")
  public Page list(
      @RequestAttribute(BearerAuthenticationFilter.PRINCIPAL) String p, @RequestBody Query q) {
    return service.list(p, q);
  }
  /** 读取批次事件索引。 */
  @PostMapping("/detail")
  public Detail detail(
      @RequestAttribute(BearerAuthenticationFilter.PRINCIPAL) String p,
      @RequestBody DetailQuery q) {
    return service.detail(p, q);
  }
}
