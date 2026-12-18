package io.reconcile.designer.model;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import io.reconcile.api.model.Models.*;
import io.reconcile.sdk.capture.CaptureBinding;
import java.util.*;

/** 规则工作台协议；设计草稿、生成物和试算报告独立于业务采集事件。 */
public final class DesignModels {
  /** 工具命名空间不创建实例。 */
  private DesignModels() {}
  /** 用户提交的场景草稿；样例只用于试算，不随生成配置进入线上规则。 */
  public static class Design extends io.reconcile.sdk.capture.DeliveryOptions {
    /** 上下文通道配置，生成并保存到 reconcile.json；中间件能力在使用方运行环境验证。 */
    public io.reconcile.sdk.context.PropagationOptions propagation =
        new io.reconcile.sdk.context.PropagationOptions();
    /** 场景级类型、规则列表与执行器；sources 由采集点的身份映射生成。 */
    public ScenePlan plan = new ScenePlan();
    /** 采集点和每侧默认样例，支持一至十六侧。 */
    public List<Point> points = new ArrayList<>();
    /** 全部采集点共享的执行批次。 */
    public String runId = "default";
    /** 数据阶段，计算和提交必须分开设计。 */
    public String stage = "CALCULATION";
    /** 全部采集点采用相同的确定性采样比例。 */
    public double sampleRate = 1;
    /** 关联方式，公共上下文或者字段规则。 */
    public CaptureBinding.CorrelationMode correlationMode = CaptureBinding.CorrelationMode.RULE;
    /** CONTEXT 配置式 AOP 公共入口的完整签名，必须包围双边调用。 */
    public String scopeMethod = "";
    /** 用户确认已经通过注解或显式调用建立并传播共享上下文。 */
    public boolean sharedContextProvided;
    /** 附加试算样例；每组必须提供所有数据侧，可声明规则的预期状态。 */
    public List<Fixture> fixtures = new ArrayList<>();
  }
  /** 一个数据侧的采集定义。 */
  public static class Point {
    /** 复用 SDK 原始绑定协议；app/scene/plan/run/stage/sampleRate 从场景统一覆盖生成。 */
    public CaptureBinding binding = new CaptureBinding();
    /** 该侧实际生产者身份，写入场景 sources 用于服务端鉴权。 */
    public String principal;
    /** 完整方法签名；留空表示由注解或显式 SDK 调用引用 bindingId。 */
    public String method = "";
    /** RETURN 或 AFTER_COMMIT；后者要求真实事务且在提交后发送。 */
    public String timing = "RETURN";
    /** 采集输入根，必须是包含 args/result/context 的对象。 */
    public JsonNode sample = JsonNodeFactory.instance.objectNode();
  }
  /** 一组额外测试向量，不会写入在线场景配置。 */
  public static class Fixture {
    /** 可读样例名称，例如次数超限。 */
    public String name;
    /** 每个 side 对应的 args/result/context 采集样例。 */
    public Map<String, JsonNode> samples = new LinkedHashMap<>();
    /** 每条规则的预期状态；未填写的规则只展示执行结果。 */
    public Map<String, CheckStatus> expected = new LinkedHashMap<>();
  }
  /** 返回生成物和样例报告；valid 表示配置可执行，不代表业务结果全部正确。 */
  public static class Preview {
    /** 仅在配置有效、样例可执行且声明的期望匹配时允许从工作台发布。 */
    public boolean valid = true;
    /** 可直接交给普通 Spring/Boot SDK 加载的配置。 */
    public JsonNode reconcile;
    /** 可发布到平台的不可变场景规则；不含样例。 */
    public ScenePlan plan;
    /** 发布和下载前用于识别生成物内容。 */
    public String digest;
    /** 不妨碍导出的接入提示和保留能力说明。 */
    public List<String> warnings = new ArrayList<>();
    /** 可定位的规则或样例错误，出现时禁止工作台发布。 */
    public List<String> errors = new ArrayList<>();
    /** 默认样例和附加样例的真实引擎执行报告。 */
    public List<Trial> trials = new ArrayList<>();
  }
  /** 一组样例的完整报告，关联预览和规则结果同时返回。 */
  public static class Trial {
    /** 样例名称。 */
    public String name;
    /** 每侧提取的关联键；CONTEXT 使用明确标注的演示共享键。 */
    public Map<String, String> matchKeys = new LinkedHashMap<>();
    /** 提取后的事件快照，可查看规则取值根。 */
    public Map<String, EvidenceEvent> results = new LinkedHashMap<>();
    /** 平台真实规则引擎产生的标准结果，包含实际值、期望值和原因。 */
    public List<CheckResult> checks = new ArrayList<>();
    /** 各检查项的子表达式取值轨迹；集合逐项轨迹不展开。 */
    public Map<String, List<Step>> traces = new LinkedHashMap<>();
  }
  /** 有界试算轨迹的一步；不会修改规则和线上执行结果。 */
  public static class Step {
    /** 节点在规则参数中的位置。 */
    public String location;
    /** 当前节点的声明式配置。 */
    public JsonNode expression;
    /** 该节点执行得到的值。 */
    public JsonNode value;
    /** 缺值或配置错误时的说明。 */
    public String error;
  }
}
