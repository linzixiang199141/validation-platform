package io.reconcile.spring.config;

import io.reconcile.sdk.capture.CaptureBinding;
import io.reconcile.spring.aop.MethodCapture;
import java.util.*;

/** XML/Java/Boot 共用的接入配置；通过 JSON 资源固定绑定，避免旧 Spring 对公共字段绑定不一致。 */
public class CollectionOptions extends io.reconcile.sdk.capture.DeliveryOptions {
  /** 跨进程上下文传递配置；缺省为空，通道全部关闭。 */
  public io.reconcile.sdk.context.PropagationOptions propagation =
      new io.reconcile.sdk.context.PropagationOptions();
  /** 校验投递配置与上下文通道配置。 */
  @Override
  public void validate() {
    super.validate();
    if (propagation == null) throw new IllegalArgumentException("Propagation options required");
    propagation.validate();
  }
  /** 所有采集点绑定，可在同一应用中包含多个场景。 */
  public List<CaptureBinding> bindings = new ArrayList<CaptureBinding>();
  /** 无注解方法采集映射，键使用 CaptureAdvisor.signature 定义的完整签名。 */
  public Map<String, MethodCapture> methods = new LinkedHashMap<String, MethodCapture>();
  /** 无注解入口映射，值为场景。 */
  public Map<String, String> scopes = new LinkedHashMap<String, String>();
}
