package io.reconcile.source.mapping;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.reconcile.api.model.Models.*;
import io.reconcile.api.support.Json;
import io.reconcile.api.transport.EvidenceTransport;
import io.reconcile.sdk.capture.Collector;
import io.reconcile.sdk.key.RuleKeyResolver;
import io.reconcile.source.config.SourceOptions;
import java.nio.*;
import java.nio.charset.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;

/** 将外部消息转为标准证据并等待平台持久确认；不经过 SDK 异步队列，不建本地消息表。 */
public final class SourceProcessor {
  /** 接收确认包括主动忽略；失败一律要求源重投，不伪装为业务结果异常。 */
  public enum Result {
    ACK,
    SKIP,
    RETRY
  }
  /** 本实例固定源与场景配置，复制后避免外部修改造成重投内容漂移。 */
  private final SourceOptions options;
  /** 仅复用 prepare 的快照、关联和采样能力，没有异步投递器。 */
  private final Collector collector;
  /** 必须返回平台 ACCEPTED/DUPLICATE；只有 Broker 接收的通道不满足消费确认要求。 */
  private final EvidenceTransport transport;
  /** 平台已确认事件数量，包括幂等重复；不包含跳过。 */
  public final AtomicLong acknowledged = new AtomicLong();
  /** 不属于源白名单、未采样或墓碑消息数量。 */
  public final AtomicLong skipped = new AtomicLong();
  /** 格式错误、缺失字段或持久接收失败次数；正文不进入日志与指标。 */
  public final AtomicLong retries = new AtomicLong();

  /** 固定源配置和通道；错误配置在启动消费前暴露。 */
  public SourceProcessor(SourceOptions source, EvidenceTransport transport) {
    if (source == null || transport == null)
      throw new IllegalArgumentException("Source and transport required");
    options = Json.copy(source, SourceOptions.class);
    options.validate();
    options.binding.observedAtPath = "/context/observedAt";
    collector =
        new Collector(Collections.singletonList(options.binding), new RuleKeyResolver(), null);
    this.transport = transport;
  }

  /** 一条源记录的完整处理；ACK 仅在真实平台确认后返回，失败交给 Broker 有界重投。 */
  public Result process(byte[] body) {
    EvidenceEvent event;
    try {
      event = prepare(body);
    } catch (Exception error) {
      return retry(Failure.MAPPING);
    }
    if (event == null) {
      skipped.incrementAndGet();
      return Result.SKIP;
    }
    try {
      Receipt receipt = transport.send(event);
      if (receipt == null
          || receipt.id == null
          || receipt.id.isEmpty()
          || !("ACCEPTED".equals(receipt.status) || "DUPLICATE".equals(receipt.status)))
        return retry(Failure.RECEIPT);
      acknowledged.incrementAndGet();
      return Result.ACK;
    } catch (io.reconcile.api.exception.ProtocolException error) {
      if (error.status == 401 || error.status == 403) return retry(Failure.AUTHORIZATION);
      if (error.status == 409) return retry(Failure.CONFLICT);
      return retry(Failure.PLATFORM_REJECTED);
    } catch (Exception error) {
      if (error instanceof InterruptedException) Thread.currentThread().interrupt();
      return retry(Failure.TRANSPORT);
    }
  }

  /** 失败仅按固定原因聚合，不把事件标识、凭据或原文写入指标。 */
  public enum Failure {
    /** 源报文格式、字段、位点或快照不满足约束。 */
    MAPPING,
    /** 平台身份或数据侧授权失败。 */
    AUTHORIZATION,
    /** 同事件内容冲突或同实例单侧事实冲突。 */
    CONFLICT,
    /** 平台明确拒绝其他不合法协议请求。 */
    PLATFORM_REJECTED,
    /** 网络失败、限时中断或其他通道异常。 */
    TRANSPORT,
    /** 通道未给出合法的持久化确认。 */
    RECEIPT
  }

  /** 有界枚举计数器，与线程安全原子总数配合使用。 */
  private final java.util.concurrent.ConcurrentMap<Failure, AtomicLong> failures =
      new java.util.concurrent.ConcurrentHashMap<Failure, AtomicLong>();

  /** 供宿主 Prometheus/SkyWalking 埋点读取独立快照；不能据此获取业务正文。 */
  public Map<Failure, Long> failureCounts() {
    Map<Failure, Long> result = new EnumMap<Failure, Long>(Failure.class);
    for (Failure kind : Failure.values()) {
      AtomicLong counter = failures.get(kind);
      result.put(kind, counter == null ? 0L : counter.get());
    }
    return Collections.unmodifiableMap(result);
  }

  /** 累加错误原因与总数后返回 RETRY，交给源队列维护重投与死信。 */
  private Result retry(Failure kind) {
    AtomicLong fresh = new AtomicLong();
    AtomicLong counter = failures.putIfAbsent(kind, fresh);
    (counter == null ? fresh : counter).incrementAndGet();
    retries.incrementAndGet();
    return Result.RETRY;
  }

  /** 解码、源过滤和标准化；仅供本处理器使用，绝不以当前时间补齐缺失源时间。 */
  private EvidenceEvent prepare(byte[] body) throws Exception {
    if (body == null) {
      if (options.format == SourceOptions.Format.DEBEZIUM_MYSQL) return null;
      throw new IllegalArgumentException("Message body required");
    }
    Json.require(body.length <= options.maxMessageBytes, "Message exceeds limit");
    String text =
        StandardCharsets.UTF_8
            .newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(body))
            .toString();
    JsonNode raw = Json.read(text, JsonNode.class);
    if (raw.isNull() && options.format == SourceOptions.Format.DEBEZIUM_MYSQL) return null;
    Json.require(raw.isObject(), "Object message required");
    JsonNode record = raw,
        before = Json.tree(null),
        after = Json.tree(null),
        source = Json.tree(Collections.emptyMap());
    String operation = "message";
    Object identity;
    long observedAt;
    if (options.format == SourceOptions.Format.DEBEZIUM_MYSQL) {
      JsonNode envelope = raw.has("schema") && raw.has("payload") ? raw.get("payload") : raw;
      Json.require(envelope != null && envelope.isObject(), "CDC envelope required");
      source = envelope.path("source");
      Json.require(
          source.isObject() && source.path("db").isTextual() && source.path("table").isTextual(),
          "CDC source required");
      if (!options.database.equals(source.path("db").asText())
          || !options.table.equals(source.path("table").asText())) return null;
      operation = envelope.path("op").asText();
      Json.require(
          Arrays.asList("c", "u", "d", "r").contains(operation), "Unsupported CDC operation");
      if (!options.operations.contains(operation)) return null;
      before = envelope.path("before");
      after = envelope.path("after");
      record = "d".equals(operation) ? before : after;
      Json.require(record.isObject(), "CDC row image required");
      observedAt = positiveLong(source.path("ts_ms"));
      if (options.eventIdPath != null) identity = scalar(raw.at(options.eventIdPath));
      else {
        String file = scalar(source.path("file"));
        long pos = nonnegativeLong(source.path("pos")), row = nonnegativeLong(source.path("row"));
        identity = Arrays.asList(options.database, options.table, file, pos, row, operation);
      }
    } else {
      identity = scalar(raw.at(options.eventIdPath));
      observedAt = positiveLong(raw.at(options.timestampPath));
    }
    ObjectNode normalized = Json.tree(Collections.emptyMap()).deepCopy();
    normalized.set("body", raw);
    normalized.set("record", record);
    normalized.set("before", before.isMissingNode() ? Json.tree(null) : before);
    normalized.set("after", after.isMissingNode() ? Json.tree(null) : after);
    normalized.set("source", source);
    normalized.put("operation", operation);
    Map<String, Object> context = new LinkedHashMap<String, Object>();
    context.put("sourceNamespace", options.sourceNamespace);
    context.put("operation", operation);
    context.put("observedAt", observedAt);
    String eventId =
        Json.digest(
            Arrays.asList(
                options.sourceNamespace,
                options.binding.tenantId,
                options.binding.appId,
                options.binding.sceneId,
                options.binding.planId,
                options.binding.runId,
                options.binding.side,
                options.binding.stage,
                identity));
    return collector.prepare(
        options.binding.bindingId, new Object[] {normalized}, record, context, null, eventId);
  }

  /** 源事件 ID 只接受非空文本或整数，避免小数精度导致事件冲突。 */
  private static String scalar(JsonNode node) {
    Json.require(
        (node.isTextual() || node.isIntegralNumber()) && !node.asText().isEmpty(),
        "Stable source identity required");
    return node.asText();
  }
  /** 保留原始毫秒时间，不能把缺失时间替换成采集器启动或重试时间。 */
  private static long positiveLong(JsonNode node) {
    long v = nonnegativeLong(node);
    Json.require(v > 0, "Positive source time required");
    return v;
  }
  /** 位点和行号允许零，拒绝浮点及溢出数字。 */
  private static long nonnegativeLong(JsonNode node) {
    Json.require(
        node.isIntegralNumber() && node.canConvertToLong() && node.longValue() >= 0,
        "Integral source position/time required");
    return node.longValue();
  }
}
