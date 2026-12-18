package io.reconcile.api.transport;

import io.reconcile.api.model.Models.*;
import io.reconcile.api.support.Json;
import java.util.*;

/** HTTP 小批量上报协议；逐条独立事务，遇到首条失败后停止，不能以 HTTP 200 代替逐条确认。 */
public final class EvidenceBatch {
  /** 单请求条数硬上限，防止占用请求线程过久。 */
  public static final int MAX_RECORDS = 256;
  /** 包含外层 JSON 的请求大小上限，与 HTTP 认证过滤器一致。 */
  public static final int MAX_BYTES = 2 * 1024 * 1024;
  /** 工具类不允许实例化。 */
  private EvidenceBatch() {}
  /** 原事件顺序列表，eventId/observedAt 不因重试而重新生成。 */
  public static final class Request {
    /** 至少一条，最多 256 条；整个请求不超过 2 MiB。 */
    public List<EvidenceEvent> events = new ArrayList<>();
  }
  /** 必须包含与请求等长且顺序对应的回执，重复 eventId 通过 index 区分。 */
  public static final class Response {
    /** 含成功、首条失败以及后续未尝试的全部条目。 */
    public List<Item> items = new ArrayList<>();
  }
  /** 单条回执；不携带业务正文或内部异常消息。 */
  public static final class Item {
    /** 原请求下标，从 0 开始；用于检测缺失、重复或错序回执。 */
    public Integer index;
    /** 对应原事件标识，不能使用服务端 caseId 替代。 */
    public String eventId;
    /** 成功时返回 ACCEPTED/DUPLICATE；失败及未尝试时为 null。 */
    public Receipt receipt;
    /** 0=成功，4xx/5xx=当前条失败，424=前一条失败导致未尝试。 */
    public Integer errorCode;
    /** 网络/限流/服务故障或未尝试可重试；永久错误仍保留文件等待人工处理。 */
    public boolean retryable;
  }
  /** 发出请求前检查数量、空条目和 JSON 体积；逐事件业务校验由原接收服务负责。 */
  public static void validate(Request request) {
    Json.require(
        request != null
            && request.events != null
            && !request.events.isEmpty()
            && request.events.size() <= MAX_RECORDS
            && !request.events.contains(null),
        "Invalid evidence batch");
    Json.require(
        Json.write(request).getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= MAX_BYTES,
        "Evidence batch exceeds 2 MiB");
  }
  /** 先校验整个响应，再返回连续成功条数；无效响应一条都不能确认。 */
  public static int confirmedPrefix(List<EvidenceEvent> events, Response response) {
    Json.require(
        response != null && response.items != null && response.items.size() == events.size(),
        "Incomplete batch receipt");
    int count = 0;
    boolean failed = false;
    for (int i = 0; i < events.size(); i++) {
      Item item = response.items.get(i);
      Json.require(
          item != null
              && item.index != null
              && item.errorCode != null
              && item.index == i
              && Objects.equals(events.get(i).eventId, item.eventId),
          "Mismatched batch receipt");
      if (!failed && item.errorCode == 0) {
        Json.require(
            item.receipt != null
                && item.receipt.id != null
                && !item.receipt.id.isEmpty()
                && ("ACCEPTED".equals(item.receipt.status)
                    || "DUPLICATE".equals(item.receipt.status)),
            "Invalid batch success");
        count++;
      } else {
        Json.require(
            item.receipt == null
                && (failed
                    ? item.errorCode == 424
                    : item.errorCode >= 400 && item.errorCode <= 599),
            "Invalid batch failure");
        failed = true;
      }
    }
    return count;
  }
}
