package io.reconcile.server.notification;

import io.reconcile.api.model.NotificationModels.Packet;
import io.reconcile.api.support.Json;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;

/** 固定目标JSON Webhook；只接受HTTPS及本机测试HTTP，禁用重定向以防凭据泄露。 */
public final class WebhookNotificationChannel implements NotificationChannel {
  /** 部署类型。 */
  public String type() {
    return "WEBHOOK";
  }
  /** 校验部署地址，不解析来自业务证据的地址。 */
  public void validate(NotificationProperties.Target t) {
    URI u = URI.create(t.getEndpoint());
    boolean loop =
        "127.0.0.1".equals(u.getHost()) || "[::1]".equals(u.getHost()) || "::1".equals(u.getHost());
    if (u.getHost() == null
        || u.getUserInfo() != null
        || u.getFragment() != null
        || !("https".equals(u.getScheme()) || ("http".equals(u.getScheme()) && loop)))
      throw new IllegalArgumentException(
          "Webhook requires HTTPS or numeric loopback HTTP without userinfo/fragment");
    if (t.getToken() != null && (t.getToken().contains("\n") || t.getToken().contains("\r")))
      throw new IllegalArgumentException("Invalid channel token");
  }
  /** 2xx仅表示渠道接收；读取状态码后立即释放连接，不读取不受限响应正文。 */
  public void send(NotificationProperties.Target t, Packet p) throws Exception {
    HttpURLConnection c = (HttpURLConnection) new URL(t.getEndpoint()).openConnection();
    try {
      c.setConnectTimeout(3000);
      c.setReadTimeout(5000);
      c.setInstanceFollowRedirects(false);
      c.setRequestMethod("POST");
      c.setDoOutput(true);
      c.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
      c.setRequestProperty("Idempotency-Key", p.deliveryId);
      if (t.getToken() != null && !t.getToken().isEmpty())
        c.setRequestProperty("Authorization", "Bearer " + t.getToken());
      byte[] b = Json.write(p).getBytes(StandardCharsets.UTF_8);
      c.setFixedLengthStreamingMode(b.length);
      try (OutputStream out = c.getOutputStream()) {
        out.write(b);
      }
      int code = c.getResponseCode();
      if (code < 200 || code >= 300)
        throw new NotificationDeliveryException(
            NotificationDeliveryException.Code.CHANNEL_HTTP_REJECTED, code);
    } finally {
      c.disconnect();
    }
  }
}
