import { describe, it, expect, vi } from "vitest";
import { ref } from "vue";
import { mount, flushPromises } from "@vue/test-utils";
import { createObservabilityState } from "../src/features/observability/state";
import {
  createObservabilityApi,
  type ObservabilityApi,
} from "../src/features/observability/api";
import type {
  Detail,
  Page,
  Overview,
  Section,
} from "../src/features/observability/types";
import CaseDetail from "../src/features/observability/CaseDetail.vue";
import Dashboard from "../src/features/observability/Dashboard.vue";
import ObservabilityPage from "../src/features/observability/ObservabilityPage.vue";
/** 受控接口替身，验证真实页面状态对异步结果的处理。 */
function api(): ObservabilityApi {
  return {
    list: vi.fn(),
    detail: vi.fn(),
    overview: vi.fn(),
    handle: vi.fn(),
    cancel: vi.fn(),
  };
}
/** 一份实际/预期不同的单边详情。 */
function detail(): Detail {
  return {
    summary: {
      caseId: "a".repeat(64),
      appId: "trade-source",
      sceneId: "LIMIT_CHECK",
      planId: "p",
      runId: "run",
      stage: "CALCULATION",
      matchKey: "key",
      validationType: "SINGLE_VALIDATE",
      status: "DIFF",
      createdAt: 1,
      updatedAt: 2,
      deadlineAt: 3,
      resolution: "OPEN",
      owner: null,
    },
    instance: {
      plan: {
        sources: { CANDIDATE: "trade-source" },
        checks: [{ checkId: "LIMIT", required: true }],
      },
      results: {
        CANDIDATE: {
          result: { decision: "PASS" },
          observedAt: 1,
          side: "CANDIDATE",
          eventId: "e",
        },
      },
      tasks: {
        t: {
          status: "DONE",
          task: { taskId: "t", executorRef: "platform", deadlineAt: 3 },
          report: {
            checks: [
              {
                checkId: "LIMIT",
                status: "FAIL",
                reasonCode: "BOUNDARY",
                expected: "REJECT",
                actual: "PASS",
              },
            ],
          },
        },
      },
    },
    finding: { status: "DIFF", resolution: "OPEN", history: [], updatedAt: 2 },
    canHandle: true,
  };
}
/** 空看板分母为零，不能显示通过率或伪造 0% 差异率。 */
function overview(): Overview {
  return {
    generatedAt: 1,
    fromAt: 1,
    toAt: 2,
    total: 0,
    compared: 0,
    differenceRate: null,
    statuses: {},
    validationTypes: {},
    resolutions: {},
    buckets: [],
    failures: [],
  };
}
/** 空实例页面。 */
const empty: Page = { rows: [], beforeCaseId: null, beforeCreatedAt: null };
describe("结果工作区", () => {
  it("身份切换后丢弃旧请求，并立即清空旧数据", async () => {
    const token = ref("first");
    const a = api();
    let resolve!: (p: Page) => void;
    vi.mocked(a.list).mockImplementation(
      () => new Promise((r) => (resolve = r)),
    );
    const s = createObservabilityState(
      () => token.value,
      () => "results",
      { appId: "app", sceneId: "scene" },
      a,
    );
    const work = s.load();
    token.value = "second";
    resolve({
      rows: [detail().summary],
      beforeCaseId: null,
      beforeCreatedAt: null,
    });
    await work;
    expect(s.page.value).toBeNull();
    expect(s.busy.value).toBe(false);
    expect(a.cancel).toHaveBeenCalled();
    s.dispose();
  });
  it("统计超限不影响异常列表，修改筛选清除旧页面", async () => {
    const a = api();
    vi.mocked(a.list).mockResolvedValue(empty);
    vi.mocked(a.overview).mockRejectedValue(Error("超过5000条"));
    const s = createObservabilityState(
      () => "token",
      () => "analysis",
      { appId: "app", sceneId: "scene" },
      a,
    );
    await s.load();
    expect(s.page.value?.rows).toEqual([]);
    expect(s.overviewError.value).toContain("5000");
    expect(s.error.value).toBe("");
    s.filters.sceneId = "another";
    expect(s.page.value).toBeNull();
    expect(s.overviewError.value).toBe("");
    s.dispose();
  });
  it("下一页携带二元游标，改筛选不会复用旧游标", async () => {
    const a = api();
    vi.mocked(a.list).mockResolvedValue({
      rows: [],
      beforeCreatedAt: 10,
      beforeCaseId: "a".repeat(64),
    });
    const s = createObservabilityState(
      () => "token",
      () => "results",
      { appId: "app", sceneId: "scene" },
      a,
    );
    await s.load();
    await s.load(true);
    expect(vi.mocked(a.list).mock.calls[1][0].beforeCreatedAt).toBe(10);
    s.filters.status = "DIFF";
    await s.load();
    expect(vi.mocked(a.list).mock.calls[2][0].beforeCreatedAt).toBeUndefined();
    s.dispose();
  });
  it("处理说明和重验实例必填；成功后重新读取事实并废弃旧统计", async () => {
    const a = api();
    vi.mocked(a.handle).mockResolvedValue({});
    vi.mocked(a.detail).mockResolvedValue(detail());
    const s = createObservabilityState(
      () => "token",
      () => "results",
      { appId: "app", sceneId: "scene" },
      a,
    );
    await s.handle({ caseId: "case", resolution: "FIXED", note: "" });
    expect(a.handle).not.toHaveBeenCalled();
    await s.handle({ caseId: "case", resolution: "FIXED", note: "fix" });
    expect(s.error.value).toContain("重验");
    await s.handle({
      caseId: "case",
      resolution: "FIXED",
      note: "fix",
      verifiedCaseId: "new",
    });
    expect(a.handle).toHaveBeenCalledOnce();
    expect(a.detail).toHaveBeenCalledWith("case");
    s.dispose();
  });
  it("详情展示单侧与实际预期，不伪造 BASELINE；只读身份无法提交", async () => {
    const wrapper = mount(CaseDetail, {
      props: { detail: detail(), busy: false },
    });
    expect(wrapper.text()).toContain("预期值 expected");
    expect(wrapper.text()).toContain('"REJECT"');
    expect(wrapper.text()).toContain('"PASS"');
    expect(wrapper.text()).not.toContain("BASELINE");
    await wrapper.get("select").setValue("FIXED");
    expect(wrapper.get("input").attributes("required")).toBeDefined();
    await wrapper.setProps({ detail: { ...detail(), canHandle: false } });
    expect(wrapper.get("fieldset").attributes("disabled")).toBeDefined();
    wrapper.unmount();
  });
  it("空看板显示无样本，状态卡片能下钻", async () => {
    const wrapper = mount(Dashboard, {
      props: { data: overview(), busy: false },
    });
    expect(wrapper.text()).toContain("不代表质量已经通过");
    expect(wrapper.text()).not.toContain("0.00%");
    await wrapper
      .findAll("button")
      .find((b) => b.text().includes("存在差异"))!
      .trigger("click");
    expect(wrapper.emitted("status")?.[0]).toEqual(["DIFF"]);
    wrapper.unmount();
  });
  it("缺少原因码的分组下钻保留缺值条件", async () => {
    const a = api();
    vi.mocked(a.list).mockResolvedValue(empty);
    vi.mocked(a.overview).mockResolvedValue(overview());
    const s = createObservabilityState(
      () => "token",
      () => "analysis",
      { appId: "app", sceneId: "scene" },
      a,
    );
    await s.drill({
      planId: "p",
      checkId: "rule",
      reasonCode: null,
      status: "ERROR",
      required: true,
      cases: 1,
      checks: 1,
    });
    expect(vi.mocked(a.list).mock.calls[0][0]).toMatchObject({
      reasonCodeMissing: true,
      checkId: "rule",
      findingsOnly: false,
    });
    s.dispose();
  });
  it("接口使用真实路径、认证和处理协议", async () => {
    const transport = vi
      .fn()
      .mockResolvedValue({
        ok: true,
        status: 200,
        text: async () => JSON.stringify(empty),
      });
    const a = createObservabilityApi(() => " token ", transport);
    await a.detail("id");
    await a.handle({ caseId: "id", resolution: "OPEN", note: "note" });
    expect(transport.mock.calls[0][0]).toBe("/observability/detail");
    expect(JSON.parse(transport.mock.calls[0][1].body)).toEqual({ id: "id" });
    expect(transport.mock.calls[0][1].headers.Authorization).toBe(
      "Bearer token",
    );
    expect(transport.mock.calls[1][0]).toBe("/findings/handle");
  });
  it("挂载完整页面，主动查询平台后渲染结果", async () => {
    const fetch = vi
      .fn()
      .mockResolvedValue({
        ok: true,
        status: 200,
        text: async () =>
          JSON.stringify({
            rows: [detail().summary],
            beforeCaseId: null,
            beforeCreatedAt: null,
          }),
      });
    vi.stubGlobal("fetch", fetch);
    const wrapper = mount(ObservabilityPage, {
      props: {
        token: "token",
        section: "results",
        appId: "trade-source",
        sceneId: "LIMIT_CHECK",
      },
    });
    try {
      expect(fetch).not.toHaveBeenCalled();
      await wrapper.get("form").trigger("submit");
      await flushPromises();
      expect(wrapper.text()).toContain("存在差异");
      expect(wrapper.text()).toContain("本页 1 条");
    } finally {
      wrapper.unmount();
      vi.unstubAllGlobals();
    }
  });
});
