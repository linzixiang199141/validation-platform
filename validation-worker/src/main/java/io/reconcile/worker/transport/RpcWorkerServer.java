package io.reconcile.worker.transport;

import io.reconcile.api.exception.ProtocolException;
import io.reconcile.api.http.HttpJsonServer;
import io.reconcile.api.model.Models.*;
import io.reconcile.api.support.Json;
import io.reconcile.worker.SceneValidationService;
import java.util.*;

/** 可选远程规则轻量 HTTP 导出服务，保留历史接入协议。 */
public final class RpcWorkerServer implements AutoCloseable {
  /** 当前 HTTP 服务实例，容器或调用方负责启动和关闭。 */
  private final HttpJsonServer server;

  /** 构造RpcWorkerServer，固定所需依赖和运行参数；可选远程规则轻量 HTTP 导出服务，保留历史接入协议。 */
  public RpcWorkerServer(
      String host,
      int port,
      String platformToken,
      SceneValidationService service,
      String executorPrincipal)
      throws java.io.IOException {
    server =
        new HttpJsonServer(
            host,
            port,
            Collections.singletonMap("platform", platformToken),
            (principal, path, body) -> {
              if (!"/validate".equals(path)) throw new ProtocolException(404, "Unknown operation");
              ValidationTask task = Json.read(body, ValidationTask.class);
              if (!executorPrincipal.equals(task.principal))
                throw new ProtocolException(403, "Wrong executor");
              return service.execute(task);
            });
  }

  /** 启动组件后台线程或 HTTP 服务，生命周期结束时需调用 close。 */
  public void start() {
    server.start();
  }

  /** 返回实际监听端口，支持本地测试使用随机可用端口。 */
  public int port() {
    return server.port();
  }

  /** 停止组件拥有的线程和服务，释放资源；调用方拥有的外部连接由调用方管理。 */
  public void close() {
    server.close();
  }
}
