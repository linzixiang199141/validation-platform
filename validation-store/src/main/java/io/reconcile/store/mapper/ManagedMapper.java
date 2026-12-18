package io.reconcile.store.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import io.reconcile.store.entity.ManagedRows.*;
import java.util.List;
import org.apache.ibatis.annotations.Param;

/** 配置管理Mapper；BaseMapper写场景头，XML实现锁、游标列表及不可变快照。 */
public interface ManagedMapper extends BaseMapper<SceneRow> {
  /** 管理写操作锁定场景头，比较revision后再执行。 */
  SceneRow lockScene(@Param("key") String key);
  /** 低开销读取生命周期状态，不锁住同场景的所有采集请求。 */
  String sceneStatus(@Param("key") String key);
  /** 按应用、场景和状态筛选，使用摘要游标有界分页，不读取样例。 */
  List<SceneRow> listScenes(
      @Param("appId") String appId,
      @Param("sceneId") String sceneId,
      @Param("status") String status,
      @Param("after") String after,
      @Param("limit") int limit);
  /** 读取不可变设计头。 */
  DesignRow design(@Param("key") String key);
  /** 按顺序读取采集点。 */
  List<CaptureRow> captures(@Param("key") String key);
  /** 按顺序读取规则。 */
  List<RuleRow> rules(@Param("key") String key);
  /** 读取执行器字典。 */
  List<ExecutorRow> executors(@Param("key") String key);
  /** 有界倒序读取历史，不加载配置大字段。 */
  List<HistoryRow> history(
      @Param("key") String key, @Param("before") long before, @Param("limit") int limit);
  /** 精确读取历史操作用于还原或下载。 */
  HistoryRow historyEntry(@Param("key") String key, @Param("revision") long revision);
  /** 写入不可变配置快照，固定字段拍平，不覆盖已有快照。 */
  int insertDesign(DesignRow row);
  /** 写入不可变设计的采集绑定及样例，不覆盖已有快照。 */
  int insertCapture(CaptureRow row);
  /** 写入不可变设计的规则表达式，不覆盖已有快照。 */
  int insertRule(RuleRow row);
  /** 写入不可变设计的执行器配置，不覆盖已有快照。 */
  int insertExecutor(ExecutorRow row);
  /** 写入场景操作历史及对应快照，不覆盖已有快照。 */
  int insertHistory(HistoryRow row);
}
