package io.reconcile.spring.config;

import io.reconcile.api.support.Json;
import org.springframework.core.io.Resource;

/** 从 UTF-8 JSON 读取统一配置；使用 Java IO 以兼容 Spring 3.2。 */
public final class CollectionOptionsLoader {
  /** 工具类不实例化。 */
  private CollectionOptionsLoader() {}
  /** 读取 Spring Resource；不存在或内容非法时启动失败，不静默漏采集。 */
  public static CollectionOptions load(Resource resource) throws java.io.IOException {
    java.io.InputStream in = resource.getInputStream();
    try {
      java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
      byte[] b = new byte[4096];
      int n;
      while ((n = in.read(b)) != -1) {
        if (out.size() + n > 1024 * 1024) throw new java.io.IOException("Options too large");
        out.write(b, 0, n);
      }
      CollectionOptions options =
          Json.read(new String(out.toByteArray(), "UTF-8"), CollectionOptions.class);
      options.validate();
      return options;
    } finally {
      in.close();
    }
  }
}
