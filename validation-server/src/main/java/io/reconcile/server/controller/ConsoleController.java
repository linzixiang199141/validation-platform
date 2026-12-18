package io.reconcile.server.controller;

import io.reconcile.api.exception.ProtocolException;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import javax.servlet.http.HttpServletRequest;
import org.springframework.core.io.*;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

/** 独立前端资源入口；资源来自validation-console，精确清单与认证过滤器共享。 */
@RestController
public class ConsoleController {
  /** 精确URL到classpath资源路径的不可变映射，不接受调用方拼接文件路径。 */
  private static final Map<String, String> RESOURCES = resources();
  /** 只公开清单内静态GET路径；动态接口继续执行原有管理员鉴权。 */
  public static final Set<String> PUBLIC_ASSETS = RESOURCES.keySet();

  /** 提供页面、ES模块、CSS及文档PNG/SVG图；未知资源即使携带令牌也不允许读取classpath任意文件。 */
  @GetMapping({"/studio", "/studio/", "/studio/**"})
  public ResponseEntity<Resource> resource(HttpServletRequest request) {
    String uri = request.getRequestURI().substring(request.getContextPath().length());
    String name = RESOURCES.get(uri);
    if (name == null) throw new ProtocolException(404, "Unknown console resource");
    String type =
        name.endsWith(".js")
            ? "application/javascript;charset=UTF-8"
            : name.endsWith(".css")
                ? "text/css;charset=UTF-8"
                : name.endsWith(".png")
                    ? "image/png"
                    : name.endsWith(".svg") ? "image/svg+xml" : "text/html;charset=UTF-8";
    return ResponseEntity.ok()
        .header("Content-Type", type)
        .header("Cache-Control", "no-store")
        .header("X-Content-Type-Options", "nosniff")
        .header(
            "Content-Security-Policy",
            name.endsWith(".svg")
                ? "default-src 'none'; style-src 'unsafe-inline'; sandbox; frame-ancestors 'none'"
                : "default-src 'self'; script-src 'self'; style-src 'self'; connect-src 'self'; object-src 'none'; frame-ancestors 'none'; base-uri 'none'")
        .body(new ClassPathResource("console-assets/" + name));
  }
  /** 启动时校验静态清单和资源存在性；缺模块直接启动失败，避免上线后页面空白。 */
  private static Map<String, String> resources() {
    Map<String, String> result = new LinkedHashMap<>();
    ClassPathResource manifest = new ClassPathResource("console-assets/public-assets.txt");
    try (BufferedReader reader =
        new BufferedReader(
            new InputStreamReader(manifest.getInputStream(), StandardCharsets.UTF_8))) {
      String name;
      while ((name = reader.readLine()) != null) {
        name = name.trim();
        if (name.isEmpty() || name.startsWith("#")) continue;
        if (!name.matches("[A-Za-z0-9_/-]+\\.(js|css|html|png|svg)")
            || name.contains("..")
            || name.startsWith("/")
            || !new ClassPathResource("console-assets/" + name).exists())
          throw new IllegalStateException("Invalid or missing console asset: " + name);
        if (result.put("/studio/" + name, name) != null)
          throw new IllegalStateException("Duplicate console asset: " + name);
      }
    } catch (IOException e) {
      throw new IllegalStateException("Cannot load console asset manifest", e);
    }
    if (!result.containsKey("/studio/index.html") || !result.containsKey("/studio/src/main.js"))
      throw new IllegalStateException("Console entry is missing");
    result.put("/studio", "index.html");
    result.put("/studio/", "index.html");
    return Collections.unmodifiableMap(result);
  }
}
