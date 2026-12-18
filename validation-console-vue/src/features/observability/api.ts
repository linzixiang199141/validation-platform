import type { Query, Page, Detail, Overview, Handling } from "./types";
/** 独立的结果接口客户端，复用平台认证；取消只影响读取，写入超时需先核实状态。 */
export function createObservabilityApi(
  token: () => string,
  transport: typeof fetch = (...args) => fetch(...args),
) {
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
      if (!r.ok) throw Error(value?.error || "请求失败：" + r.status);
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
    /** 读取游标分页实例摘要。 */ list: (q: Query) =>
      post<Page>("/observability/cases", q),
    /** 读取一致性详情。 */ detail: (id: string) =>
      post<Detail>("/observability/detail", { id }),
    /** 读取有界看板及规则异常统计。 */ overview: (q: Query) =>
      post<Overview>("/observability/overview", q),
    /** 复用已有处理接口；后端强制验证修复关联。 */ handle: (h: Handling) =>
      post<unknown>("/findings/handle", h),
    /** 销毁页面时取消所有未完成请求。 */ cancel: () => {
      pending.forEach((c) => c.abort());
      pending.clear();
    },
  };
}
/** 可注入的客户端类型供状态测试使用。 */
export type ObservabilityApi = ReturnType<typeof createObservabilityApi>;
