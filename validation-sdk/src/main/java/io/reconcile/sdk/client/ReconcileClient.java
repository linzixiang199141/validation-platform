package io.reconcile.sdk.client;

import io.reconcile.api.transport.EvidenceTransport;
import io.reconcile.sdk.capture.AsyncEvidencePublisher;
import io.reconcile.sdk.capture.CaptureBinding;
import io.reconcile.sdk.capture.Collector;
import io.reconcile.sdk.capture.DeliveryMetrics;
import io.reconcile.sdk.capture.DeliveryOptions;
import io.reconcile.sdk.key.RuleKeyResolver;
import java.util.Collections;
import java.util.List;

/** 业务显式采集门面：复用 AOP 使用的 Collector，不执行规则或创建本地消息表。 Spring 注入时共享现有采集器与指标；独立 Java 应用可通过 create 自动装配。 */
public final class ReconcileClient implements AutoCloseable {
  /** 快照、关联键和采样沿用原实现，不另建一套规则。 */
  private final Collector collector;
  /** 与切面及投递器共用的线程安全计数。 */
  private final DeliveryMetrics metrics;
  /** 独立工厂拥有的投递器；Spring 构造时为 null，由容器统一管理。 */
  private final AsyncEvidencePublisher ownedPublisher;

  /** Spring/XML 使用此构造方法，包装已有 Bean，不重复创建线程池或关闭容器资源。 */
  public ReconcileClient(Collector collector, DeliveryMetrics metrics) {
    this(collector, metrics, null);
  }

  /** 统一保存已经装配的组件并验证必要依赖。 */
  private ReconcileClient(
      Collector collector, DeliveryMetrics metrics, AsyncEvidencePublisher owned) {
    if (collector == null || metrics == null)
      throw new IllegalArgumentException("Collector and metrics required");
    this.collector = collector;
    this.metrics = metrics;
    this.ownedPublisher = owned;
  }

  /** 非 Spring 环境的一次装配入口；绑定来自平台配置，通道由宿主选择和管理。 创建失败回收本工厂投递线程；close 只关闭本客户端创建的投递器，不关闭外部通道。 */
  public static ReconcileClient create(
      List<CaptureBinding> bindings, EvidenceTransport transport, DeliveryOptions options) {
    if (bindings == null || bindings.isEmpty())
      throw new IllegalArgumentException("Bindings required");
    DeliveryMetrics metrics = new DeliveryMetrics();
    AsyncEvidencePublisher publisher = new AsyncEvidencePublisher(transport, options, metrics);
    try {
      return new ReconcileClient(
          new Collector(bindings, new RuleKeyResolver(), publisher), metrics, publisher);
    } catch (RuntimeException error) {
      publisher.close();
      throw error;
    }
  }

  /** 最小采集调用，未提供的上下文使用空对象；配置应只引用实际提供的字段。 */
  public boolean capture(String binding, Object[] args, Object result) {
    return capture(binding, args, result, Collections.emptyMap());
  }

  /** 采集业务结果和计算当时的依据；ASYNC true 表示内存接收、本地持久接收或未采样，非比对通过。 */
  public boolean capture(String binding, Object[] args, Object result, Object context) {
    return capture(binding, args, result, context, null, null);
  }

  /** 高级采集入口：可传原始业务异常及稳定事件标识，业务自身异常仍由业务方处理。 */
  public boolean capture(
      String binding,
      Object[] args,
      Object result,
      Object context,
      Throwable error,
      String eventId) {
    return collector.capture(binding, args, result, context, error, eventId);
  }

  /** 公共组件投影结果，仅包含该采集点需要的 JSON 值；不要放连接、会话或整个服务对象。 */
  public static final class Observation {
    /** 已完成调用的最小入参快照，按平台 args 路径取值。 */
    public final Object[] args;
    /** 实际执行结果，不能使用重新计算的预期值替代。 */
    public final Object result;
    /** 当时的计数、配置等依据，缺省使用空 Map。 */
    public final Object context;
    /** 固定投影对象；capture 内立即制作独立快照。 */
    public Observation(Object[] args, Object result, Object context) {
      this.args = args;
      this.result = result;
      this.context = context;
    }
  }

  /**
   * 公共组件统一包装：operation 只执行一次，业务异常原样向上传递。 project 只提取已有业务值，投影 RuntimeException 只记录采集失败，保持业务返回对象不变。
   * 不隐式认定事务已经提交；COMMITTED 仍在真正 afterCommit 时调用 capture。
   */
  public <T> T observe(
      String binding,
      java.util.concurrent.Callable<T> operation,
      java.util.function.Function<T, Observation> project)
      throws Exception {
    T result = operation.call();
    try {
      Observation observation = project.apply(result);
      capture(binding, observation.args, observation.result, observation.context);
    } catch (RuntimeException failure) {
      collector.recordFailure();
    }
    return result;
  }

  /** 暴露现有计数供宿主监控读取，不包含业务正文或认证信息。 */
  public DeliveryMetrics metrics() {
    return metrics;
  }

  /** 仅独立工厂模式拥有投递器；Spring 模式由原有 Bean 销毁顺序统一排空。 */
  @Override
  public void close() {
    if (ownedPublisher != null) ownedPublisher.close();
  }
}
