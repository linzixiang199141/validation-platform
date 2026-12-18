package io.reconcile.openfeign;

import feign.*;
import io.reconcile.discovery.*;
import java.io.IOException;
import java.net.URI;

/** Feign 子容器专用选址客户端；保留 Spring MVC 契约，按统一目录选址，不修改其他 Feign 客户端。 */
public final class DiscoveryFeignClient implements Client, AutoCloseable {
  /** 后台维护的地址目录，请求线程只从本地快照取地址。 */
  private final InstanceDirectory directory;
  /** 实际执行 HTTP 网络请求的底层 Feign 客户端。 */
  private final Client delegate;
  /** delegate 负责真实 HTTP 发送，目录在后台刷新。 */
  public DiscoveryFeignClient(InstanceDirectory directory, Client delegate) {
    this.directory = directory;
    this.delegate = delegate;
  }
  /** 将逻辑服务名替换为已认证注册中心返回的实例；不跟随重定向。 */
  public Response execute(Request request, Request.Options options) throws IOException {
    ServiceInstance i = directory.select();
    URI logical = URI.create(request.url());
    String url =
        (i.secure ? "https://" : "http://")
            + i.authority()
            + logical.getRawPath()
            + (logical.getRawQuery() == null ? "" : "?" + logical.getRawQuery());
    Request actual =
        Request.create(
            request.httpMethod(),
            url,
            request.headers(),
            request.body(),
            request.charset(),
            request.requestTemplate());
    return delegate.execute(actual, options);
  }

  /** 释放本对象拥有的注册或网络资源；调用方应在 Spring Bean 销毁时执行。 */
  public void close() {
    directory.close();
  }
}
