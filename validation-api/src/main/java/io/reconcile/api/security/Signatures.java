package io.reconcile.api.security;

import io.reconcile.api.model.Models.SignedMessage;
import io.reconcile.api.support.Json;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** ROCKETMQ 信封 HMAC 签名和常量时间校验，避免仅凭消息自报身份授予权限。 */
public final class Signatures {
  /** 构造Signatures，固定所需依赖和运行参数；ROCKETMQ 信封 HMAC 签名和常量时间校验，避免仅凭消息自报身份授予权限。 */
  private Signatures() {}

  /** 对主体与内容生成 HMAC，密钥必须来自可信部署配置。 */
  public static String mac(String secret, String body) {
    try {
      Mac m = Mac.getInstance("HmacSHA256");
      m.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
      return Base64.getEncoder().encodeToString(m.doFinal(body.getBytes(StandardCharsets.UTF_8)));
    } catch (Exception e) {
      throw new IllegalStateException(e);
    }
  }

  /** 生成带主体和内容签名的消息信封，不改变业务事件标识。 */
  public static SignedMessage sign(String principal, String secret, Object value) {
    SignedMessage e = new SignedMessage();
    e.principal = principal;
    e.body = Json.write(value);
    e.signature = mac(secret, principal + "\n" + e.body);
    return e;
  }

  /** 使用配置密钥验证消息签名，采用常量时间摘要比较。 */
  public static boolean verify(SignedMessage e, String secret) {
    return e != null
        && e.principal != null
        && e.body != null
        && e.signature != null
        && secret != null
        && MessageDigest.isEqual(
            mac(secret, e.principal + "\n" + e.body).getBytes(StandardCharsets.UTF_8),
            e.signature.getBytes(StandardCharsets.UTF_8));
  }
}
