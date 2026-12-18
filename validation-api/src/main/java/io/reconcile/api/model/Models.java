package io.reconcile.api.model;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import java.util.*;

/** 对账传输与快照模型集合。纯 Java DTO，不依赖 Spring/HTTP/ROCKETMQ，字段语义由平台统一校验。 */
public final class Models {
  /** 构造Models，固定所需依赖和运行参数；对账传输与快照模型集合。纯 Java DTO，不依赖 Spring/HTTP/ROCKETMQ，字段语义由平台统一校验。 */
  private Models() {}

  /** 对账输入形态及验证意图枚举，不等同于执行器类型。 */
  public enum ValidationType {
    /** 双边或多侧数据比较，平台等待计划声明的全部数据侧。 */
    PAIR_COMPARE,
    /** 单边结果按可信依据和断言校验，不要求存在老逻辑结果。 */
    SINGLE_VALIDATE,
    /** 仅采集观测，不产生规则通过结论。 */
    OBSERVE_ONLY
  }

  /** 单规则判定状态。FAIL 在实例层汇总为 DIFF；SKIP 不能作为必需规则通过。 */
  public enum CheckStatus {
    /** 规则执行完成且满足约束。 */
    PASS,
    /** 规则执行完成但发现差异，实例层汇总为 DIFF。 */
    FAIL,
    /** 规则前置条件不适用；必需规则跳过不能算通过。 */
    SKIP,
    /** 缺少字段/依据或类型不匹配，无法可靠判定。 */
    UNCOMPARABLE,
    /** 执行异常、超时或规则配置错误。 */
    ERROR
  }

  /** 平台声明式规则语义分类，与脚本/内置等执行机制独立。 */
  public enum RuleMode {
    /** 字段取值、转换和关系比较，支持不同侧不同路径。 */
    FIELD_COMPARE,
    /** 按输入/结果快照执行条件断言，可验证单边新增逻辑。 */
    ASSERTION,
    /** 对已提供的明细数组计数、求和或按键比较。 */
    AGGREGATE_COMPARE,
    /** 检查声明应到的数据侧；缺边超时由实例到期机制处理。 */
    COMPLETENESS
  }

  /** 规则执行方式分类。SCRIPT 为平台 Lua，RPC/ROCKETMQ 为兼容远程适配。 */
  public enum ExecutorType {
    /** 由平台内置白名单规则执行器处理。 */
    BUILTIN,
    /** 由平台注册的可信 Java 扩展执行，普通 SDK 无需实现。 */
    EXTENSION,
    /** 保留的远程校验模式，仅显式配置时使用。 */
    REMOTE,
    /** 兼容远程 RPC/HTTP 校验模式，默认平台内置规则不使用。 */
    RPC,
    /** 保留的远程任务消息分发模式。 */
    ROCKETMQ,
    /** 由平台受限 Lua 子进程执行脚本，不反向调用使用方。 */
    SCRIPT
  }

  /** 单条校验规则定义。规则模式和执行方式独立，支持字段比较、断言、集合汇总与完整性。 */
  public static class CheckSpec {
    /** 校验语义，与执行器类型独立；未设置时兼容旧 ruleType 算子配置。 */
    public RuleMode mode;
    /** 计划内唯一规则标识，回报必须覆盖任务要求的全部规则且不能重复。 */
    public String checkId;
    /** 平台扩展或可选远程校验器名称；普通内置规则使用 BUILTIN。 */
    public String validatorId = "BUILTIN";
    /** 兼容原子算子名称，如 EQ/RANGE/WHEN；新规则可通过 mode 明确语义。 */
    public String ruleType;
    /** 计划内执行器配置引用；相同执行器的规则按任务分组。 */
    public String executorRef = "platform";

    /** 是否参与最终通过判定；必需规则 SKIP 或 UNCOMPARABLE 不能视为通过。 */
    public boolean required = true;
    /** 规则参数 JSON；包含取值路径、转换、算子或脚本，不允许任意 SQL。 */
    public JsonNode params = JsonNodeFactory.instance.objectNode();
  }

  /** 规则执行位置与限时配置。优先平台执行，外部回调属于可选能力。 */
  public static class ExecutorSpec {
    /** 计划内执行器配置引用；相同执行器的规则按任务分组。 */
    public String executorRef;
    /** 经过传输认证的执行者/生产者身份；平台会校验其场景和数据侧权限。 */
    public String principal;
    /** 外部执行器服务地址；仅使用管理员发布的可信配置，不从采集数据中读取。 */
    public String endpoint;

    /** 执行器类型；BUILTIN/SCRIPT/EXTENSION 在平台执行，REMOTE/RPC/ROCKETMQ 为可选外部适配。 */
    public ExecutorType type = ExecutorType.BUILTIN;
    /** 本次调用或执行超时，单位毫秒；客户端必须设置有限连接和读取超时。 */
    public long timeoutMs = 5000;
  }

  /** 场景级不可变对账计划。声明应到数据侧、校验规则、执行器及截止时间，按场景复用而非每请求创建。 */
  public static class ScenePlan {
    /** 对账计划所属应用/租户标识；跨应用双边使用相同值，身份另由 principal 校验。 */
    public String appId;
    /** 业务对账场景标识，例如 LIMIT_CHECK；与应用、计划共同限定规则范围。 */
    public String sceneId;
    /** 已发布不可变规则计划标识；相同标识不能覆盖规则内容，重验可引用新计划。 */
    public String planId;

    /** 输入验证类型：双边比较、单边校验或仅观测；仅观测不能宣称质量通过。 */
    public ValidationType validationType;
    /** 数据侧到可信生产者身份的映射，同时确定实例应收到的数据侧集合。 */
    public Map<String, String> sources = new LinkedHashMap<>();

    /** 计划/任务要求的规则或实际规则结果列表；规则结果不能省略可选项。 */
    public List<CheckSpec> checks = new ArrayList<>();
    /** 执行器名称到配置的映射，固定在计划快照中，不随运行中配置变动。 */
    public Map<String, ExecutorSpec> executors = new LinkedHashMap<>();
    /** 从平台建立实例起允许数据到齐的时间，单位毫秒，超过则记录缺失。 */
    public long evidenceTimeoutMs = 30000;
  }

  /** 单个数据侧的结果快照事件。eventId 负责去重，matchKey 负责关联，stage 区分计算与提交结果。 */
  public static class EvidenceEvent {
    /** 可选租户提示；服务端按认证关系校验，不能据此取得其他租户权限。 */
    @com.fasterxml.jackson.annotation.JsonInclude(
        com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL)
    public String tenantId;
    /** 数据阶段，属于关联维度；计算结果和提交结果不能混组。 */
    public String stage = "CALCULATION";
    /** 执行异常类型，非空时平台不得把 null 返回值判断为通过。 */
    public String executionError;
    /** 采集事件去重标识；同一事件重试和 ROCKETMQ/HTTP 降级必须复用，内容冲突拒绝。 */
    public String eventId;
    /** 对账计划所属应用/租户标识；跨应用双边使用相同值，身份另由 principal 校验。 */
    public String appId;
    /** 业务对账场景标识，例如 LIMIT_CHECK；与应用、计划共同限定规则范围。 */
    public String sceneId;
    /** 已发布不可变规则计划标识；相同标识不能覆盖规则内容，重验可引用新计划。 */
    public String planId;
    /** 执行批次/重验轮次，双边必须相同；更换此值生成新的独立实例。 */
    public String runId;
    /** 业务关联键；来源为共享上下文或规则提取，不能使用每次变化的 eventId。 */
    public String matchKey;
    /** 当前数据在对账计划中的角色，由计划配置授权生产者，例如 BASELINE/CANDIDATE。 */
    public String side;

    /** 采集时固定的输入 JSON；只存放必要字段，不能校验时读取已变化的当前值替代。 */
    public JsonNode input = JsonNodeFactory.instance.objectNode();
    /** 实际执行结果 JSON 快照，保留原始字段形态供平台映射比较。 */
    public JsonNode result = JsonNodeFactory.instance.objectNode();
    /** 校验依据或差异证据 JSON，包含当时次数、规则配置等必要快照。 */
    public JsonNode evidence = JsonNodeFactory.instance.objectNode();
    /** 结果实际观测时间，Unix 毫秒；传输重试不得重写该时间。 */
    public long observedAt;
  }

  /** 平台创建的不可变校验任务。携带规则和输入摘要，执行器只能返回规则结果。 */
  public static class ValidationTask {
    /** 平台生成的校验任务键，关联固定规则和输入摘要，重试保持不变。 */
    public String taskId;
    /** 平台生成的实例键，隔离应用、场景、计划、批次、阶段和业务关联键。 */
    public String caseId;
    /** 对账计划所属应用/租户标识；跨应用双边使用相同值，身份另由 principal 校验。 */
    public String appId;
    /** 业务对账场景标识，例如 LIMIT_CHECK；与应用、计划共同限定规则范围。 */
    public String sceneId;
    /** 计划内执行器配置引用；相同执行器的规则按任务分组。 */
    public String executorRef;
    /** 经过传输认证的执行者/生产者身份；平台会校验其场景和数据侧权限。 */
    public String principal;

    /** 任务使用的规则计划摘要，防止旧规则回报覆盖新任务。 */
    public String planDigest;
    /** 任务使用的输入快照摘要，回报必须与该摘要一致。 */
    public String evidenceDigest;

    /** 输入验证类型：双边比较、单边校验或仅观测；仅观测不能宣称质量通过。 */
    public ValidationType validationType;
    /** 本任务选定的执行器或执行服务，负责校验但不能直接改最终实例状态。 */
    public ExecutorSpec executor;
    /** 平台计算的截止时间，Unix 毫秒；到期检查按实例/任务键读取而非扫描结果表。 */
    public long deadlineAt;
    /** 计划/任务要求的规则或实际规则结果列表；规则结果不能省略可选项。 */
    public List<CheckSpec> checks = new ArrayList<>();
    /** 数据侧到结果事件的映射；当前每侧一个终态结果，明细可放在结果数组中。 */
    public Map<String, EvidenceEvent> results = new LinkedHashMap<>();
  }

  /** 单条规则的标准结果。保存状态、判定原因、期望值和实际值，供展示和统计。 */
  public static class CheckResult {
    /** 计划内唯一规则标识，回报必须覆盖任务要求的全部规则且不能重复。 */
    public String checkId;
    /** 机器可读判定原因，供指标分组和告警，不能用它替代状态字段。 */
    public String reasonCode;
    /** 可读判定说明，不应包含凭据或完整敏感业务数据。 */
    public String message;

    /** 当前结果状态；规则使用 PASS/FAIL/SKIP/UNCOMPARABLE/ERROR，实例状态由平台汇总。 */
    public CheckStatus status;
    /** 规则计算或配置得到的期望值，用于差异展示和追溯。 */
    public JsonNode expected;
    /** 规则从实际数据取得的值，用于与期望值比较。 */
    public JsonNode actual;
    /** 校验依据或差异证据 JSON，包含当时次数、规则配置等必要快照。 */
    public JsonNode evidence;

    /** 创建含规则标识、状态和原因的标准结果对象。 */
    public static CheckResult of(String id, CheckStatus status, String reason) {
      CheckResult r = new CheckResult();
      r.checkId = id;
      r.status = status;
      r.reasonCode = reason;
      return r;
    }
  }

  /** 完整任务校验回报。平台验证任务归属、输入摘要及规则覆盖后才更新实例。 */
  public static class ValidationReport {
    /** 平台生成的校验任务键，关联固定规则和输入摘要，重试保持不变。 */
    public String taskId;
    /** 平台生成的实例键，隔离应用、场景、计划、批次、阶段和业务关联键。 */
    public String caseId;
    /** 计划内执行器配置引用；相同执行器的规则按任务分组。 */
    public String executorRef;
    /** 任务使用的规则计划摘要，防止旧规则回报覆盖新任务。 */
    public String planDigest;
    /** 任务使用的输入快照摘要，回报必须与该摘要一致。 */
    public String evidenceDigest;

    /** 计划/任务要求的规则或实际规则结果列表；规则结果不能省略可选项。 */
    public List<CheckResult> checks = new ArrayList<>();
    /** 本任务执行耗时，毫秒，不包含上报排队耗时。 */
    public long costMs;

    /** 从固定任务复制身份和摘要构造报告骨架，规则结果由执行器补齐。 */
    public static ValidationReport forTask(ValidationTask t) {
      ValidationReport r = new ValidationReport();
      r.taskId = t.taskId;
      r.caseId = t.caseId;
      r.executorRef = t.executorRef;
      r.planDigest = t.planDigest;
      r.evidenceDigest = t.evidenceDigest;
      return r;
    }
  }

  /** 平台保存的任务运行状态与终态回报摘要，用于幂等和超时恢复。 */
  public static class TaskState {
    /** 固定输入与规则的校验任务，不得直接修改后影响其他规则。 */
    public ValidationTask task;
    /** 当前结果状态；规则使用 PASS/FAIL/SKIP/UNCOMPARABLE/ERROR，实例状态由平台汇总。 */
    public String status = "WAIT";
    /** 已接收终态回报的摘要；相同摘要幂等，不同摘要视为冲突。 */
    public String reportDigest;

    /** 完整规则执行回报；缺失代表尚未收到可确认的校验结果。 */
    public ValidationReport report;
  }

  /** 一次对账实例快照。保存计划、双边/单边证据、任务状态和结果变更序号。 */
  public static class CaseView {
    /** 归档提交时间，0表示在线；采集和报告已自动从归档回读，不能用归档状态推断对账通过。 */
    public long archivedAt;
    /** 本实例的数据阶段，默认计算阶段。 */
    public String stage = "CALCULATION";
    /** 平台生成的实例键，隔离应用、场景、计划、批次、阶段和业务关联键。 */
    public String caseId;
    /** 对账计划所属应用/租户标识；跨应用双边使用相同值，身份另由 principal 校验。 */
    public String appId;
    /** 业务对账场景标识，例如 LIMIT_CHECK；与应用、计划共同限定规则范围。 */
    public String sceneId;
    /** 执行批次/重验轮次，双边必须相同；更换此值生成新的独立实例。 */
    public String runId;
    /** 业务关联键；来源为共享上下文或规则提取，不能使用每次变化的 eventId。 */
    public String matchKey;

    /** 实例建立时固定的规则计划快照，保证重试和回溯使用相同规则。 */
    public ScenePlan plan;
    /** 平台计算的截止时间，Unix 毫秒；到期检查按实例/任务键读取而非扫描结果表。 */
    public long deadlineAt;
    /** 实例结果变更序号；接受新回报即增长，便于下游去重和顺序处理。 */
    public long eventSeq;

    /** 当前结果状态；规则使用 PASS/FAIL/SKIP/UNCOMPARABLE/ERROR，实例状态由平台汇总。 */
    public String status = "WAIT";
    /** 数据侧到结果事件的映射；当前每侧一个终态结果，明细可放在结果数组中。 */
    public Map<String, EvidenceEvent> results = new LinkedHashMap<>();
    /** 实例关联的校验任务及状态，以 taskId 为键。 */
    public Map<String, TaskState> tasks = new LinkedHashMap<>();
  }

  /** 差异及处理记录。校验状态与人工处理状态分开，修复关闭需要通过的重验证明。 */
  public static class Finding {
    /** 平台生成的实例键，隔离应用、场景、计划、批次、阶段和业务关联键。 */
    public String caseId;
    /** 当前结果状态；规则使用 PASS/FAIL/SKIP/UNCOMPARABLE/ERROR，实例状态由平台汇总。 */
    public String status;
    /** 差异人工处理状态 OPEN/EXPECTED/FIXED/IGNORED；独立于原始校验结论。 */
    public String resolution = "OPEN";
    /** 差异处理者身份，平台根据认证主体填写。 */
    public String owner;
    /** 处理原因说明；标记已修复时还必须关联通过的重验实例。 */
    public String note;
    /** 证明修复有效的新重验实例，要求同业务键/阶段且结果通过。 */
    public String verifiedCaseId;

    /** 差异状态和人工处理的追加记录，保留处理轨迹。 */
    public List<String> history = new ArrayList<>();
    /** 最近一次状态或处理信息更新时间，Unix 毫秒。 */
    public long updatedAt;
  }

  /** 传输确认回执。ACCEPTED/DUPLICATE 表示平台确认；BROKER_ACCEPTED 仅表示消息代理接收。 */
  public static class Receipt {
    /** 回执中的事件、任务或实例标识，具体语义由调用接口决定。 */
    public String id;
    /** 当前结果状态；规则使用 PASS/FAIL/SKIP/UNCOMPARABLE/ERROR，实例状态由平台汇总。 */
    public String status;

    /** 构造Receipt，固定所需依赖和运行参数；传输确认回执。ACCEPTED/DUPLICATE 表示平台确认；BROKER_ACCEPTED 仅表示消息代理接收。 */
    public Receipt() {}

    /** 构造Receipt，固定所需依赖和运行参数；传输确认回执。ACCEPTED/DUPLICATE 表示平台确认；BROKER_ACCEPTED 仅表示消息代理接收。 */
    public Receipt(String id, String status) {
      this.id = id;
      this.status = status;
    }
  }

  /** 结果流水分页读取条件，用于分析/数仓增量消费，当前游标限单库。 */
  public static class OutcomeQuery {
    /** 结果流水读取游标；本期只适用于单库，未来分片改为每分片独立游标。 */
    public long after;
    /** 一次读取的最大记录数；服务端检查范围避免无界查询。 */
    public int limit = 100;
  }

  /** 差异处理请求。包含原因和可选重验实例，不允许直接篡改历史校验结果。 */
  public static class Handling {
    /** 平台生成的实例键，隔离应用、场景、计划、批次、阶段和业务关联键。 */
    public String caseId;
    /** 差异人工处理状态 OPEN/EXPECTED/FIXED/IGNORED；独立于原始校验结论。 */
    public String resolution;
    /** 处理原因说明；标记已修复时还必须关联通过的重验实例。 */
    public String note;
    /** 证明修复有效的新重验实例，要求同业务键/阶段且结果通过。 */
    public String verifiedCaseId;
  }

  /** 带生产者身份和 HMAC 的消息信封，平台先验签再解析业务内容。 */
  public static class SignedMessage {
    /** 经过传输认证的执行者/生产者身份；平台会校验其场景和数据侧权限。 */
    public String principal;
    /** 传输或持久化的固定 JSON 内容；摘要和签名均基于该内容计算。 */
    public String body;
    /** 消息 HMAC 签名；验证失败拒绝处理，不能只信任消息自报身份。 */
    public String signature;
  }
}
