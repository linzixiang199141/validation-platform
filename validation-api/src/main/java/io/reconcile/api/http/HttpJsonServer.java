package io.reconcile.api.http;

import com.sun.net.httpserver.*;
import io.reconcile.api.exception.ProtocolException;
import io.reconcile.api.support.Json;
import java.io.*;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;

/** 轻量 HTTP 测试/独立运行适配，限制请求体并执行令牌认证。 */
public final class HttpJsonServer implements AutoCloseable {
  /** HTTP JSON 路由处理接口，传入认证主体和已解析请求。 */
  public interface Handler {
    /** 处理已解析 HTTP 请求或差异操作，具体授权由对应服务入口执行。 */
    Object handle(String principal, String path, String body) throws Exception;
  }

  /** 当前 HTTP 服务实例，容器或调用方负责启动和关闭。 */
  private final HttpServer server;
  /** 执行线程数或执行器资源，设置有限容量避免请求无界占用。 */
  private final ExecutorService threads;

  /** 构造HttpJsonServer，固定所需依赖和运行参数；轻量 HTTP 测试/独立运行适配，限制请求体并执行令牌认证。 */
  public HttpJsonServer(String host, int port, Map<String, String> principalTokens, Handler handler)
      throws IOException {
    Map<String, String> tokens = new HashMap<>(principalTokens);
    if (tokens.isEmpty()
        || tokens.values().stream().anyMatch(t -> t == null || t.length() < 16)
        || new HashSet<>(tokens.values()).size() != tokens.size())
      throw new IllegalArgumentException("Distinct tokens of at least 16 characters are required");
    server = HttpServer.create(new InetSocketAddress(host, port), 64);
    threads =
        new ThreadPoolExecutor(
            4,
            8,
            30,
            TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(64),
            new ThreadPoolExecutor.AbortPolicy());
    server.setExecutor(threads);
    server.createContext(
        "/",
        exchange -> {
          int code = 200;
          Object answer;
          try {
            if (!"POST".equals(exchange.getRequestMethod()))
              throw new ProtocolException(405, "POST required");
            String auth = exchange.getRequestHeaders().getFirst("Authorization"), principal = null;
            if (auth != null && auth.startsWith("Bearer "))
              for (Map.Entry<String, String> entry : tokens.entrySet())
                if (MessageDigest.isEqual(
                    entry.getValue().getBytes(StandardCharsets.UTF_8),
                    auth.substring(7).getBytes(StandardCharsets.UTF_8))) principal = entry.getKey();
            if (principal == null) throw new ProtocolException(401, "Authentication required");
            String body = HttpJsonClient.readLimited(exchange.getRequestBody(), 2 * 1024 * 1024);
            answer = handler.handle(principal, exchange.getRequestURI().getPath(), body);
          } catch (ProtocolException e) {
            code = e.status;
            answer = Collections.singletonMap("error", e.getMessage());
          } catch (IllegalArgumentException e) {
            code = 422;
            answer = Collections.singletonMap("error", "Invalid request");
          } catch (Exception e) {
            code = 500;
            answer = Collections.singletonMap("error", "Service unavailable");
          }
          byte[] bytes = Json.write(answer).getBytes(StandardCharsets.UTF_8);
          exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
          try {
            exchange.sendResponseHeaders(code, bytes.length);
            exchange.getResponseBody().write(bytes);
          } finally {
            exchange.close();
          }
        });
  }

  /** 启动组件后台线程或 HTTP 服务，生命周期结束时需调用 close。 */
  public void start() {
    server.start();
  }

  /** 返回实际监听端口，支持本地测试使用随机可用端口。 */
  public int port() {
    return server.getAddress().getPort();
  }

  /** 停止组件拥有的线程和服务，释放资源；调用方拥有的外部连接由调用方管理。 */
  @Override
  public void close() {
    server.stop(0);
    threads.shutdownNow();
  }
}
