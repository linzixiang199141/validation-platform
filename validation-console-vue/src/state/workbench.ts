import {
  computed,
  reactive,
  ref,
  watch,
  type Ref,
  type InjectionKey,
} from "vue";
import { createPlatformApi, type PlatformApi } from "../api/platform";
import type {
  Catalog,
  Design,
  Detail,
  HistoryRow,
  Preview,
  Save,
  Scene,
  SceneKey,
} from "../types";
import { sampleDesign, normalizeDesign } from "../domain/design";
import { clone } from "../shared/json";
import { createQuickSetup } from "../features/onboarding/model";
/** 应用级实例状态，测试可注入 API；不会与原控制台共享页面内存。 */
export function createWorkbench(injected?: PlatformApi) {
  const token = ref("");
  const api = injected || createPlatformApi(() => token.value);
  const catalog = ref<Catalog | null>(null);
  const design = ref<unknown>(sampleDesign()) as Ref<Design>;
  const metadata = reactive({ title: "", owner: "", description: "" });
  const current = ref<Scene | null>(null);
  const savedFingerprint = ref("");
  const preview = ref<Preview | null>(null);
  const previewFingerprint = ref("");
  const busy = ref(false);
  const error = ref("");
  const message = ref("");
  const invalid = reactive(new Set<string>());
  const view = ref<"list" | "editor" | "history" | "runtime" | "onboarding" | "operations" | "notifications">("list");
  const step = ref(0);
  /** 快速向导独立保存原始文本，切换到其他页面时不覆盖已有草稿。 */
  const quickSetup = ref(createQuickSetup());
  /** 向导当前步骤，返回时保留填写进度。 */
  const quickStep = ref(0);
  /** 未生成的向导输入也参与退出页面提示。 */
  const quickDirty = ref(false);
  const rows = ref<Scene[]>([]);
  const next = ref<string | null>(null);
  const filters = reactive({ appId: "", sceneId: "", status: "" });
  const selected = reactive(new Map<string, Scene>());
  const producer = ref("");
  const history = ref<HistoryRow[]>([]);
  const historyScene = ref<Scene | null>(null);
  const historyBefore = ref<number | undefined>();
  const artifact = ref<{
    title: string;
    name: string;
    value: unknown;
    message: string;
  } | null>(null);
  /** JSON 文本错误也参与离开提醒，避免尚未解析的输入被静默丢弃。 */
  const fingerprint = computed(() =>
    JSON.stringify({ design: design.value, metadata }),
  );
  const dirty = computed(
    () => savedFingerprint.value !== fingerprint.value || invalid.size > 0 || quickDirty.value,
  );
  const readOnly = computed(() => current.value?.status === "OFFLINE");
  const canPublish = computed(
    () =>
      !!preview.value?.valid &&
      previewFingerprint.value === JSON.stringify(design.value) &&
      !invalid.size &&
      !readOnly.value,
  );
  /** 任何有效草稿修改都会使旧报告失效；请求返回时仍再次核对快照。 */
  watch(
    () => JSON.stringify(design.value),
    () => {
      preview.value = null;
      previewFingerprint.value = "";
    },
    { flush: "sync" },
  );
  /** 所有管理操作串行执行，错误留在界面，不抛进用户事件循环。 */
  async function run(action: () => Promise<void>) {
    if (busy.value) return;
    busy.value = true;
    error.value = "";
    message.value = "";
    try {
      await action();
    } catch (e) {
      error.value = e instanceof Error ? e.message : String(e);
    } finally {
      busy.value = false;
    }
  }
  function validateInput() {
    if (invalid.size)
      throw Error("请先修复 JSON 输入：" + [...invalid].join("、"));
    if (readOnly.value) throw Error("已下线场景只读，可复制为新场景");
  }
  /** 接受服务端完整响应后固定最新并发序号，仅用于明确的打开/保存/恢复。 */
  function accept(detail: Detail) {
    design.value = normalizeDesign(detail.design);
    current.value = detail.scene;
    Object.assign(metadata, {
      title: detail.scene.title || "",
      owner: detail.scene.owner || "",
      description: detail.scene.description || "",
    });
    invalid.clear();
    savedFingerprint.value = fingerprint.value;
    preview.value = null;
    artifact.value = null;
    view.value = "editor";
  }
  /** 新建与样例载入必须由界面先确认替换；初始数据不代表已经保存。 */
  function loadSample(kind: "limit" | "collection" = "limit", blank = false) {
    design.value = sampleDesign(kind);
    if (blank) {
      design.value.plan.sceneId = "";
      design.value.plan.planId = "";
    }
    current.value = null;
    Object.assign(metadata, { title: "", owner: "", description: "" });
    invalid.clear();
    savedFingerprint.value = "";
    artifact.value = null;
    view.value = "editor";
    step.value = 0;
  }
  function importDesign(value: unknown) {
    design.value = normalizeDesign(value);
    current.value = null;
    Object.assign(metadata, { title: "", owner: "", description: "" });
    savedFingerprint.value = "";
    invalid.clear();
    view.value = "editor";
    step.value = 0;
  }
  /** 保存请求只携带此刻的副本，禁止切换应用/场景后覆盖旧场景。 */
  function saveRequest(): Save {
    validateInput();
    const d = clone(design.value);
    const old = current.value;
    if (old && (old.appId !== d.plan.appId || old.sceneId !== d.plan.sceneId))
      throw Error("已保存场景的应用和场景标识不可修改，请使用复制功能");
    return {
      appId: d.plan.appId,
      sceneId: d.plan.sceneId,
      expectedRevision: old?.revision || 0,
      design: d,
      ...metadata,
    };
  }
  /** 接受向导草稿后立即走真实后端试算；不自动保存或发布。 */
  async function completeOnboarding(value: Design, title: string) {
    importDesign(value);
    metadata.title = title;
    quickStep.value = 0;
    quickSetup.value = createQuickSetup();
    quickDirty.value = false;
    step.value = 3;
    await trial();
  }
  async function connect() {
    await run(async () => {
      catalog.value = await api.catalog();
      message.value = "已连接平台，算子目录已加载";
    });
  }
  async function list(after: string | null = null) {
    await run(async () => {
      const p = await api.list({ ...filters, after, limit: 20 });
      rows.value = p.items;
      next.value = p.next;
      view.value = "list";
      artifact.value = null;
      if (!after) selected.clear();
    });
  }
  async function open(key: SceneKey) {
    await run(async () => {
      accept(await api.get(key));
      step.value = 0;
      message.value = "已读取平台保存的配置";
    });
  }
  async function save() {
    await run(async () => {
      accept(await api.save(saveRequest()));
      message.value = "草稿已保存，尚未改变已发布配置";
    });
  }
  async function trial() {
    await run(async () => {
      validateInput();
      const snapshot = clone(design.value),
        digest = JSON.stringify(snapshot);
      const result = await api.preview(snapshot);
      if (JSON.stringify(design.value) !== digest || invalid.size) {
        message.value = "草稿已变化，本次试算响应已忽略";
        return;
      }
      preview.value = result;
      previewFingerprint.value = digest;
      message.value = result.valid
        ? "配置可执行，请检查每条业务规则结果"
        : "试算发现配置错误";
    });
  }
  /** 发布先保存，再使用返回序号请求平台重新试算并发布，保存失败不会继续。 */
  async function publish() {
    await run(async () => {
      if (!canPublish.value) throw Error("请先对当前草稿完成有效试算");
      const result = await api.save(saveRequest());
      accept(result);
      const published = await api.publish({
        appId: result.scene.appId,
        sceneId: result.scene.sceneId,
        expectedRevision: result.scene.revision,
      });
      accept(published);
      message.value = "已发布。请下载采集配置并在业务 SDK 中加载。";
    });
  }
  async function copyScene(
    row: Scene,
    target: {
      targetAppId: string;
      targetSceneId: string;
      targetPlanId: string;
      title: string;
    },
  ) {
    await run(async () => {
      accept(
        await api.copy({ ...row, expectedRevision: row.revision, ...target }),
      );
      step.value = 0;
      message.value = "已复制为新草稿，请确认生产者和采集点";
    });
  }
  /** 状态更新不覆盖当前本地编辑；随后保存如过期则由服务端返回409。 */
  async function changeState(row: Scene, status: string, note: string) {
    await run(async () => {
      const d = await api.state({
        appId: row.appId,
        sceneId: row.sceneId,
        expectedRevision: row.revision,
        status,
        note,
      });
      rows.value = rows.value.map((r) =>
        r.sceneKey === row.sceneKey ? d.scene : r,
      );
      if (selected.has(row.sceneKey)) selected.set(row.sceneKey, d.scene);
      message.value = "平台接收状态已更新，SDK 本地配置未自动改变";
    });
  }
  async function showHistory(key: SceneKey, before?: number) {
    await run(async () => {
      const [d, h] = await Promise.all([
        api.get(key),
        api.history({
          appId: key.appId,
          sceneId: key.sceneId,
          limit: 20,
          ...(before ? { before } : {}),
        }),
      ]);
      historyScene.value = d.scene;
      history.value = h;
      historyBefore.value =
        h.length === 20 ? h[h.length - 1].revision : undefined;
      view.value = "history";
      artifact.value = null;
    });
  }
  async function inspectHistory(revision: number) {
    await run(async () => {
      const s = historyScene.value!;
      const h = await api.historical({
        appId: s.appId,
        sceneId: s.sceneId,
        historyRevision: revision,
      });
      artifact.value = {
        title: "历史设计 · " + revision,
        name: "historical-design-" + revision + ".json",
        value: h.design,
        message: "历史内容只读，恢复后仍需单独发布",
      };
    });
  }
  async function restore(revision: number) {
    await run(async () => {
      const s = historyScene.value!;
      accept(
        await api.restore({
          appId: s.appId,
          sceneId: s.sceneId,
          expectedRevision: s.revision,
          historyRevision: revision,
        }),
      );
      step.value = 0;
      message.value = "历史已恢复到草稿，未改变已发布配置";
    });
  }
  /** 读取冻结产物，绝不把当前编辑中的内容当成已发布结果下载。 */
  async function downloadPublished(keys: SceneKey[]) {
    await run(async () => {
      if (!keys.length) throw Error("请选择已发布场景");
      const a = await api.download(keys, producer.value.trim());
      artifact.value = {
        title: "已发布采集配置",
        name: "reconcile.json",
        value: a.reconcile,
        message: a.message,
      };
    });
  }
  async function viewPlan(key: SceneKey) {
    await run(async () => {
      artifact.value = {
        title: "已发布平台规则",
        name: "plan.json",
        value: await api.plan(key),
        message: "规则在平台执行，业务 SDK 加载采集配置",
      };
    });
  }
  function setInvalid(key: string, bad: boolean) {
    if (bad) invalid.add(key);
    else invalid.delete(key);
  }
  return {
    token,
    catalog,
    design,
    metadata,
    current,
    preview,
    busy,
    error,
    message,
    invalid,
    view,
    step,
    quickSetup,
    quickStep,
    quickDirty,
    completeOnboarding,
    rows,
    next,
    filters,
    selected,
    producer,
    history,
    historyScene,
    historyBefore,
    artifact,
    dirty,
    readOnly,
    canPublish,
    run,
    accept,
    loadSample,
    importDesign,
    saveRequest,
    connect,
    list,
    open,
    save,
    trial,
    publish,
    copyScene,
    changeState,
    showHistory,
    inspectHistory,
    restore,
    downloadPublished,
    viewPlan,
    setInvalid,
  };
}
export type Workbench = ReturnType<typeof createWorkbench>;
export const WorkbenchKey: InjectionKey<Workbench> = Symbol(
  "validation-vue-workbench",
);
