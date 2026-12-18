package io.reconcile.server.controller;

import io.reconcile.api.exception.ProtocolException;
import io.reconcile.api.model.Models.*;
import io.reconcile.designer.DesignService;
import io.reconcile.designer.model.DesignModels.*;
import io.reconcile.engine.operator.RuleOperatorRegistry;
import io.reconcile.engine.spi.RuleExecutor;
import io.reconcile.server.config.ValidationServerProperties;
import io.reconcile.server.model.ManagedDesignModels;
import io.reconcile.server.service.ManagedDesignService;
import io.reconcile.web.security.BearerAuthenticationFilter;
import java.util.*;
import org.springframework.context.ApplicationContext;
import org.springframework.web.bind.annotation.*;

/** 工作台业务 MVC 接口：管理员鉴权生成、试算及配置管理；静态页面由 ConsoleController 提供。 */
@RestController
public class DesignerController {
  /** 独立设计核心，不直接访问业务库。 */
  private final DesignService designer;
  /** 统一配置与场景生命周期管理。 */
  private final ManagedDesignService management;
  /** 当前节点实际算子目录。 */
  private final RuleOperatorRegistry operators;
  /** 当前部署可运行的执行方式，用于禁止发布未接通的远程任务。 */
  private final Set<ExecutorType> available = EnumSet.of(ExecutorType.BUILTIN, ExecutorType.SCRIPT);
  /** 当前已部署的平台 Java 规则名称。 */
  private final Set<String> extensions;
  /** 已配置远程调用凭据的引用，不返回任何凭据内容。 */
  private final Set<String> remoteRefs;
  /** 组装与线上同源的算子、扩展与发布服务。 */
  public DesignerController(
      RuleOperatorRegistry operators,
      ValidationServerProperties properties,
      ApplicationContext context,
      ManagedDesignService management) {
    this.management = management;
    this.operators = operators;
    Map<String, RuleExecutor> beans = context.getBeansOfType(RuleExecutor.class);
    this.designer = new DesignService(operators, beans);
    this.extensions = new TreeSet<>(beans.keySet());
    this.remoteRefs = new TreeSet<>(properties.getExecutorTokens().keySet());
    if (!extensions.isEmpty()) available.add(ExecutorType.EXTENSION);
    if (!remoteRefs.isEmpty()) {
      available.add(ExecutorType.RPC);
      available.add(ExecutorType.REMOTE);
    }
  }
  /** 导出三维类型和实际目录；不把未部署的扩展伪装成可用能力。 */
  @PostMapping("/designer/catalog")
  public Map<String, Object> catalog(
      @RequestAttribute(BearerAuthenticationFilter.PRINCIPAL) String principal) {
    admin(principal);
    Map<String, Object> result = new LinkedHashMap<>();
    result.put("operators", operators.catalog());
    result.put("validationTypes", ValidationType.values());
    result.put("ruleModes", RuleMode.values());
    result.put("executorTypes", ExecutorType.values());
    result.put("availableExecutorTypes", available);
    result.put("extensions", extensions);
    result.put("remoteRefs", remoteRefs);
    return result;
  }
  /** 生成采集 JSON 与规则计划并使用真实引擎试算；不会写入线上实例。 */
  @PostMapping("/designer/preview")
  public Preview preview(
      @RequestAttribute(BearerAuthenticationFilter.PRINCIPAL) String principal,
      @RequestBody Design body) {
    admin(principal);
    return checked(body);
  }
  /** 发布时重新校验当前请求，禁止用旧试算结果发布已修改草稿。 */
  @PostMapping("/designer/publish")
  public Map<String, Object> publish(
      @RequestAttribute(BearerAuthenticationFilter.PRINCIPAL) String principal,
      @RequestBody Design body) {
    admin(principal);
    Preview preview = checked(body);
    if (!preview.valid) throw new ProtocolException(422, "试算未通过配置校验，请先处理错误");
    management.publishLegacy(principal, body, preview);
    Map<String, Object> result = new LinkedHashMap<>();
    result.put("status", "ACCEPTED");
    result.put("planId", preview.plan.planId);
    result.put("digest", preview.digest);
    result.put("reconcile", preview.reconcile);
    return result;
  }
  /** 列出保存的应用和场景，使用游标分页。 */
  @PostMapping("/designer/scenes/list")
  public ManagedDesignModels.Page managedList(
      @RequestAttribute(BearerAuthenticationFilter.PRINCIPAL) String principal,
      @RequestBody ManagedDesignModels.Query body) {
    return management.list(principal, body);
  }
  /** 打开平台已保存的草稿和场景状态。 */
  @PostMapping("/designer/scenes/get")
  public ManagedDesignModels.Detail managedGet(
      @RequestAttribute(BearerAuthenticationFilter.PRINCIPAL) String principal,
      @RequestBody ManagedDesignModels.Key body) {
    return management.get(principal, body);
  }
  /** 保存采集定义、规则草稿和脱敏样例。 */
  @PostMapping("/designer/scenes/save")
  public ManagedDesignModels.Detail managedSave(
      @RequestAttribute(BearerAuthenticationFilter.PRINCIPAL) String principal,
      @RequestBody ManagedDesignModels.Save body) {
    return management.save(principal, body);
  }
  /** 复制已保存配置到新场景，不自动发布。 */
  @PostMapping("/designer/scenes/copy")
  public ManagedDesignModels.Detail managedCopy(
      @RequestAttribute(BearerAuthenticationFilter.PRINCIPAL) String principal,
      @RequestBody ManagedDesignModels.Copy body) {
    return management.copy(principal, body);
  }
  /** 暂停、恢复或下线场景，不声称SDK已同步。 */
  @PostMapping("/designer/scenes/state")
  public ManagedDesignModels.Detail managedState(
      @RequestAttribute(BearerAuthenticationFilter.PRINCIPAL) String principal,
      @RequestBody ManagedDesignModels.State body) {
    return management.state(principal, body);
  }
  /** 查询场景操作历史。 */
  @PostMapping("/designer/scenes/history")
  public java.util.List<io.reconcile.store.entity.ManagedRows.HistoryRow> managedHistory(
      @RequestAttribute(BearerAuthenticationFilter.PRINCIPAL) String principal,
      @RequestBody ManagedDesignModels.History body) {
    return management.history(principal, body);
  }
  /** 查看历史设计和冻结生成物。 */
  @PostMapping("/designer/scenes/historical")
  public Map<String, Object> managedHistorical(
      @RequestAttribute(BearerAuthenticationFilter.PRINCIPAL) String principal,
      @RequestBody ManagedDesignModels.Restore body) {
    return management.historical(principal, body);
  }
  /** 恢复历史到草稿，不影响已发布内容。 */
  @PostMapping("/designer/scenes/restore")
  public ManagedDesignModels.Detail managedRestore(
      @RequestAttribute(BearerAuthenticationFilter.PRINCIPAL) String principal,
      @RequestBody ManagedDesignModels.Restore body) {
    return management.restore(principal, body);
  }
  /** 下载已发布采集配置，校验多场景合并冲突。 */
  @PostMapping("/designer/scenes/download")
  public ManagedDesignModels.Artifact managedDownload(
      @RequestAttribute(BearerAuthenticationFilter.PRINCIPAL) String principal,
      @RequestBody ManagedDesignModels.Export body) {
    return management.download(principal, body);
  }
  /** 查看或下载已发布平台规则计划。 */
  @PostMapping("/designer/scenes/plan")
  public ScenePlan managedPlan(
      @RequestAttribute(BearerAuthenticationFilter.PRINCIPAL) String principal,
      @RequestBody ManagedDesignModels.Key body) {
    return management.publishedPlan(principal, body);
  }
  /** 从保存草稿重新试算，序号未变化才允许原子发布。 */
  @PostMapping("/designer/scenes/publish")
  public ManagedDesignModels.Detail managedPublish(
      @RequestAttribute(BearerAuthenticationFilter.PRINCIPAL) String principal,
      @RequestBody ManagedDesignModels.Change body) {
    Design draft = management.forPublish(principal, body);
    Preview preview = checked(draft);
    if (!preview.valid) throw new ProtocolException(422, "试算未通过配置校验，请先处理错误");
    return management.publish(principal, body, draft, preview);
  }
  /** 工作台错误保留字段级说明；不返回业务样例和内部堆栈。 */
  private Preview checked(Design body) {
    try {
      Preview p = designer.preview(body);
      for (CheckSpec rule : p.plan.checks) {
        ExecutorSpec e = p.plan.executors.get(rule.executorRef);
        if (!available.contains(e.type)) p.errors.add(rule.checkId + "：当前部署未启用 " + e.type);
        if ((e.type == ExecutorType.RPC || e.type == ExecutorType.REMOTE)
            && !remoteRefs.contains(e.executorRef)) p.errors.add("远程执行器引用未配置调用凭据：" + e.executorRef);
        if (e.type == ExecutorType.EXTENSION && !extensions.contains(rule.validatorId))
          p.errors.add("平台扩展未部署：" + rule.validatorId);
      }
      p.valid = p.valid && p.errors.isEmpty();
      return p;
    } catch (IllegalArgumentException error) {
      throw new ProtocolException(422, error.getMessage());
    }
  }
  /** 限制设计与发布权限，与现有场景管理保持一致。 */
  private void admin(String principal) {
    if (!"admin".equals(principal)) throw new ProtocolException(403, "需要管理员权限");
  }
}
