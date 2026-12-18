package io.reconcile.rocketmq.server.consumer;

import io.reconcile.api.exception.ProtocolException;
import io.reconcile.api.model.Models.*;
import io.reconcile.api.security.Signatures;
import io.reconcile.api.support.Json;
import io.reconcile.rocketmq.consumer.RocketMqBatchListener;
import io.reconcile.server.service.ValidationService;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.apache.rocketmq.common.message.Message;

/** 平台证据/报告消息监听器。先验签和权限校验，成功持久化后返回，异常交由 Broker 重投。 */
public final class RocketMqPlatformListener extends RocketMqBatchListener {
  /** 固定监听消息类别，不从不可信消息内容选择处理器。 */
  public enum Kind {
    /** 数据证据上报消息。 */
    EVIDENCE,
    /** 可选远程执行器校验结果消息。 */
    REPORT
  }

  /** 平台或远程执行服务实例，通过容器注入，统一处理权限和状态变更。 */
  private final ValidationService service;
  /** 可信生产者到签名密钥的映射；来自部署配置而非消息内容。 */
  private final Map<String, String> secrets;
  /** 监听器固定消息类型，证据与校验报告使用独立 Topic/入口。 */
  private final Kind kind;

  /** 构造RocketMqPlatformListener，固定所需依赖和运行参数；平台证据/报告消息监听器。先验签和权限校验，成功持久化后返回，异常交由 Broker 重投。 */
  public RocketMqPlatformListener(
      ValidationService service, Map<String, String> secrets, Kind kind) {
    this.service = service;
    this.secrets = new HashMap<>(secrets);
    this.kind = kind;
  }

  /** 逐条处理消息，先验证签名和权限，处理失败抛出异常以请求 Broker 重投。 */
  public void onMessage(List<? extends Message> messages) throws Exception {
    for (Message m : messages) {
      SignedMessage signed =
          Json.read(new String(m.getBody(), StandardCharsets.UTF_8), SignedMessage.class);
      if (!Signatures.verify(signed, secrets.get(signed.principal)))
        throw new ProtocolException(403, "Invalid producer signature");
      if (kind == Kind.EVIDENCE)
        service.submitEvidence(signed.principal, Json.read(signed.body, EvidenceEvent.class));
      else
        service.reportValidation(signed.principal, Json.read(signed.body, ValidationReport.class));
    }
  }
}
