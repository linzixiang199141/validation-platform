package io.reconcile.sdk.context;

import java.util.Map;

/** 中间件上下文扩展点；适配器必须线程安全，限定操作专用附件且禁止网络访问或阻塞。 */
public interface ContextTransportAdapter {
  /** 稳定标识，用于匹配配置的 adapterId；不得通过业务数据动态注册实现。 */
  String id();
  /** 检查实际加载的客户端版本、附件 API 和已启用的透传配置；未知能力应返回不支持。 */
  Capability probe();
  /** 从当前请求/消息载体提取 reconcile.scene 与 reconcile.key；不得消费或确认消息。 */
  Map<String, String> read(Object carrier);
  /** 替换载体内的两个专用附件，空 Map 表示删除旧值；保留其他所有中间件和业务附件。 */
  void write(Object carrier, Map<String, String> context);
  /** 运行时能力快照；能力探测不能替代部署后的多跳、重投和真实链路验收。 */
  final class Capability {
    /** 适配器实际检测到的客户端标识；未知填写 unknown，不推测版本。 */
    public final String runtimeVersion;
    /** 是否能够正确写入专用附件并交给真实传输链路。 */
    public final boolean canInject;
    /** 是否能够读取真实入站附件。 */
    public final boolean canExtract;
    /** 不包含业务数据或凭据的诊断说明。 */
    public final String detail;
    /** 固定本次探测结果；调用方按配置需要的方向判定是否可启用。 */
    public Capability(String runtimeVersion, boolean canInject, boolean canExtract, String detail) {
      this.runtimeVersion = runtimeVersion;
      this.canInject = canInject;
      this.canExtract = canExtract;
      this.detail = detail;
    }
  }
}
