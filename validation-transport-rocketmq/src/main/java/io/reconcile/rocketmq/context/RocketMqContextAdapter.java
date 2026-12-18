package io.reconcile.rocketmq.context;

import io.reconcile.sdk.context.ContextCarrier;
import io.reconcile.sdk.context.ContextTransportAdapter;
import java.util.*;
import org.apache.rocketmq.common.message.Message;
import org.apache.rocketmq.common.message.MessageAccessor;

/** RocketMQ 消息自定义属性适配器；在发送前和消费业务前显式调用 ContextPropagation。 */
public final class RocketMqContextAdapter implements ContextTransportAdapter {
  /** 与传播配置 adapterId 一致的稳定名称。 */
  public String id() {
    return "rocketmq-context";
  }
  /** 检查实际客户端属性 API；真实 Broker 链路仍需集成测试。 */
  public Capability probe() {
    try {
      Message.class.getMethod("putUserProperty", String.class, String.class);
      Message.class.getMethod("getUserProperty", String.class);
      MessageAccessor.class.getMethod("clearProperty", Message.class, String.class);
      String version = Message.class.getPackage().getImplementationVersion();
      return new Capability(
          version == null ? "unknown" : version,
          true,
          true,
          "RocketMQ message property API available");
    } catch (NoSuchMethodException error) {
      return new Capability("unknown", false, false, "Message property API unavailable");
    }
  }
  /** 仅读取专用属性，MessageExt 作为 Message 子类可直接使用。 */
  public Map<String, String> read(Object carrier) {
    Message message = (Message) carrier;
    Map<String, String> values = new LinkedHashMap<String, String>();
    values.put(ContextCarrier.SCENE, message.getUserProperty(ContextCarrier.SCENE));
    values.put(ContextCarrier.KEY, message.getUserProperty(ContextCarrier.KEY));
    return values;
  }
  /** 清理并重写专用属性，空映射清除旧值，保留其他消息属性。 */
  public void write(Object carrier, Map<String, String> values) {
    Message message = (Message) carrier;
    MessageAccessor.clearProperty(message, ContextCarrier.SCENE);
    MessageAccessor.clearProperty(message, ContextCarrier.KEY);
    for (String key : Arrays.asList(ContextCarrier.SCENE, ContextCarrier.KEY))
      if (values.get(key) != null) message.putUserProperty(key, values.get(key));
  }
}
