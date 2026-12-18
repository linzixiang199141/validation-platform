package io.reconcile.server.config;

import io.reconcile.discovery.*;
import io.reconcile.discovery.spring.*;
import org.springframework.boot.web.context.WebServerInitializedEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.context.annotation.*;
import org.springframework.core.env.Environment;

/** HTTP/OpenFeign 共用平台 HTTP 注册入口；Web Server 初始化后才发布真实端口。 */
@Configuration(proxyBeanMethods = false)
public class HttpDiscoveryConfiguration {
  @Bean(destroyMethod = "close")
  /** 装配 HTTP 注册生命周期，等实际 Web Server 启动后再发布地址。 */
  @org.springframework.boot.autoconfigure.condition.ConditionalOnExpression(
      "!'SPRING_CLOUD'.equalsIgnoreCase('${validation.server.ingress.http.discovery.mode:DIRECT}')")
  public HttpRegistration httpRegistration(Environment env) {
    return new HttpRegistration(env);
  }
  /** 注册生命周期随容器关闭；不读取或改写业务租户身份。 */
  public static final class HttpRegistration
      implements ApplicationListener<org.springframework.context.ApplicationEvent>, AutoCloseable {
    /** 固定的发现与生命周期参数快照。 */
    private final DiscoveryOptions options;
    /** 服务监听或对外公布的本机地址，由部署配置确定。 */
    private final String host;
    /** HTTP 或 RPC 入口的注册续约句柄。 */
    private IngressRegistration registration;

    HttpRegistration(Environment env) {
      options =
          DiscoveryBindings.read(
              env, "validation.server.ingress.http.discovery", TransportProtocol.HTTP);
      host = env.getProperty("server.address", "127.0.0.1");
      if (options.getMode() == DiscoveryMode.REGISTRY
          && options.isSecure() != env.getProperty("server.ssl.enabled", Boolean.class, false))
        throw new IllegalArgumentException("HTTP discovery.secure must match server.ssl.enabled");
    }

    /** 监听 Web 容器启动和 Spring 关闭事件，按顺序注册与摘除 HTTP 实例。 */
    public synchronized void onApplicationEvent(
        org.springframework.context.ApplicationEvent message) {
      if (message instanceof org.springframework.context.event.ContextClosedEvent) {
        close();
        return;
      }
      if (!(message instanceof WebServerInitializedEvent)) return;
      WebServerInitializedEvent event = (WebServerInitializedEvent) message;
      if (options.getMode() == DiscoveryMode.DIRECT
          || event.getApplicationContext().getServerNamespace() != null
          || registration != null) return;
      try {
        registration =
            new IngressRegistration(
                options,
                TransportProtocol.HTTP,
                host,
                event.getWebServer().getPort(),
                "Reconcile.Evidence.Service");
        registration.start();
      } catch (Exception e) {
        close();
        throw new IllegalStateException("HTTP registry startup failed", e);
      }
    }

    /** 释放本对象拥有的注册或网络资源；调用方应在 Spring Bean 销毁时执行。 */
    public synchronized void close() {
      if (registration != null) {
        registration.close();
        registration = null;
      }
    }
  }
}
