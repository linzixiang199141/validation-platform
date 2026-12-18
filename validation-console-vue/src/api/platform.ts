import type {
  Artifact,
  Catalog,
  Change,
  Design,
  Detail,
  HistoryRow,
  Plan,
  Preview,
  Save,
  SceneKey,
  ScenePage,
} from "../types";
/** 带 HTTP 状态的错误，409 提醒重新打开，不能自动覆盖远端草稿。 */
export class ApiError extends Error {
  constructor(
    public status: number,
    message: string,
  ) {
    super(message);
  }
}
/** 同源客户端，令牌从当前实例内存读取；每次请求有独立超时和取消控制。 */
export function createPlatformApi(
  token: () => string,
  transport: typeof fetch = (...args) => fetch(...args),
) {
  async function post<T>(path: string, body: unknown): Promise<T> {
    const controller = new AbortController();
    const timeout = setTimeout(() => controller.abort(), 30000);
    try {
      const response = await transport("/designer/" + path, {
        method: "POST",
        headers: {
          "Content-Type": "application/json",
          Authorization: "Bearer " + token().trim(),
        },
        body: JSON.stringify(body),
        signal: controller.signal,
      });
      const text = await response.text();
      let value: unknown;
      try {
        value = text ? JSON.parse(text) : null;
      } catch {
        throw new ApiError(response.status, "平台返回了无法解析的响应");
      }
      if (!response.ok) {
        const error = value as { error?: string };
        throw new ApiError(
          response.status,
          response.status === 409
            ? "配置已被其他操作修改，请重新打开后处理冲突；本地编辑已保留。"
            : error?.error || "请求失败：" + response.status,
        );
      }
      return value as T;
    } catch (e) {
      if (e instanceof Error && e.name === "AbortError")
        throw new Error("请求超时，结果可能已写入，请查询平台状态后再操作。");
      throw e;
    } finally {
      clearTimeout(timeout);
    }
  }
  /** 只发送协议定义字段，列表摘要不能原样作为请求体传入严格反序列化接口。 */
  const sceneKey = (key: SceneKey): SceneKey => ({
    appId: key.appId,
    sceneId: key.sceneId,
  });
  const change = (body: Change): Change => ({
    ...sceneKey(body),
    expectedRevision: body.expectedRevision,
    ...(body.note !== undefined ? { note: body.note } : {}),
  });
  return {
    catalog: () => post<Catalog>("catalog", {}),
    preview: (design: Design) => post<Preview>("preview", design),
    list: (query: Record<string, unknown>) =>
      post<ScenePage>("scenes/list", query),
    get: (key: SceneKey) => post<Detail>("scenes/get", sceneKey(key)),
    save: (body: Save) => post<Detail>("scenes/save", body),
    publish: (body: Change) => post<Detail>("scenes/publish", change(body)),
    copy: (
      body: Change & {
        targetAppId: string;
        targetSceneId: string;
        targetPlanId: string;
        title: string;
      },
    ) =>
      post<Detail>("scenes/copy", {
        ...change(body),
        targetAppId: body.targetAppId,
        targetSceneId: body.targetSceneId,
        targetPlanId: body.targetPlanId,
        title: body.title,
      }),
    state: (body: Change & { status: string }) =>
      post<Detail>("scenes/state", { ...change(body), status: body.status }),
    history: (key: SceneKey & { before?: number; limit: number }) =>
      post<HistoryRow[]>("scenes/history", {
        ...sceneKey(key),
        limit: key.limit,
        ...(key.before !== undefined ? { before: key.before } : {}),
      }),
    historical: (key: SceneKey & { historyRevision: number }) =>
      post<Record<string, unknown>>("scenes/historical", {
        ...sceneKey(key),
        historyRevision: key.historyRevision,
      }),
    restore: (body: Change & { historyRevision: number }) =>
      post<Detail>("scenes/restore", {
        ...change(body),
        historyRevision: body.historyRevision,
      }),
    download: (scenes: SceneKey[], producer?: string) =>
      post<Artifact>("scenes/download", {
        scenes: scenes.map(sceneKey),
        producer: producer || null,
      }),
    plan: (key: SceneKey) => post<Plan>("scenes/plan", sceneKey(key)),
  };
}
export type PlatformApi = ReturnType<typeof createPlatformApi>;
