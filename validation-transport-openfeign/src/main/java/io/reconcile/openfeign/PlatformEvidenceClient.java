package io.reconcile.openfeign;

import io.reconcile.api.model.Models.*;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.web.bind.annotation.*;

/** 平台采集 HTTP 契约；独立 contextId 防止与业务已有 Feign 客户端配置串用。 */
@FeignClient(
    name = "${validation.transport.openfeign.service-id:reconcileEvidence}",
    contextId = "reconcileEvidence",
    url = "${validation.transport.openfeign.url:}",
    configuration = EvidenceFeignConfiguration.class)
public interface PlatformEvidenceClient {
  /** 携带认证凭据上报固定事件；回执表示平台接受，不代表规则通过。 */
  @PostMapping(value = "/evidence", consumes = "application/json", produces = "application/json")
  Receipt submit(
      @RequestHeader("Authorization") String authorization, @RequestBody EvidenceEvent event);
}
