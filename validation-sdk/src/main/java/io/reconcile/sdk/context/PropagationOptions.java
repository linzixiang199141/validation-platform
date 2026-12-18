package io.reconcile.sdk.context;

import java.util.*;

/** 上下文传递配置；独立于采集绑定的 CONTEXT/RULE 取键方式，未配置的通道默认关闭。 */
public class PropagationOptions {
  /** 按逻辑调用链命名的通道；同一应用可为不同场景配置独立通道。 */
  public Map<String, Channel> channels = new LinkedHashMap<String, Channel>();
  /** 传递方式；选择中间件并不代表客户端已经具备附件透传能力。 */
  public enum Mode {
    /** 不读写任何跨进程附件。 */
    DISABLED,
    /** 由过滤器显式传入专用 Map；SDK 不修改业务 DTO。 */
    EXPLICIT,
    /** 使用已注册、通过能力检查的中间件适配器。 */
    MIDDLEWARE
  }
  /** 配置开启但适配器缺失或不兼容时的启动行为。 */
  public enum UnsupportedPolicy {
    /** 关闭该通道，通过状态和计数暴露原因；业务仍可启动。 */
    DISABLE_AND_COUNT,
    /** 阻止 SDK 初始化，适用于要求透传必须有效的应用。 */
    FAIL_STARTUP
  }
  /** 单个逻辑通道的参数，收发方向及场景白名单均需要显式确认。 */
  public static class Channel {
    /** 默认关闭；不会自动探测并启用 HTTP/ROCKETMQ。 */
    public Mode mode = Mode.DISABLED;
    /** MIDDLEWARE 必填，匹配适配器 id；例如团队提供的 http-context。 */
    public String adapterId;
    /** 是否向出站请求或消息注入当前上下文。 */
    public boolean inject = true;
    /** 是否从入站请求或消息恢复上下文。 */
    public boolean extract = true;
    /** 允许传递的场景，不支持通配符；开启通道时至少一个。 */
    public List<String> scenes = new ArrayList<String>();
    /** 默认禁用不兼容通道并记录，用户可选择启动失败。 */
    public UnsupportedPolicy unsupportedPolicy = UnsupportedPolicy.DISABLE_AND_COUNT;
  }
  /** 校验可移植配置结构；运行环境的版本与插件能力由适配器在 SDK 初始化时验证。 */
  public void validate() {
    if (channels == null || channels.size() > 64)
      throw new IllegalArgumentException("Propagation channels must be 0..64");
    for (Map.Entry<String, Channel> entry : channels.entrySet()) {
      if (entry.getKey() == null || !entry.getKey().matches("[A-Za-z0-9_.-]{1,128}"))
        throw new IllegalArgumentException("Invalid propagation channel id");
      Channel c = entry.getValue();
      if (c == null
          || c.mode == null
          || c.unsupportedPolicy == null
          || c.scenes == null
          || c.scenes.size() > 64)
        throw new IllegalArgumentException("Invalid propagation channel: " + entry.getKey());
      for (String scene : c.scenes)
        if (scene == null || !scene.matches("[A-Za-z0-9_.-]{1,128}"))
          throw new IllegalArgumentException("Invalid propagation scene");
      if (c.mode != Mode.DISABLED && (c.scenes.isEmpty() || (!c.inject && !c.extract)))
        throw new IllegalArgumentException("Enabled channel requires scenes and direction");
      if (c.mode == Mode.MIDDLEWARE
          && (c.adapterId == null || !c.adapterId.matches("[A-Za-z0-9_.-]{1,128}")))
        throw new IllegalArgumentException("Middleware channel requires adapterId");
    }
  }
}
