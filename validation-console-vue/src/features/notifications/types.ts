/** 订阅可编辑字段；部署渠道地址和凭据不进入浏览器。 */
export interface Subscription {
 /** 稳定ID，重复保存复用。 */ subscriptionId:string;
 /** 所属应用。 */ appId:string;
 /** 对账场景。 */ sceneId:string;
 /** 显示名称。 */ title:string;
 /** 部署渠道引用。 */ channelRef:string;
 /** 逗号分隔的事件协议值。 */ eventTypes:string;
 /** 合并窗口毫秒。 */ windowMs:number;
 /** 只控制新事件登记。 */ enabled:boolean;
 /** 乐观锁序号。 */ revision:number;
}
/** 服务端渠道目录。 */
export interface Catalog {
 /** 全局开关。 */ enabled:boolean;
 /** 安全元信息。 */ channels:Array<{ref:string;title:string;type:string}>;
 /** 支持事件，前端不能自行新增协议类型。 */ eventTypes:string[];
}
/** 按场景和时间查询通知。 */
export interface Query {
 /** 应用。 */ appId:string;
 /** 场景。 */ sceneId:string;
 /** 批次创建时间下界。 */ fromAt:number;
 /** 批次创建时间上界。 */ toAt:number;
 /** 可选队列状态。 */ state?:string;
 /** 倒序时间游标。 */ beforeAt?:number|null;
 /** 倒序ID游标。 */ beforeId?:string|null;
}
/** 批次详情与持久工作状态。 */
export interface Delivery {
 /** 接收方幂等键。 */ deliveryId:string;
 /** 所属应用。 */ appId:string;
 /** 场景。 */ sceneId:string;
 /** 渠道引用。 */ channelRef:string;
 /** 事件类型。 */ eventType:string;
 /** 人工处理结论。 */ resolution:string;
 /** 事件条数，可能同一实例多次事件。 */ eventCount:number;
 /** 当前投递状态。 */ state:string;
 /** 当前重试轮次领取数。 */ attempts:number;
 /** 安全错误码。 */ lastError:string|null;
 /** 首次创建时间。 */ createdAt:number;
 /** 最早发送时间。 */ windowEnd:number;
 /** 下一次可执行时间。 */ availableAt:number;
 /** 渠道确认登记时间。 */ deliveredAt:number|null;
 /** 是否已固定摘要。 */ sealed:boolean;
}
/** 批次里的事件定位信息。 */
export interface Event {
 /** 幂等事件ID。 */ eventId:string;
 /** 实例ID，供结果页面精确查询。 */ caseId:string;
 /** 当时结果序号。 */ eventSeq:number;
 /** 当时计算结论。 */ status:string;
 /** 当时处理结论。 */ resolution:string;
 /** 源事件索引。 */ sourceKey:string;
 /** 发生时间。 */ occurredAt:number;
}
/** 批次游标页。 */
export interface Page {
 /** 当前页。 */ rows:Delivery[];
 /** 下一页时间。 */ beforeAt:number|null;
 /** 下一页ID。 */ beforeId:string|null;
}
/** 批次及有界事件页。 */
export interface Detail {
 /** 批次。 */ delivery:Delivery;
 /** 事件定位。 */ events:Event[];
 /** 继续查询事件的游标。 */ afterEventId:string|null;
}
/** 中文展示与协议值分开维护，新增类型仍以后端目录为准。 */
export const eventLabels:Record<string,string>={DIFF:"结果差异",ERROR:"执行错误",UNCOMPARABLE:"无法比对",MISSING:"超时缺数据或报告",RECOVERED:"同实例恢复通过",HANDLED:"人工处理结论变更"};
/** 投递状态不代表人工处理状态。 */
export const stateLabels:Record<string,string>={PENDING:"等待发送 / 重试 / 已领取",DONE:"渠道已接收",DEAD:"重试耗尽，待补投"};
