package io.reconcile.server.controller;

import java.util.*;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/** 只读公开的语言无关契约下载；固定路径不接受任意classpath资源名。 */
@RestController
public class ContractController {
  /** 认证过滤器使用的精确GET白名单；不放开任何上报、管理或查询接口。 */
  public static final Set<String> PUBLIC_ASSETS =
      Collections.unmodifiableSet(
          new LinkedHashSet<>(
              Arrays.asList(
                  "/contracts/openapi.json",
                  "/contracts/evidence.schema.json",
                  "/contracts/conformance-vectors.json")));

  /** 下载HTTP上报契约；认证、错误状态和回执语义与实际服务保持一致。 */
  @GetMapping("/contracts/openapi.json")
  public ResponseEntity<Resource> openapi() {
    return asset("openapi.json");
  }

  /** 下载证据JSON Schema；供使用方在接入测试时校验快照字段。 */
  @GetMapping("/contracts/evidence.schema.json")
  public ResponseEntity<Resource> evidenceSchema() {
    return asset("evidence.schema.json");
  }

  /** 下载标准关联键/采样/签名样例；包含的凭据仅为公开固定测试值。 */
  @GetMapping("/contracts/conformance-vectors.json")
  public ResponseEntity<Resource> conformanceVectors() {
    return asset("conformance-vectors.json");
  }

  /** 按内部常量加载不可变资源，不根据外部输入拼接路径。 */
  private ResponseEntity<Resource> asset(String name) {
    Resource resource = new ClassPathResource("reconcile-contract/" + name);
    if (!resource.exists()) throw new IllegalStateException("Contract resource missing");
    return ResponseEntity.ok()
        .header("Content-Type", "application/json;charset=UTF-8")
        .header("X-Content-Type-Options", "nosniff")
        .header("Cache-Control", "no-cache")
        .body(resource);
  }
}
