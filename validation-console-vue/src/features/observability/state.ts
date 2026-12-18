import { reactive, ref, watch } from "vue";
import { createObservabilityApi, type ObservabilityApi } from "./api";
import { localInput } from "./labels";
import type {
  Query,
  Page,
  Detail,
  Overview,
  Handling,
  Section,
  FailureGroup,
} from "./types";
/** 结果工作区状态。过滤或身份变化立即清除旧数据，迟到响应不能覆盖当前页面。 */
export function createObservabilityState(
  token: () => string,
  section: () => Section,
  seed: { appId: string; sceneId: string },
  injected?: ObservabilityApi,
) {
  /** 默认查看最近一天，浏览器输入使用本地时间。 */
  const now = Date.now();
  /** 可编辑筛选；列表和看板始终使用提交时快照。 */
  const filters = reactive({
    appId: seed.appId,
    sceneId: seed.sceneId,
    from: localInput(now - 86400000),
    to: localInput(now + 60000),
    planId: "",
    stage: "",
    matchKey: "",
    status: "",
    resolution: "",
    checkId: "",
    reasonCode: "",
    checkStatus: "",
    reasonCodeMissing: false,
  });
  /** 接口适配器，可在测试中替换。 */
  const api = injected || createObservabilityApi(token);
  /** 列表当前页。 */ const page = ref<Page | null>(null);
  /** 当前完整实例。 */ const detail = ref<Detail | null>(null);
  /** 本次统计，容量超限时保持为空。 */ const overview = ref<Overview | null>(
    null,
  );
  /** 页面请求状态。 */ const busy = ref(false);
  /** 查询或处理错误。 */ const error = ref("");
  /** 看板独立错误，不阻止列表继续使用。 */ const overviewError = ref("");
  /** 已完成操作提示。 */ const message = ref("");
  /** 递增请求代次用于废弃旧身份/旧条件响应。 */ let generation = 0;
  /** 清除与当前筛选不匹配的数据并取消未完成读取。 */
  function invalidate() {
    generation++;
    api.cancel();
    busy.value = false;
    page.value = null;
    detail.value = null;
    overview.value = null;
    error.value = "";
    overviewError.value = "";
    message.value = "";
  }
  /** 立即失效，避免 UI 展示跨身份旧数据。 */
  const stop = watch(
    [token, () => JSON.stringify(filters), section],
    invalidate,
    { flush: "sync" },
  );
  /** 构造白名单请求，不向后端传前端辅助字段。 */
  function query(): Query {
    const fromAt = new Date(filters.from).getTime(),
      toAt = new Date(filters.to).getTime();
    if (!filters.appId.trim() || !filters.sceneId.trim())
      throw Error("请填写应用标识和场景标识");
    if (
      !Number.isFinite(fromAt) ||
      !Number.isFinite(toAt) ||
      fromAt <= 0 ||
      toAt <= fromAt ||
      toAt - fromAt > 7 * 86400000
    )
      throw Error("创建时间范围必须有效且不超过七天");
    const q: Query = {
      appId: filters.appId.trim(),
      sceneId: filters.sceneId.trim(),
      fromAt,
      toAt,
      limit: 50,
    };
    for (const k of [
      "planId",
      "stage",
      "matchKey",
      "status",
      "resolution",
      "checkId",
      "reasonCode",
      "checkStatus",
    ] as const)
      if (filters[k].trim()) q[k] = filters[k].trim();
    if (filters.reasonCodeMissing) q.reasonCodeMissing = true;
    return q;
  }
  /** 查询结果或分析；聚合失败独立展示，列表仍可查询。 */
  async function load(next = false) {
    if (busy.value) return;
    const cursor =
      next && page.value?.beforeCaseId
        ? {
            beforeCaseId: page.value.beforeCaseId,
            beforeCreatedAt: page.value.beforeCreatedAt,
          }
        : {};
    const id = ++generation;
    busy.value = true;
    error.value = "";
    overviewError.value = "";
    detail.value = null;
    page.value = null;
    if (!next) overview.value = null;
    try {
      const q = query();
      const jobs: Promise<void>[] = [];
      if (section() !== "dashboard")
        jobs.push(
          api
            .list({
              ...q,
              ...cursor,
              findingsOnly:
                section() === "analysis" &&
                !q.checkId &&
                !q.reasonCode &&
                !q.checkStatus &&
                !q.reasonCodeMissing,
            })
            .then((p) => {
              if (id === generation) page.value = p;
            })
            .catch((e) => {
              if (id === generation) error.value = String(e.message || e);
            }),
        );
      if (section() !== "results" && !next)
        jobs.push(
          api
            .overview(q)
            .then((o) => {
              if (id === generation) overview.value = o;
            })
            .catch((e) => {
              if (id === generation)
                overviewError.value = String(e.message || e);
            }),
        );
      await Promise.all(jobs);
    } catch (e) {
      if (id === generation)
        error.value = e instanceof Error ? e.message : String(e);
    } finally {
      if (id === generation) busy.value = false;
    }
  }
  /** 读取当前实例详情，防止快速切换出现另一实例内容。 */
  async function open(caseId: string) {
    if (busy.value) return;
    const id = ++generation;
    busy.value = true;
    error.value = "";
    detail.value = null;
    try {
      const value = await api.detail(caseId);
      if (id === generation) detail.value = value;
    } catch (e) {
      if (id === generation)
        error.value = e instanceof Error ? e.message : String(e);
    } finally {
      if (id === generation) busy.value = false;
    }
  }
  /** 保存处理状态并刷新详情；废弃旧列表/统计，提醒用户重新查询。 */
  async function handle(body: Handling) {
    if (busy.value) return;
    if (!body.note.trim()) {
      error.value = "处理说明不能为空";
      return;
    }
    if (body.resolution === "FIXED" && !body.verifiedCaseId?.trim()) {
      error.value = "已修复必须关联一个通过的重验实例";
      return;
    }
    const id = ++generation;
    busy.value = true;
    error.value = "";
    try {
      await api.handle({ ...body, note: body.note.trim() });
      if (id !== generation) return;
      page.value = null;
      overview.value = null;
      detail.value = null;
      message.value = "处理已保存；重新查询可刷新列表与看板。";
      const value = await api.detail(body.caseId);
      if (id === generation) detail.value = value;
    } catch (e) {
      if (id === generation)
        error.value = e instanceof Error ? e.message : String(e);
    } finally {
      if (id === generation) busy.value = false;
    }
  }
  /** 按异常组下钻，保留应用、场景和时间窗，清除不匹配的人工筛选。 */
  async function drill(g: FailureGroup) {
    filters.planId = g.planId;
    filters.checkId = g.checkId;
    filters.reasonCode = g.reasonCode || "";
    filters.reasonCodeMissing = !g.reasonCode;
    filters.checkStatus = g.status;
    filters.status = "";
    filters.resolution = "";
    await load();
  }
  /** 从状态看板进入结果列表时，由父组件切换入口后使用该筛选。 */
  function statusFilter(status: string) {
    filters.status = status;
  }
  /** 缩短时间窗的快捷入口，查询由用户明确触发。 */
  function recent(hours: number) {
    const n = Date.now();
    filters.from = localInput(n - hours * 3600000);
    filters.to = localInput(n + 60000);
  }
  /** 组件卸载时释放 watcher 与请求。 */
  function dispose() {
    stop();
    invalidate();
  }
  return {
    filters,
    page,
    detail,
    overview,
    busy,
    error,
    overviewError,
    message,
    query,
    load,
    open,
    handle,
    drill,
    statusFilter,
    recent,
    dispose,
  };
}
/** 页面子组件共享的状态接口。 */
export type ObservabilityState = ReturnType<typeof createObservabilityState>;
