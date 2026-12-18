import type { Query, Page, Detail, Subscription, Catalog } from "./types";
/** 保留HTTP状态，明确拒绝时允许用户修改命令；网络不确定时保留幂等键。 */
export class NotificationsError extends Error {
  /** 状态码来自服务器。 */ constructor(message: string, public readonly status: number){super(message);}
}
/** 同源平台业务通知接口；不向日志、URL或持久存储写入令牌。 */
export function createNotificationsApi(token: () => string, transport: typeof fetch = (...args) => fetch(...args)) {
  /** 当前未完成请求，身份切换或组件销毁时取消。 */
  const pending = new Set<AbortController>();
  /** 发送有限超时的同源 JSON 请求，不在日志或 URL 中传递令牌。 */
  async function post<T>(path: string, body: unknown): Promise<T> {
    if (!token().trim()) throw Error("请先输入平台访问令牌");
    const controller = new AbortController();
    pending.add(controller);
    const timer = setTimeout(() => controller.abort(), 15000);
    try {
      const r = await transport(path, {
        method: "POST",
        headers: {
          "Content-Type": "application/json",
          Authorization: "Bearer " + token().trim(),
        },
        body: JSON.stringify(body),
        signal: controller.signal,
      });
      const text = await r.text();
      let value;
      try {
        value = text ? JSON.parse(text) : null;
      } catch {
        throw Error("平台响应格式错误");
      }
      if (!r.ok) throw new NotificationsError(value?.error || "请求失败：" + r.status, r.status);
      return value as T;
    } catch (e) {
      if (e instanceof Error && e.name === "AbortError")
        throw Error("请求已取消或超时；处理操作请重新查询确认结果");
      throw e;
    } finally {
      clearTimeout(timer);
      pending.delete(controller);
    }
  }
  return {
    /** 当前身份可用渠道。 */ catalog:()=>post<Catalog>("/notifications/catalog",{}),
    /** 场景订阅。 */ subscriptions:(appId:string,sceneId:string)=>post<Subscription[]>("/notifications/subscriptions",{appId,sceneId}),
    /** 保存含乐观锁的订阅。 */ save:(s:Subscription)=>post<Subscription>("/notifications/save",s),
    /** 投递游标页。 */ list:(q:Query)=>post<Page>("/notifications/list",q),
    /** 有界事件详情。 */ detail:(deliveryId:string,afterEventId?:string)=>post<Detail>("/notifications/detail",{deliveryId,afterEventId}),
    /** 生命周期和身份切换取消等待。 */ cancel:()=>{pending.forEach(c=>c.abort());pending.clear();},
  };
}
/** 可注入测试接口。 */
export type NotificationsApi=ReturnType<typeof createNotificationsApi>;
