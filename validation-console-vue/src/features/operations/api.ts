import type { Query, Page, Detail, Retry, Audit, HistoryQuery } from "./types";
/** 保留HTTP状态，明确拒绝时允许用户修改命令；网络不确定时保留幂等键。 */
export class OperationsError extends Error {
  /** 状态码来自服务器。 */ constructor(message: string, public readonly status: number){super(message);}
}
/** 同源平台运维接口；不向日志、URL或持久存储写入令牌。 */
export function createOperationsApi(token: () => string, transport: typeof fetch = (...args) => fetch(...args)) {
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
      if (!r.ok) throw new OperationsError(value?.error || "请求失败：" + r.status, r.status);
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
    /** 查询固定窗口的一页任务。 */ list: (q: Query) => post<Page>("/operations/work/list",q),
    /** 查看详情及补投条件。 */ detail: (id: string) => post<Detail>("/operations/work/detail",{id}),
    /** 补投原任务，同命令重复调用幂等。 */ retry: (q: Retry) => post<Audit>("/operations/work/retry",q),
    /** 分页查询审计。 */ history: (q: HistoryQuery) => post<Audit[]>("/operations/work/history",q),
    /** 切换身份或销毁时取消等待；不能撤销已提交操作。 */ cancel: () => {pending.forEach(c=>c.abort());pending.clear();},
  };
}
/** 状态层可注入测试替身。 */
export type OperationsApi = ReturnType<typeof createOperationsApi>;
