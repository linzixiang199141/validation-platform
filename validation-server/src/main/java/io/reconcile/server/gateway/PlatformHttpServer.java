package io.reconcile.server.gateway;

import io.reconcile.api.exception.ProtocolException;
import io.reconcile.api.http.HttpJsonServer;
import io.reconcile.api.model.Models.*;
import io.reconcile.api.support.Json;
import io.reconcile.server.service.ValidationService;
import java.util.*;

/** 轻量平台 HTTP 导出适配；主应用使用 Spring MVC 控制器。 */
public final class PlatformHttpServer implements AutoCloseable {
  /** 当前 HTTP 服务实例，容器或调用方负责启动和关闭。 */
  private final HttpJsonServer server;

  /** 构造PlatformHttpServer，固定所需依赖和运行参数；轻量平台 HTTP 导出适配；主应用使用 Spring MVC 控制器。 */
  public PlatformHttpServer(
      String host, int port, Map<String, String> tokens, ValidationService service)
      throws java.io.IOException {
    server =
        new HttpJsonServer(
            host,
            port,
            tokens,
            (principal, path, body) -> {
              switch (path) {
                case "/scenes":
                  service.registerScene(principal, Json.read(body, ScenePlan.class));
                  return new Receipt("scene", "ACCEPTED");
                case "/cases/open":
                  return service.openCase(principal, Json.read(body, EvidenceEvent.class));
                case "/evidence/batch":
                  return service.submitEvidenceBatch(
                      principal,
                      Json.read(body, io.reconcile.api.transport.EvidenceBatch.Request.class));
                case "/evidence":
                  return service.submitEvidence(principal, Json.read(body, EvidenceEvent.class));
                case "/reports":
                  return service.reportValidation(
                      principal, Json.read(body, ValidationReport.class));
                case "/cases":
                  return service.queryCase(principal, Json.read(body, Receipt.class).id);
                case "/findings":
                  return service.queryFinding(principal, Json.read(body, Receipt.class).id);
                case "/findings/handle":
                  service.handleFinding(principal, Json.read(body, Handling.class));
                  return new Receipt("handling", "ACCEPTED");
                case "/outcomes":
                  OutcomeQuery query = Json.read(body, OutcomeQuery.class);
                  return service.outcomes(principal, query.after, query.limit);
                case "/metrics":
                  if (!"admin".equals(principal))
                    throw new ProtocolException(403, "Administrator required");
                  return service.metrics();
                default:
                  throw new ProtocolException(404, "Unknown operation");
              }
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
