package io.reconcile.sdk.context;

import io.reconcile.api.support.Json;
import java.util.*;

/** 可配置的上下文收发入口；过滤器/消息拦截器调用，运行时附件异常不覆盖业务执行结果。 */
public final class ContextPropagation {
  /** 固定配置与状态，发布后不允许外部更改；热更新需要重新创建本组件。 */
  private final Map<String, ActiveChannel> channels = new LinkedHashMap<String, ActiveChannel>();
  /** 未配置通道的调用指标，避免按请求参数无限创建指标对象。 */
  public final PropagationMetrics unconfigured = new PropagationMetrics();
  /** 内置显式附件适配器，不加载任何中间件客户端。 */
  private static final ContextTransportAdapter EXPLICIT = new ExplicitAdapter();
  /** 通道状态与指标，包含能力检查结果；查询不会触发再次探测。 */
  public static final class Status {
    /** CONFIG_DISABLED、ENABLED 或 UNSUPPORTED。 */
    public final String state;
    /** 实际检测的客户端版本，显式 Map 为 map。 */
    public final String runtimeVersion;
    /** 初始化诊断，不包含异常堆栈或业务数据。 */
    public final String detail;
    /** 本通道可观测计数。 */
    public final PropagationMetrics metrics;
    /** 创建只读状态，指标仅通过原子计数更新。 */
    private Status(String state, String version, String detail, PropagationMetrics metrics) {
      this.state = state;
      this.runtimeVersion = version;
      this.detail = detail;
      this.metrics = metrics;
    }
  }
  /** 内部固定运行通道，配置使用深副本。 */
  private static final class ActiveChannel {
    /** 收发方向与白名单。 */
    final PropagationOptions.Channel options;
    /** 未启用时为空，确保不会误调用中间件。 */
    final ContextTransportAdapter adapter;
    /** 对外只读状态。 */
    final Status status;
    /** 固定通道依赖。 */
    ActiveChannel(
        PropagationOptions.Channel options, ContextTransportAdapter adapter, Status status) {
      this.options = options;
      this.adapter = adapter;
      this.status = status;
    }
  }
  /** 校验配置、查找显式注册的适配器并按策略处理不兼容；不猜测客户端支持情况。 */
  public ContextPropagation(
      PropagationOptions options, Collection<ContextTransportAdapter> adapters) {
    if (options == null || adapters == null)
      throw new IllegalArgumentException("Propagation configuration required");
    PropagationOptions snapshot = Json.copy(options, PropagationOptions.class);
    snapshot.validate();
    Map<String, ContextTransportAdapter> registry = new HashMap<String, ContextTransportAdapter>();
    for (ContextTransportAdapter adapter : adapters) {
      if (adapter == null || adapter.id() == null || registry.put(adapter.id(), adapter) != null)
        throw new IllegalArgumentException("Duplicate or invalid context adapter");
    }
    for (Map.Entry<String, PropagationOptions.Channel> e : snapshot.channels.entrySet()) {
      PropagationOptions.Channel c = e.getValue();
      PropagationMetrics m = new PropagationMetrics();
      ContextTransportAdapter adapter = null;
      String state = "CONFIG_DISABLED", version = null, detail = "Disabled by configuration";
      if (c.mode != PropagationOptions.Mode.DISABLED) {
        state = "UNSUPPORTED";
        adapter = c.mode == PropagationOptions.Mode.EXPLICIT ? EXPLICIT : registry.get(c.adapterId);
        detail = "Adapter not registered";
        try {
          if (adapter != null) {
            ContextTransportAdapter.Capability cap = adapter.probe();
            if (cap == null) throw new IllegalStateException("Missing capability");
            version = cap.runtimeVersion;
            detail = cap.detail;
            if ((!c.inject || cap.canInject) && (!c.extract || cap.canExtract)) state = "ENABLED";
          }
        } catch (RuntimeException error) {
          detail = error.getClass().getSimpleName();
        } catch (LinkageError error) {
          detail = error.getClass().getSimpleName();
        }
        if (!"ENABLED".equals(state)) {
          adapter = null;
          m.unsupported.incrementAndGet();
          if (c.unsupportedPolicy == PropagationOptions.UnsupportedPolicy.FAIL_STARTUP)
            throw new IllegalStateException(
                "Context channel unsupported: " + e.getKey() + " / " + detail);
        }
      }
      channels.put(
          e.getKey(), new ActiveChannel(c, adapter, new Status(state, version, detail, m)));
    }
  }
  /** 查询固定通道状态；未知名称返回 null，避免将未知配置误判为开启。 */
  public Status status(String channel) {
    ActiveChannel c = channels.get(channel);
    return c == null ? null : c.status;
  }
  /** 返回通道名称快照，便于注册监控；不接受请求驱动的动态通道。 */
  public Set<String> channelIds() {
    return Collections.unmodifiableSet(channels.keySet());
  }
  /** 在发送前调用；仅写专用附件，失败计数并返回 false，调用者继续原有业务调用。 */
  public boolean inject(String channel, Object carrier) {
    ActiveChannel c = channels.get(channel);
    if (c == null) {
      unconfigured.skipped.incrementAndGet();
      return false;
    }
    if (c.adapter == null || !c.options.inject) {
      c.status.metrics.skipped.incrementAndGet();
      return false;
    }
    try {
      Map<String, String> values = new LinkedHashMap<String, String>();
      CorrelationContext context = CorrelationScope.current();
      if (context == null) {
        c.status.metrics.missing.incrementAndGet();
        c.adapter.write(carrier, values);
        return false;
      }
      if (!allowed(c, context)) {
        c.status.metrics.failed.incrementAndGet();
        c.adapter.write(carrier, values);
        return false;
      }
      ContextCarrier.inject(values);
      c.adapter.write(carrier, values);
      c.status.metrics.injected.incrementAndGet();
      return true;
    } catch (RuntimeException error) {
      c.status.metrics.failed.incrementAndGet();
    } catch (LinkageError error) {
      c.status.metrics.failed.incrementAndGet();
    }
    // 写入可能只完成一半，尽力清理两个专用键，避免继续传递上一条消息的上下文。
    try {
      c.adapter.write(carrier, Collections.<String, String>emptyMap());
    } catch (RuntimeException ignored) {
    } catch (LinkageError ignored) {
    }
    return false;
  }
  /** 入站后、业务调用前恢复上下文；缺失/禁用/失败均临时清空，必须在同线程 finally 中关闭作用域。 */
  public CorrelationScope restore(String channel, Object carrier) {
    ActiveChannel c = channels.get(channel);
    if (c == null) {
      unconfigured.skipped.incrementAndGet();
      return CorrelationScope.bind(null);
    }
    if (c.adapter == null || !c.options.extract) {
      c.status.metrics.skipped.incrementAndGet();
      return CorrelationScope.bind(null);
    }
    try {
      Map<String, String> values = c.adapter.read(carrier);
      if (values == null) throw new IllegalArgumentException("Missing carrier map");
      String scene = values.get(ContextCarrier.SCENE), key = values.get(ContextCarrier.KEY);
      if (scene == null && key == null) {
        c.status.metrics.missing.incrementAndGet();
        return CorrelationScope.bind(null);
      }
      if (scene == null || key == null) throw new IllegalArgumentException("Incomplete context");
      CorrelationContext context = new CorrelationContext(scene, key);
      if (!allowed(c, context)) throw new IllegalArgumentException("Context not allowed");
      c.status.metrics.restored.incrementAndGet();
      return CorrelationScope.bind(context);
    } catch (RuntimeException error) {
      c.status.metrics.failed.incrementAndGet();
    } catch (LinkageError error) {
      c.status.metrics.failed.incrementAndGet();
    }
    return CorrelationScope.bind(null);
  }
  /** 限制专用附件大小并校验场景白名单；附件从不用于鉴权。 */
  private boolean allowed(ActiveChannel c, CorrelationContext context) {
    return context.sceneId.length() <= 128
        && context.reconcileKey.length() <= 512
        && c.options.scenes.contains(context.sceneId);
  }
  /** 显式 Map 适配器，用于业务过滤器已能取得自有附件的场景。 */
  private static final class ExplicitAdapter implements ContextTransportAdapter {
    /** 内部标识，不参与外部注册。 */
    public String id() {
      return "explicit-map";
    }
    /** Map 读写由 SDK 实现，真正网络传递仍由集成过滤器负责。 */
    public Capability probe() {
      return new Capability("map", true, true, "Explicit Map carrier");
    }
    /** 仅提取两个字符串附件，其他业务属性不会序列化。 */
    public Map<String, String> read(Object carrier) {
      Map<?, ?> source = (Map<?, ?>) carrier;
      Map<String, String> values = new LinkedHashMap<String, String>();
      values.put(ContextCarrier.SCENE, (String) source.get(ContextCarrier.SCENE));
      values.put(ContextCarrier.KEY, (String) source.get(ContextCarrier.KEY));
      return values;
    }
    /** 替换两个保留键；不可变 Map 的异常由外层隔离并记录。 */
    @SuppressWarnings("unchecked")
    public void write(Object carrier, Map<String, String> context) {
      Map<String, String> target = (Map<String, String>) carrier;
      target.remove(ContextCarrier.SCENE);
      target.remove(ContextCarrier.KEY);
      target.putAll(context);
    }
  }
}
