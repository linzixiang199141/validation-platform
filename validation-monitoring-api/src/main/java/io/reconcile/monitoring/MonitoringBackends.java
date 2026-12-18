package io.reconcile.monitoring;

import io.micrometer.core.instrument.composite.CompositeMeterRegistry;
import io.reconcile.monitoring.spi.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** 普通 Java、Spring MVC 和 Boot 共用的后端选择器；不使用全局 Metrics 注册表。 */
public final class MonitoringBackends {
  /** 工具类无需实例。 */
  private MonitoringBackends() {}
  /** 从部署类路径发现工厂；工厂构造不能启动网络连接或 Agent。 */
  public static MonitoringBackend open(Collection<String> types) {
    return open(types, Collections.emptyMap());
  }
  /** 带后端独立配置的 SPI 入口；参数只交给被选中的后端，不读取全局环境变量。 */
  public static MonitoringBackend open(
      Collection<String> types, Map<String, Map<String, String>> options) {
    List<MonitoringBackendFactory> factories = new ArrayList<>();
    ServiceLoader.load(MonitoringBackendFactory.class).forEach(factories::add);
    return open(types, factories, options);
  }
  /** 显式工厂入口，支持普通 Spring Bean 装配与嵌入测试；所有后端创建成功才对外暴露。 */
  public static MonitoringBackend open(
      Collection<String> types, Collection<MonitoringBackendFactory> factories) {
    return open(types, factories, Collections.emptyMap());
  }
  /** 普通 Spring 与测试可显式提供工厂及配置，初始化失败统一回收已启动资源。 */
  public static MonitoringBackend open(
      Collection<String> types,
      Collection<MonitoringBackendFactory> factories,
      Map<String, Map<String, String>> options) {
    Objects.requireNonNull(options, "options");
    if (types == null || types.isEmpty())
      throw new IllegalArgumentException("At least one monitoring backend required");
    Map<String, MonitoringBackendFactory> available = new LinkedHashMap<>();
    for (MonitoringBackendFactory factory : factories) {
      String type = normalize(factory.type());
      if (available.put(type, factory) != null)
        throw new IllegalArgumentException("Duplicate monitoring backend: " + type);
    }
    LinkedHashSet<String> selected = new LinkedHashSet<>();
    for (String type : types) selected.add(normalize(type));
    for (String type : selected)
      if (!available.containsKey(type))
        throw new IllegalStateException(
            "Monitoring backend " + type + " is not installed; add its adapter module");
    List<MonitoringBackend> owned = new ArrayList<>();
    CompositeMeterRegistry composite = new CompositeMeterRegistry();
    try {
      for (String type : selected) {
        MonitoringBackend backend =
            Objects.requireNonNull(
                available.get(type).create(options.getOrDefault(type, Collections.emptyMap())),
                "backend");
        owned.add(backend);
        composite.add(Objects.requireNonNull(backend.registry(), "registry"));
      }
      return new CombinedBackend(composite, owned);
    } catch (RuntimeException | LinkageError failure) {
      cleanup(composite, owned);
      throw failure;
    }
  }
  /** 固定规范化配置，空值和任意符号立即拒绝。 */
  private static String normalize(String value) {
    if (value == null || !value.trim().matches("[A-Za-z][A-Za-z0-9_]*"))
      throw new IllegalArgumentException("Invalid monitoring backend type");
    return value.trim().toUpperCase(Locale.ROOT);
  }
  /** 初始化失败或关闭时逆序释放，单个适配器关闭失败不阻止其他资源清理。 */
  private static void cleanup(CompositeMeterRegistry registry, List<MonitoringBackend> owned) {
    for (int i = owned.size() - 1; i >= 0; i--) {
      MonitoringBackend backend = owned.get(i);
      try {
        registry.remove(backend.registry());
      } catch (RuntimeException ignored) {
      }
      try {
        backend.close();
      } catch (RuntimeException ignored) {
      }
    }
    registry.close();
  }
  /** 聚合适配器拥有各后端，平台每次打点通过 CompositeMeterRegistry 分发。 */
  private static final class CombinedBackend implements MonitoringBackend {
    /** 通用复合注册表。 */
    private final CompositeMeterRegistry registry;
    /** 按配置顺序创建的后端列表。 */
    private final List<MonitoringBackend> owned;
    /** 防止重复销毁。 */
    private final AtomicBoolean closed = new AtomicBoolean();
    /** 保存只读副本，不允许运行期间修改后端选择。 */
    private CombinedBackend(CompositeMeterRegistry registry, List<MonitoringBackend> owned) {
      this.registry = registry;
      this.owned = new ArrayList<>(owned);
    }
    /** 返回所有后端共用的写入门面。 */
    public CompositeMeterRegistry registry() {
      return registry;
    }
    /** 只有实际选择提供抓取能力的后端才开放入口。 */
    public boolean supportsPrometheus() {
      return owned.stream().anyMatch(MonitoringBackend::supportsPrometheus);
    }
    /** 只抓取 Prometheus 后端，不将推送后端数据拼接进拉取结果。 */
    public String scrape() {
      return owned.stream()
          .filter(MonitoringBackend::supportsPrometheus)
          .findFirst()
          .map(MonitoringBackend::scrape)
          .orElse("");
    }
    /** 应用关闭时回收拥有的适配器，不影响其他应用注册表。 */
    public void close() {
      if (closed.compareAndSet(false, true)) cleanup(registry, owned);
    }
  }
}
