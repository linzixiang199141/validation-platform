package io.reconcile.discovery;

import com.fasterxml.jackson.databind.*;
import io.reconcile.api.support.Json;
import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** 注册中心 HTTP API 的有限超时与有界响应客户端；凭据不进入异常或日志。 */
public final class RegistryHttp {
  /** 经过校验的注册中心 HTTP 基础地址。 */
  private final String base;
  /** 单次网络调用的超时上限，单位毫秒。 */
  private final int timeout;
  /** 部署提供的认证请求头；禁止记录日志或复制到注册元数据。 */
  private final Map<String, String> headers;
  /** 基础地址允许受信部署配置的路径，拒绝 URL 用户信息和自动跳转。 */
  public RegistryHttp(DiscoveryOptions o, Map<String, String> headers) {
    URI u = URI.create(o.getServerAddress());
    if (!Arrays.asList("http", "https").contains(u.getScheme())
        || u.getHost() == null
        || u.getUserInfo() != null
        || u.getQuery() != null
        || u.getFragment() != null)
      throw new IllegalArgumentException(
          "Registry requires http(s) endpoint without userinfo/query");
    base = o.getServerAddress().replaceAll("/$", "");
    timeout = o.getTimeoutMs();
    this.headers = new LinkedHashMap<>(headers);
  }
  /** 发送一次请求；返回 JSON 或 null，404 由调用方明确允许。 */
  public JsonNode request(String method, String path, Object body, boolean allow404)
      throws IOException {
    HttpURLConnection c = (HttpURLConnection) new URL(base + path).openConnection();
    c.setRequestMethod(method);
    c.setConnectTimeout(timeout);
    c.setReadTimeout(timeout);
    c.setInstanceFollowRedirects(false);
    c.setRequestProperty("Accept", "application/json");
    for (Map.Entry<String, String> h : headers.entrySet())
      c.setRequestProperty(h.getKey(), h.getValue());
    try {
      if (body != null) {
        byte[] bytes = Json.write(body).getBytes(StandardCharsets.UTF_8);
        c.setDoOutput(true);
        c.setRequestProperty("Content-Type", "application/json");
        c.setFixedLengthStreamingMode(bytes.length);
        try (OutputStream out = c.getOutputStream()) {
          out.write(bytes);
        }
      }
      int status = c.getResponseCode();
      if (status == 404 && allow404) return null;
      if (status < 200 || status >= 300) throw new IOException("Registry HTTP status=" + status);
      try (InputStream in = c.getInputStream()) {
        String data = io.reconcile.api.http.HttpJsonClient.readLimited(in, 4 * 1024 * 1024);
        JsonNode node = data.trim().isEmpty() ? null : Json.read(data, JsonNode.class);
        if (node != null && node.isObject() && node.hasNonNull("error"))
          throw new IOException("Registry returned API error");
        return node;
      }
    } finally {
      c.disconnect();
    }
  }
  /** URL 查询参数编码。 */
  public static String encode(String value) {
    try {
      return URLEncoder.encode(value, "UTF-8");
    } catch (Exception e) {
      throw new IllegalArgumentException("Invalid registry parameter");
    }
  }
  /** 从注册中心 JSON 恢复并验证单实例；不接受任意类型反序列化。 */
  public static ServiceInstance instance(String value) throws IOException {
    ServiceInstance i = Json.read(value, ServiceInstance.class);
    i.validate();
    return i;
  }
  /** 构建小型 JSON 字典。 */
  public static Map<String, Object> map(Object... args) {
    Map<String, Object> m = new LinkedHashMap<>();
    for (int i = 0; i < args.length; i += 2) m.put((String) args[i], args[i + 1]);
    return m;
  }
}
