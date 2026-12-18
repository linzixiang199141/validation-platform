package io.reconcile.monitoring.skywalking;

import io.micrometer.core.instrument.Counter;
import io.reconcile.monitoring.spi.*;
import java.util.concurrent.atomic.AtomicBoolean;
import org.apache.skywalking.apm.meter.micrometer.SkywalkingMeterRegistry;

/** 使用 Apache 官方 Micrometer 适配器，内存指标由 Java Agent 异步上报 OAP。 */
public final class SkyWalkingBackendFactory implements MonitoringBackendFactory {
  /** 官方 Agent Meter 存储为进程级；同一类加载器只允许成功创建一次；Agent 9.3 的指标直到 JVM 退出才清理。 */
  private static final AtomicBoolean ACTIVE = new AtomicBoolean();
  /** 固定插件标识。 */
  public String type() {
    return "SKYWALKING";
  }
  /** 初始化时验证 Meter 插件实际增强成功；没有 Agent 时官方 API 是空实现，必须显式报错。 */
  public MonitoringBackend create() {
    if (!ACTIVE.compareAndSet(false, true))
      throw new IllegalStateException(
          "SKYWALKING backend can only be initialized once per application classloader; restart JVM to replace it");
    SkywalkingMeterRegistry registry = new SkywalkingMeterRegistry();
    try {
      Counter probe = registry.counter("reconcile.monitoring.agent.probe");
      double before = probe.count();
      probe.increment();
      boolean active = probe.count() > before;
      registry.remove(probe);
      if (!active)
        throw new IllegalStateException(
            "SKYWALKING requires a running SkyWalking Java Agent with the toolkit-meter plugin; "
                + "start with -javaagent and configure the OAP address. The uninstrumented toolkit drops metrics.");
      return new Backend(registry);
    } catch (RuntimeException | LinkageError failure) {
      registry.close();
      ACTIVE.set(false);
      throw failure;
    }
  }
  /** 官方注册表的生命周期适配；不创建第二套 OAP 客户端。 */
  private static final class Backend implements MonitoringBackend {
    /** Agent 负责身份、批量发送、TLS 与认证，平台不保存这些密钥。 */
    private final SkywalkingMeterRegistry registry;
    /** 防止重复关闭。 */
    private final AtomicBoolean closed = new AtomicBoolean();
    /** 仅接受已完成 Agent 验证的注册表。 */
    private Backend(SkywalkingMeterRegistry registry) {
      this.registry = registry;
    }
    /** 返回通用埋点写入目标；SkyWalking Timer 单位由官方适配器转换为毫秒。 */
    public SkywalkingMeterRegistry registry() {
      return registry;
    }
    /** 关闭 Micrometer 注册表；Agent 9.3 的进程指标保留到 JVM 退出，不支持容器内热重建。 */
    public void close() {
      if (closed.compareAndSet(false, true)) registry.close();
    }
  }
}
