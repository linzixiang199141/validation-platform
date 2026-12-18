package io.reconcile.api.http;

import io.reconcile.api.exception.ProtocolException;
import io.reconcile.api.support.Json;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;

/** 有界超时、禁止重定向的 HTTP JSON 客户端，用于本地演示和 HTTP 接入。 */
public final class HttpJsonClient {
  /** HTTP 服务根地址，由部署配置提供，禁止从上报数据直接选择。 */
  private final String base;
  /** 当前服务调用的认证令牌，不写日志或配置样例中的生产凭据。 */
  private final String token;

  /** 本次调用或执行超时，单位毫秒；客户端必须设置有限连接和读取超时。 */
  private final int timeoutMs;

  /** 构造HttpJsonClient，固定所需依赖和运行参数；有界超时、禁止重定向的 HTTP JSON 客户端，用于本地演示和 HTTP 接入。 */
  public HttpJsonClient(String base, String token, int timeoutMs) {
    this.base = base.replaceAll("/$", "");
    this.token = token;
    this.timeoutMs = timeoutMs;
  }

  /** 带认证和连接/读取超时发送 JSON，禁止重定向且限制响应大小。 */
  public <T> T post(String path, Object value, Class<T> type) throws IOException {
    HttpURLConnection c = (HttpURLConnection) new URL(base + path).openConnection();
    c.setInstanceFollowRedirects(false);
    c.setRequestMethod("POST");
    c.setConnectTimeout(Math.min(timeoutMs, 5000));
    c.setReadTimeout(timeoutMs);
    c.setDoOutput(true);
    c.setRequestProperty("Authorization", "Bearer " + token);
    c.setRequestProperty("Content-Type", "application/json; charset=utf-8");
    byte[] bytes = Json.write(value).getBytes(StandardCharsets.UTF_8);
    c.setFixedLengthStreamingMode(bytes.length);
    try {
      try (OutputStream out = c.getOutputStream()) {
        out.write(bytes);
      }
      int status = c.getResponseCode();
      if (status >= 400) {
        if (status < 500) throw new ProtocolException(status, "RPC rejected status=" + status);
        throw new IOException("RPC unavailable status=" + status);
      }
      if (status != 200) throw new IOException("Unexpected RPC status=" + status);
      try (InputStream in = c.getInputStream()) {
        return Json.read(readLimited(in, 2 * 1024 * 1024), type);
      }
    } finally {
      c.disconnect();
    }
  }

  /** 有界读取 HTTP 内容，超过限制抛出 413，避免无界内存占用。 */
  public static String readLimited(InputStream in, int limit) throws IOException {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    byte[] b = new byte[4096];
    int n;
    while ((n = in.read(b)) != -1) {
      if (out.size() + n > limit) throw new ProtocolException(413, "Payload too large");
      out.write(b, 0, n);
    }
    return new String(out.toByteArray(), StandardCharsets.UTF_8);
  }
}
