package io.reconcile.server.model;

import com.fasterxml.jackson.databind.JsonNode;
import io.reconcile.designer.model.DesignModels.Design;
import io.reconcile.store.entity.ManagedRows.SceneRow;
import java.util.*;

/** 平台配置管理请求与响应；revision用于并发保护，下载不表示SDK已应用。 */
public final class ManagedDesignModels {
  /** 协议命名空间，不创建实例。 */
  private ManagedDesignModels() {}
  /** 唯一场景定位，不从客户端接收数据库主键。 */
  public static class Key {
    /** 配置归属应用。 */
    public String appId;
    /** 应用内场景标识。 */
    public String sceneId;
  }
  /** 所有修改必须携带读取时的并发序号。 */
  public static class Change extends Key {
    /** 预期并发序号；新建场景使用0。 */
    public long expectedRevision;
    /** 操作说明，最多1024字符。 */
    public String note = "";
  }
  /** 保存草稿；允许规则尚未通过试算，但结构和大小必须合法。 */
  public static class Save extends Change {
    /** 包含采集定义、平台规则及脱敏样例的完整草稿。 */
    public Design design;
    /** 列表展示名称。 */
    public String title = "";
    /** 负责人，仅展示，不授予权限。 */
    public String owner = "";
    /** 场景用途说明。 */
    public String description = "";
  }
  /** 场景摘要列表，采用有界游标分页。 */
  public static class Query {
    /** 可选应用精确筛选。 */
    public String appId;
    /** 可选场景精确筛选。 */
    public String sceneId;
    /** 可选生命周期状态筛选。 */
    public String status;
    /** 上页返回的游标，首页留空。 */
    public String after;
    /** 每页条数，1至100。 */
    public int limit = 20;
  }
  /** 场景列表返回值，不包含样例和规则正文。 */
  public static class Page {
    /** 当前页场景摘要。 */
    public List<SceneRow> items;
    /** 后续页游标，无下一页时为空。 */
    public String next;
  }
  /** 完整编辑视图，草稿与已发布指针显式分开。 */
  public static class Detail {
    /** 当前场景状态和并发序号。 */
    public SceneRow scene;
    /** 可编辑草稿，包含脱敏样例。 */
    public Design design;
    /** 草稿内容是否不同于已发布内容；未发布为true。 */
    public boolean unpublishedChanges;
  }
  /** 更改平台接收状态；不远程修改SDK本地配置。 */
  public static class State extends Change {
    /** 目标状态：ACTIVE、PAUSED或OFFLINE。 */
    public String status;
  }
  /** 复制当前已保存草稿到一个新场景。 */
  public static class Copy extends Change {
    /** 新场景归属应用。 */
    public String targetAppId;
    /** 新场景标识，必须尚不存在。 */
    public String targetSceneId;
    /** 新场景使用的计划标识。 */
    public String targetPlanId;
    /** 新场景展示名称。 */
    public String title = "";
  }
  /** 操作历史查询，按revision倒序。 */
  public static class History extends Key {
    /** 仅返回小于该序号的历史，首页使用默认值。 */
    public long before = Long.MAX_VALUE;
    /** 返回数量，1至100。 */
    public int limit = 20;
  }
  /** 查看、导出或恢复一份历史设计。 */
  public static class Restore extends Change {
    /** 选中的历史操作序号。 */
    public long historyRevision;
  }
  /** 同一应用的多个场景合并导出，冲突时拒绝而非覆盖。 */
  public static class Export {
    /** 选中场景，最多50个，必须已经发布。 */
    public List<Key> scenes = new ArrayList<>();
    /** 实际采集生产者身份；多生产者时必须选择，避免混装双方采集点。 */
    public String producer;
  }
  /** 下载数据包装；客户端只将reconcile保存为SDK配置文件。 */
  public static class Artifact {
    /** 已发布生成物合并后的SDK配置，不含样例和规则正文。 */
    public JsonNode reconcile;
    /** 本次导出包含的场景状态，便于确认暂停/下线已改为零采样。 */
    public List<SceneRow> scenes = new ArrayList<>();
    /** 提示业务方仍需将文件加载到SDK。 */
    public String message = "下载不代表SDK已应用；请更新业务侧本地配置。";
  }
}
