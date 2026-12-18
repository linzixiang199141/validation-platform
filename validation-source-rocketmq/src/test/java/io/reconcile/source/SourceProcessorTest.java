package io.reconcile.source;

import static org.junit.Assert.*;

import io.reconcile.api.model.Models.*;
import io.reconcile.api.support.Json;
import io.reconcile.sdk.capture.CaptureBinding;
import io.reconcile.source.config.SourceOptions;
import io.reconcile.source.mapping.SourceProcessor;
import io.reconcile.source.rocketmq.SourceListener;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.apache.rocketmq.client.consumer.listener.ConsumeConcurrentlyStatus;
import org.apache.rocketmq.common.message.MessageExt;
import org.junit.Test;

/** 无外部 Broker 的确定性消费契约：确认、重投、事件稳定性及 CDC 行映射。 */
public class SourceProcessorTest {
  private SourceOptions options(boolean cdc) {
    SourceOptions o = new SourceOptions();
    o.sourceNamespace = "limit-source";
    o.topic = "limit-events";
    o.consumerGroup = "reconcile-limit-source";
    o.binding = new CaptureBinding();
    o.binding.bindingId = "limit";
    o.binding.appId = "trade-source";
    o.binding.sceneId = "LIMIT_CHECK";
    o.binding.planId = "plan";
    o.binding.side = "CANDIDATE";
    o.binding.correlationMode = CaptureBinding.CorrelationMode.RULE;
    o.binding.keyPaths.put("operation", "/args/0/record/requestId");
    if (cdc) {
      o.format = SourceOptions.Format.DEBEZIUM_MYSQL;
      o.database = "trade";
      o.table = "limit_decision";
      o.binding.stage = "COMMITTED";
    } else {
      o.eventIdPath = "/id";
      o.timestampPath = "/time";
    }
    return o;
  }

  private byte[] bytes(String s) {
    return s.getBytes(StandardCharsets.UTF_8);
  }

  private String message =
      "{\"id\":\"event-1\",\"time\":123,\"requestId\":\"req-1\",\"pass\":true}";

  private String cdc(String op) {
    return "{\"op\":\""
        + op
        + "\",\"before\":{\"requestId\":\"req-1\",\"pass\":false},\"after\":{\"requestId\":\"req-1\",\"pass\":true},\"source\":{\"db\":\"trade\",\"table\":\"limit_decision\",\"file\":\"bin.001\",\"pos\":12,\"row\":0,\"ts_ms\":123}}";
  }

  @Test
  public void repeatedSourceEventHasIdenticalPlatformBodyAndSnapshot() {
    List<EvidenceEvent> sent = new ArrayList<>();
    SourceOptions o = options(false);
    SourceProcessor p =
        new SourceProcessor(
            o,
            e -> {
              sent.add(e);
              return new Receipt("case", "ACCEPTED");
            });
    o.binding.planId = "changed-outside";
    assertEquals(SourceProcessor.Result.ACK, p.process(bytes(message)));
    assertEquals(SourceProcessor.Result.ACK, p.process(bytes(message)));
    assertEquals(Json.write(sent.get(0)), Json.write(sent.get(1)));
    assertEquals(123, sent.get(0).observedAt);
    assertEquals("plan", sent.get(0).planId);
  }

  @Test
  public void onlyPlatformDurableReceiptCanAcknowledge() {
    for (String status : Arrays.asList("BROKER_ACCEPTED", "WAIT", "PASS")) {
      SourceProcessor p = new SourceProcessor(options(false), e -> new Receipt("case", status));
      assertEquals(SourceProcessor.Result.RETRY, p.process(bytes(message)));
    }
    SourceProcessor p =
        new SourceProcessor(
            options(false),
            e -> {
              throw new java.io.IOException();
            });
    assertEquals(SourceProcessor.Result.RETRY, p.process(bytes(message)));
    assertEquals(1, p.retries.get());
    assertEquals(
        SourceProcessor.Result.ACK,
        new SourceProcessor(options(false), e -> new Receipt("case", "DUPLICATE"))
            .process(bytes(message)));
  }

  @Test
  public void malformedIdentityTimeAndOversizeNeverAcknowledge() {
    SourceOptions o = options(false);
    o.maxMessageBytes = 200;
    SourceProcessor p =
        new SourceProcessor(
            o,
            e -> {
              fail("must not send");
              return null;
            });
    for (byte[] b :
        Arrays.asList(
            bytes("{}"),
            bytes(message.replace("123", "0")),
            bytes(message.replace("123", "1.2")),
            new byte[201],
            new byte[] {(byte) 0xff},
            bytes("{bad"))) assertEquals(SourceProcessor.Result.RETRY, p.process(b));
    assertEquals(SourceProcessor.Result.RETRY, p.process(null));
  }

  @Test
  public void cdcAfterBeforeAndPositionId() {
    List<EvidenceEvent> sent = new ArrayList<>();
    SourceOptions o = options(true);
    o.operations.add("d");
    SourceProcessor p =
        new SourceProcessor(
            o,
            e -> {
              sent.add(e);
              return new Receipt("case", "ACCEPTED");
            });
    assertEquals(SourceProcessor.Result.ACK, p.process(bytes(cdc("u"))));
    assertEquals(SourceProcessor.Result.ACK, p.process(bytes(cdc("d"))));
    assertTrue(sent.get(0).result.path("pass").asBoolean());
    assertFalse(sent.get(1).result.path("pass").asBoolean());
    assertNotEquals(sent.get(0).eventId, sent.get(1).eventId);
    assertEquals(sent.get(0).matchKey, sent.get(1).matchKey);
    assertEquals("COMMITTED", sent.get(0).stage);
    assertEquals(
        SourceProcessor.Result.SKIP, p.process(bytes(cdc("u").replace("limit_decision", "other"))));
    assertEquals(SourceProcessor.Result.SKIP, p.process(bytes("null")));
    assertEquals(SourceProcessor.Result.SKIP, p.process(null));
    assertEquals(SourceProcessor.Result.SKIP, p.process(bytes(cdc("r"))));
  }

  @Test
  public void snapshotRequiresStableExplicitIdentity() {
    SourceOptions o = options(true);
    o.operations.add("r");
    try {
      new SourceProcessor(o, e -> null);
      fail();
    } catch (IllegalArgumentException expected) {
    }
  }

  @Test
  public void wrappedCdcReplayUsesSourceTimeNotProcessingTime() {
    List<EvidenceEvent> sent = new ArrayList<>();
    SourceProcessor p =
        new SourceProcessor(
            options(true),
            e -> {
              sent.add(e);
              return new Receipt("case", "ACCEPTED");
            });
    assertEquals(
        SourceProcessor.Result.ACK,
        p.process(bytes("{\"schema\":{},\"payload\":" + cdc("u") + "}")));
    assertEquals(123, sent.get(0).observedAt);
  }

  @Test
  public void listenerRetriesBatchAndDeduplicationRemainsPlatformResponsibility() {
    SourceProcessor p = new SourceProcessor(options(false), e -> new Receipt("case", "ACCEPTED"));
    SourceListener listener = new SourceListener("limit-events", p);
    MessageExt good = new MessageExt();
    good.setTopic("limit-events");
    good.setBody(bytes(message));
    MessageExt bad = new MessageExt();
    bad.setTopic("limit-events");
    bad.setBody(bytes("{}"));
    assertEquals(
        ConsumeConcurrentlyStatus.RECONSUME_LATER,
        listener.consumeMessage(Arrays.asList(good, bad), null));
    assertEquals(
        ConsumeConcurrentlyStatus.CONSUME_SUCCESS,
        listener.consumeMessage(Collections.singletonList(good), null));
  }

  @Test
  public void samplingSkipDoesNotSendAndMissingCdcSourceDoesNotSilentlyDrop() {
    SourceOptions o = options(false);
    o.binding.sampleRate = 0;
    SourceProcessor p =
        new SourceProcessor(
            o,
            e -> {
              fail();
              return null;
            });
    assertEquals(SourceProcessor.Result.SKIP, p.process(bytes(message)));
    assertEquals(
        SourceProcessor.Result.RETRY,
        new SourceProcessor(options(true), e -> null).process(bytes("{\"op\":\"u\"}")));
  }
  /** 明确区分无法投影和远端身份/内容拒绝，监控不得只看到一个失败总数。 */
  @Test
  public void failuresHaveBoundedReasons() {
    SourceProcessor mapping = new SourceProcessor(options(false), e -> null);
    mapping.process(bytes("{}"));
    assertEquals(Long.valueOf(1), mapping.failureCounts().get(SourceProcessor.Failure.MAPPING));
    SourceProcessor auth =
        new SourceProcessor(
            options(false),
            e -> {
              throw new io.reconcile.api.exception.ProtocolException(403, "denied");
            });
    assertEquals(SourceProcessor.Result.RETRY, auth.process(bytes(message)));
    assertEquals(Long.valueOf(1), auth.failureCounts().get(SourceProcessor.Failure.AUTHORIZATION));
    SourceProcessor conflict =
        new SourceProcessor(
            options(false),
            e -> {
              throw new io.reconcile.api.exception.ProtocolException(409, "conflict");
            });
    conflict.process(bytes(message));
    assertEquals(Long.valueOf(1), conflict.failureCounts().get(SourceProcessor.Failure.CONFLICT));
  }
}
