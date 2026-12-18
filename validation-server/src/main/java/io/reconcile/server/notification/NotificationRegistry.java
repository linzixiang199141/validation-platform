package io.reconcile.server.notification;

import io.reconcile.api.model.NotificationModels.*;
import io.reconcile.api.support.Json;
import java.util.*;

/** 启动时冻结的租户渠道注册表；URL凭据不进入网页，目标指纹阻止历史任务被静默改投。 */
public final class NotificationRegistry {
  /** 支持的事件目录，同时供网页使用。 */
  public static final List<String> EVENTS =
      Collections.unmodifiableList(
          Arrays.asList("DIFF", "ERROR", "UNCOMPARABLE", "MISSING", "RECOVERED", "HANDLED"));
  /** 不可变启用状态。 */
  private final boolean enabled;
  /** 已校验的独立租户渠道集合。 */
  private final Map<String, Map<String, NotificationProperties.Target>> targets =
      new LinkedHashMap<>();
  /** 类型映射，不使用switch分发。 */
  private final Map<String, NotificationChannel> adapters = new LinkedHashMap<>();
  /** 复制部署配置，拒绝重复渠道类型和错误轮询间隔。 */
  public NotificationRegistry(NotificationProperties p, List<NotificationChannel> channels) {
    enabled = p.isEnabled();
    if (p.getPollMs() < 100 || p.getPollMs() > 60000)
      throw new IllegalArgumentException("Notification pollMs 100..60000 required");
    for (NotificationChannel a : channels)
      if (adapters.put(a.type(), a) != null)
        throw new IllegalArgumentException("Duplicate notification type");
    p.getChannels()
        .forEach(
            (tenant, entries) -> {
              Json.id(tenant);
              Map<String, NotificationProperties.Target> copy = new LinkedHashMap<>();
              entries.forEach(
                  (ref, src) -> {
                    Json.id(ref);
                    if (ref.length() > 64)
                      throw new IllegalArgumentException("Channel ref too long");
                    NotificationProperties.Target t = new NotificationProperties.Target();
                    t.setTitle(src.getTitle());
                    t.setType(src.getType());
                    t.setEndpoint(src.getEndpoint());
                    t.setToken(src.getToken());
                    NotificationChannel a = adapters.get(t.getType());
                    if (a == null) throw new IllegalArgumentException("Unknown notification type");
                    if (t.getTitle() == null || t.getTitle().length() > 128)
                      throw new IllegalArgumentException("Channel title required");
                    a.validate(t);
                    copy.put(ref, t);
                  });
              targets.put(tenant, copy);
            });
  }
  /** 单租户上下文使用固定default；多租户必须由认证或后台线程建立。 */
  public static String tenant() {
    String t = io.reconcile.api.security.TenantContext.current();
    return t == null ? "default" : t;
  }
  /** 是否登记与处理通知。 */
  public boolean enabled() {
    return enabled;
  }
  /** 仅返回安全元信息，不暴露地址/令牌。 */
  public Catalog catalog() {
    Catalog c = new Catalog();
    c.enabled = enabled;
    c.eventTypes.addAll(EVENTS);
    targets
        .getOrDefault(tenant(), Collections.emptyMap())
        .forEach(
            (ref, t) -> {
              ChannelView v = new ChannelView();
              v.ref = ref;
              v.title = t.getTitle();
              v.type = t.getType();
              c.channels.add(v);
            });
    return c;
  }
  /** 获取当前可信租户中的目标，不跨租户回退。 */
  private NotificationProperties.Target target(String ref) {
    NotificationProperties.Target t =
        targets.getOrDefault(tenant(), Collections.emptyMap()).get(ref);
    if (t == null) throw new IllegalArgumentException("CHANNEL_UNAVAILABLE");
    return t;
  }
  /** 指纹包括可信租户、引用、类型和地址；令牌轮换保持目标不变。 */
  public String digest(String ref) {
    NotificationProperties.Target t = target(ref);
    return Json.digest(Arrays.asList(tenant(), ref, t.getType(), t.getEndpoint()));
  }
  /** 始终核验冻结目标；发送执行在数据库事务之外。 */
  public void send(Delivery d, Packet p) throws Exception {
    if (!enabled)
      throw new NotificationDeliveryException(
          NotificationDeliveryException.Code.NOTIFICATIONS_DISABLED, 0);
    String current;
    try {
      current = digest(d.channelRef);
    } catch (IllegalArgumentException e) {
      throw new NotificationDeliveryException(
          NotificationDeliveryException.Code.CHANNEL_UNAVAILABLE, 0);
    }
    if (!Objects.equals(d.targetDigest, current))
      throw new NotificationDeliveryException(
          NotificationDeliveryException.Code.CHANNEL_TARGET_CHANGED, 0);
    NotificationProperties.Target t = target(d.channelRef);
    adapters.get(t.getType()).send(t, p);
  }
}
