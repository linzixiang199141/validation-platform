package io.reconcile.api.model;

import java.util.*;

/** 平台业务通知协议；采集SDK无新增依赖或表。 */
public final class NotificationModels {
  /** 仅容纳协议模型。 */
  private NotificationModels() {}
  /** 业务通知订阅；保存操作仅限管理员。 */
  public static class Subscription {
    /** 订阅稳定标识，首次创建由页面生成。 */
    public String subscriptionId;
    /** 归属应用，修改时不可变。 */
    public String appId;
    /** 对账场景，修改时不可变。 */
    public String sceneId;
    /** 页面可读名称。 */
    public String title;
    /** 部署预注册的渠道引用。 */
    public String channelRef;
    /** 服务端设置的目标指纹，客户端不能指定。 */
    public String targetDigest;
    /** 逗号分隔的受支持事件类型。 */
    public String eventTypes;
    /** 合并窗口毫秒，范围1000至3600000。 */
    public long windowMs;
    /** 控制新事件登记，已有投递继续处理。 */
    public boolean enabled;
    /** 创建为0，更新带回当前序号，服务端递增。 */
    public long revision;
    /** 最后修改的认证主体。 */
    public String updatedBy;
    /** 最后修改时刻。 */
    public long updatedAt;
  }
  /** 冻结的合并通知批次，队列状态仅用于查询投影。 */
  public static class Delivery {
    /** 稳定投递ID，也是接收端幂等键。 */
    public String deliveryId;
    /** 来源订阅。 */
    public String subscriptionId;
    /** 创建批次时订阅序号。 */
    public long subscriptionRevision;
    /** 所属应用。 */
    public String appId;
    /** 对账场景。 */
    public String sceneId;
    /** 冻结渠道引用。 */
    public String channelRef;
    /** 冻结目标指纹；管理接口不展示地址凭据。 */
    public String targetDigest;
    /** DIFF、ERROR、UNCOMPARABLE、MISSING、RECOVERED或HANDLED。 */
    public String eventType;
    /** 人工处理结论，其它批次为NONE。 */
    public String resolution;
    /** 合并窗口结束时刻。 */
    public long windowEnd;
    /** 事件条数，不是唯一实例数。 */
    public long eventCount;
    /** 首事件时刻。 */
    public long firstAt;
    /** 最后事件时刻。 */
    public long lastAt;
    /** 首次发送前封存，重试内容不再变化。 */
    public boolean sealed;
    /** 渠道确认后完成事务的时间，可空。 */
    public Long deliveredAt;
    /** 首次建批时刻。 */
    public long createdAt;
    /** 关联持久工作的当前状态，发送中仍为PENDING。 */
    public String state;
    /** 本轮发送领取次数。 */
    public int attempts;
    /** 最后安全错误码，不包含远端响应正文。 */
    public String lastError;
    /** 下次尝试时间。 */
    public long availableAt;
  }
  /** 事件定位信息，通知不复制原始证据。 */
  public static class Event {
    /** 幂等事件键。 */
    public String eventId;
    /** 所属批次。 */
    public String deliveryId;
    /** 对账实例标识。 */
    public String caseId;
    /** 当时计算结果序号。 */
    public long eventSeq;
    /** outcome序号或handling历史序号。 */
    public String sourceKey;
    /** 当时计算状态。 */
    public String status;
    /** 当时处理结论。 */
    public String resolution;
    /** 事件发生时间。 */
    public long occurredAt;
  }
  /** 按授权应用和场景查询，最多31天且使用游标。 */
  public static class Query {
    /** 必填应用。 */
    public String appId;
    /** 必填场景。 */
    public String sceneId;
    /** 可选PENDING、DONE或DEAD。 */
    public String state;
    /** 创建时间左闭边界。 */
    public long fromAt;
    /** 创建时间右开边界。 */
    public long toAt;
    /** 上页最后创建时间。 */
    public Long beforeAt;
    /** 上页最后批次ID。 */
    public String beforeId;
  }
  /** 通知批次游标页。 */
  public static class Page {
    /** 最多50项。 */
    public List<Delivery> rows = new ArrayList<>();
    /** 下一页时间游标。 */
    public Long beforeAt;
    /** 下一页批次游标。 */
    public String beforeId;
  }
  /** 投递详情，只展示有权限的事件标识。 */
  public static class Detail {
    /** 批次与工作状态。 */
    public Delivery delivery;
    /** 最多50项事件，按事件ID排序。 */
    public List<Event> events = new ArrayList<>();
    /** 下一页事件游标。 */
    public String afterEventId;
  }
  /** 读取批次与包含事件。 */
  public static class DetailQuery {
    /** 批次标识。 */
    public String deliveryId;
    /** 可选事件分页游标。 */
    public String afterEventId;
  }
  /** 仅用于网页选择的部署渠道元信息。 */
  public static class ChannelView {
    /** 渠道引用。 */
    public String ref;
    /** 显示名称。 */
    public String title;
    /** WEBHOOK或平台扩展类型。 */
    public String type;
  }
  /** 当前可信租户可用的通知能力。 */
  public static class Catalog {
    /** 全局通知开关。 */
    public boolean enabled;
    /** 不包含地址、令牌及签名密钥。 */
    public List<ChannelView> channels = new ArrayList<>();
    /** 当前支持的通知事件。 */
    public List<String> eventTypes = new ArrayList<>();
  }
  /** 发送给固定渠道的最小通知契约；字段在封存后不变。 */
  public static class Packet {
    /** 接收端必须按此幂等去重。 */
    public String deliveryId;
    /** 可信租户；单租户为default。 */
    public String tenantId;
    /** 归属应用。 */
    public String appId;
    /** 场景标识。 */
    public String sceneId;
    /** 异常、恢复或人工处理类型。 */
    public String eventType;
    /** 处理结论或NONE。 */
    public String resolution;
    /** 该批事件数，可能包含同一实例的多次事件。 */
    public long eventCount;
    /** 首事件时间。 */
    public long firstAt;
    /** 末事件时间。 */
    public long lastAt;
    /** 平台结果查询入口相对路径。 */
    public String consolePath = "/studio-vue/";
    /** 最多10条定位索引，更多事件从平台鉴权接口读取。 */
    public List<Event> samples = new ArrayList<>();
  }
}
