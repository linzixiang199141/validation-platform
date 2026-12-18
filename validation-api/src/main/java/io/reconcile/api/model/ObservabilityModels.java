package io.reconcile.api.model;

import io.reconcile.api.model.Models.*;
import java.util.*;

/** 对账结果查询协议；统计针对创建时间窗内实例的当前状态，独立于规则执行协议。 */
public final class ObservabilityModels {
  /** 工具容器不需要实例化。 */
  private ObservabilityModels() {}

  /** 列表和分析共享的精确筛选条件；所有时间均为 epoch 毫秒，窗口左闭右开。 */
  public static class Query {
    /** 必填：对账归属应用，不代替认证身份。 */
    public String appId;
    /** 必填：场景标识，将在线查询限定在一个场景。 */
    public String sceneId;
    /** 必填：实例创建时间下界，包含。 */
    public long fromAt;
    /** 必填：实例创建时间上界，不包含，最大跨度七天。 */
    public long toAt;
    /** 可选：不可变规则计划标识。 */
    public String planId;
    /** 可选：采集阶段，例如 CALCULATION。 */
    public String stage;
    /** 可选：业务关联键，精确匹配。 */
    public String matchKey;
    /** 可选：当前实例状态。 */
    public String status;
    /** 可选：人工处理状态；设置后仅查询存在异常记录的实例。 */
    public String resolution;
    /** 为 true 时包含曾产生异常记录的实例，即使迟到数据使当前结果恢复通过。 */
    public boolean findingsOnly;
    /** 可选：仅筛选出现该异常规则的实例，与 reasonCode/checkStatus 联合使用。 */
    public String checkId;
    /** 可选：异常规则原因码，精确匹配。 */
    public String reasonCode;
    /** 为 true 时只匹配未提供原因码的异常规则，与 reasonCode 互斥。 */
    public boolean reasonCodeMissing;
    /** 可选：FAIL/ERROR/UNCOMPARABLE/SKIP，限定规则结果。 */
    public String checkStatus;
    /** 列表每页条数，范围 1~100；分析接口忽略分页。 */
    public int limit = 50;
    /** 下一页游标的创建时间，与 beforeCaseId 同时提供。 */
    public Long beforeCreatedAt;
    /** 同时间戳时用实例标识保持稳定降序；必须来自上一页返回值。 */
    public String beforeCaseId;
  }

  /** 实例摘要；列表不读取采集 JSON，详情才读取大字段。 */
  public static class CaseRow {
    /** 对账实例唯一标识。 */
    public String caseId;
    /** 归属应用。 */
    public String appId;
    /** 接入场景。 */
    public String sceneId;
    /** 规则计划标识。 */
    public String planId;
    /** 本次业务运行标识。 */
    public String runId;
    /** 数据采集阶段。 */
    public String stage;
    /** 同场景双侧共享的业务关联键。 */
    public String matchKey;
    /** 双边比对、单边校验或只观察。 */
    public String validationType;
    /** 当前实例结论；人工处理不会改变它。 */
    public String status;
    /** 首次创建时间。 */
    public long createdAt;
    /** 实例最后更新时间。 */
    public long updatedAt;
    /** 数据齐备截止时间，不等于每个执行任务的截止时间。 */
    public long deadlineAt;
    /** 人工处理状态，null 表示未产生异常记录。 */
    public String resolution;
    /** 最后一次处理者，可能为空。 */
    public String owner;
  }

  /** 游标分页；不执行全量总数查询。 */
  public static class Page {
    /** 按创建时间、实例标识降序排列的当前页。 */
    public List<CaseRow> rows = new ArrayList<>();
    /** 后续仍有记录时返回的游标时间，否则为 null。 */
    public Long beforeCreatedAt;
    /** 后续仍有记录时返回的游标标识，否则为 null。 */
    public String beforeCaseId;
  }

  /** 一致性快照内读取的详情及处理权限。 */
  public static class Detail {
    /** 实例元数据，包括创建时间和人工状态。 */
    public CaseRow summary;
    /** 计划、各侧采集数据、执行任务及逐规则实际/预期结果。 */
    public CaseView instance;
    /** 异常处理及历史，没有异常时为 null。 */
    public Finding finding;
    /** 仅归属应用或管理员可处理；后端写入仍独立鉴权。 */
    public boolean canHandle;
  }

  /** 小时间段内创建的实例现在各是什么结果；不是当时的状态历史。 */
  public static class Bucket {
    /** 时间段下界，包含。 */
    public long fromAt;
    /** 时间段上界，不包含。 */
    public long toAt;
    /** 此段内创建的实例数量。 */
    public long total;
    /** 当前状态到数量的映射。 */
    public Map<String, Long> statuses = new LinkedHashMap<>();
  }

  /** 单条异常规则投影；仅用于有界分析，不读取大 JSON 字段。 */
  public static class FailureRow {
    /** 所属实例。 */
    public String caseId;
    /** 规则所属计划。 */
    public String planId;
    /** 计划内规则标识。 */
    public String checkId;
    /** 原因码，空值在分析中归为未提供原因。 */
    public String reasonCode;
    /** 规则结果状态。 */
    public String status;
    /** 是否必选；非必选失败不必然导致实例失败。 */
    public boolean required;
  }

  /** 按计划、规则、原因、状态和必选标记聚合的异常。 */
  public static class FailureGroup extends FailureRow {
    /** 异常规则记录数；一实例可能有多条规则。 */
    public long checks;
    /** 本组去重后的实例数。 */
    public long cases;
  }

  /** 有界实时查询得到的分析；超出容量整体拒绝，绝不将截断结果标为全量。 */
  public static class Overview {
    /** 服务端开始读取本次快照的时间。 */
    public long generatedAt;
    /** 本次查询时间下界。 */
    public long fromAt;
    /** 本次查询时间上界。 */
    public long toAt;
    /** 符合条件且有读取权限的去重实例总数。 */
    public long total;
    /** 当前状态分布。 */
    public Map<String, Long> statuses = new LinkedHashMap<>();
    /** 校验类型分布。 */
    public Map<String, Long> validationTypes = new LinkedHashMap<>();
    /** 产生过异常的实例按人工处理状态计数。 */
    public Map<String, Long> resolutions = new LinkedHashMap<>();
    /** MATCH/PASS/DIFF 数量之和；排除缺数、未完成、执行故障等。 */
    public long compared;
    /** DIFF / compared，分母为零时为 null，不代表通过。 */
    public Double differenceRate;
    /** 时间窗内按创建时间分段的当前状态分布。 */
    public List<Bucket> buckets = new ArrayList<>();
    /** 异常原因分组，按影响实例数降序，包含非必选规则。 */
    public List<FailureGroup> failures = new ArrayList<>();
  }
}
