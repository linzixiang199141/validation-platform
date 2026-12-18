package io.reconcile.store.mapper;

import io.reconcile.api.model.NotificationModels.*;
import java.util.List;
import org.apache.ibatis.annotations.Param;

/** 平台通知关系存储；写入必须沿用调用者事务，不产生网络副作用。 */
public interface NotificationMapper {
  /** 获取订阅；修改使用带行锁的入口。 */
  Subscription subscription(@Param("id") String id);
  /** 锁定订阅，串行保存相同订阅。 */
  Subscription lockSubscription(@Param("id") String id);
  /** 按场景获取订阅；只读列表和事件登记共用。 */
  List<Subscription> subscriptions(@Param("app") String app, @Param("scene") String scene);
  /** 首次登记订阅。 */
  int insertSubscription(Subscription s);
  /** 修改已有订阅。 */
  int updateSubscription(Subscription s);
  /** 锁定合并批次，防止发送封存与事件追加并发。 */
  Delivery lockDelivery(@Param("id") String id);
  /** 读取批次及队列状态。 */
  Delivery delivery(@Param("id") String id);
  /** 创建批次；唯一键冲突由外层事务整体重试。 */
  int insertDelivery(Delivery d);
  /** 原子增加事件数及时间范围。 */
  int append(@Param("id") String id, @Param("at") long at);
  /** 封存后禁止再追加，重试发送相同摘要。 */
  int seal(@Param("id") String id);
  /** 当前持有者完成队列后登记渠道确认时间。 */
  int delivered(@Param("id") String id, @Param("at") long at);
  /** 判断源事件是否已登记。 */
  Event event(@Param("id") String id);
  /** 插入幂等事件索引。 */
  int insertEvent(Event e);
  /** 按事件ID有界分页，不读取原始证据。 */
  List<Event> events(
      @Param("id") String id, @Param("after") String after, @Param("limit") int limit);
  /** 按应用、场景和时间窗口查询51条，服务层输出50条和下一页游标。 */
  List<Delivery> list(@Param("q") Query q);
}
