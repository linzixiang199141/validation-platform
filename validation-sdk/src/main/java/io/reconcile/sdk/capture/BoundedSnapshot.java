package io.reconcile.sdk.capture;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamWriteConstraints;
import com.fasterxml.jackson.core.exc.StreamConstraintsException;
import com.fasterxml.jackson.databind.*;
import java.io.*;

/** 在序列化期间限制字节和深度，超限整条拒绝；不截断业务数据制造错误的对账结果。 */
final class BoundedSnapshot {
  /** 每个 SDK 实例使用固定限额的线程安全编解码器，不修改全局 Jackson 配置。 */
  private final ObjectMapper mapper;
  /** 序列化输出最大字节数。 */
  private final int maxBytes;

  /** 根据已校验配置创建快照器，不缓存业务对象。 */
  BoundedSnapshot(DeliveryOptions options) {
    maxBytes = options.maxSnapshotBytes;
    mapper =
        new ObjectMapper(
                JsonFactory.builder()
                    .streamWriteConstraints(
                        StreamWriteConstraints.builder()
                            .maxNestingDepth(options.maxSnapshotDepth)
                            .build())
                    .build())
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);
  }

  /** 固定协议对象或原始采集根；超限和 getter 异常交给采集边界计数。 */
  <T> T copy(Object value, Class<T> type) {
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    try {
      mapper.writeValue(
          new OutputStream() {
            /** 逐字节写入前检查容量。 */
            @Override
            public void write(int value) throws IOException {
              check(1);
              bytes.write(value);
            }
            /** Jackson 分块输出；写入前检查，缓冲区不会随大报文无限增长。 */
            @Override
            public void write(byte[] value, int offset, int length) throws IOException {
              check(length);
              bytes.write(value, offset, length);
            }
            /** 容量不足立即停止，不保留部分快照用于发送。 */
            private void check(int length) throws IOException {
              if (length > maxBytes - bytes.size()) throw new LimitException();
            }
          },
          value);
      return mapper.readValue(bytes.toByteArray(), type);
    } catch (IOException | RuntimeException error) {
      for (Throwable cause = error; cause != null; cause = cause.getCause()) {
        if (cause instanceof LimitException || cause instanceof StreamConstraintsException)
          throw new SnapshotLimitException(error);
      }
      throw new IllegalArgumentException("Cannot create collection snapshot", error);
    }
  }

  /** 输出流的内部容量异常，避免异常包含业务内容。 */
  private static final class LimitException extends IOException {}

  /** 供 SDK 独立统计字节或深度超限，区别于字段缺失等一般采集错误。 */
  static final class SnapshotLimitException extends IllegalArgumentException {
    /** 保留内部原因以便排查，但 SDK 指标和日志不输出业务数据。 */
    SnapshotLimitException(Throwable cause) {
      super("Collection snapshot exceeds limit", cause);
    }
  }
}
