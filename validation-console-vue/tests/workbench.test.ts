import { describe, expect, it, vi } from "vitest";
import { createWorkbench } from "../src/state/workbench";
import { createPlatformApi, type PlatformApi } from "../src/api/platform";
import { sampleDesign } from "../src/domain/design";
import { clone, getAt, fieldPaths, parseJson } from "../src/shared/json";
import type { Detail, Preview, Scene } from "../src/types";
/** 使用真实状态层和明确的接口替身验证保存、并发和发布顺序。 */
function detail(revision = 1): Detail {
  return {
    scene: {
      sceneKey: "key",
      appId: "trade-source",
      sceneId: "LIMIT_CHECK",
      revision,
      status: "DRAFT",
      title: "限额限次",
      owner: "",
      description: "",
      updatedAt: 0,
    },
    design: sampleDesign(),
    unpublishedChanges: true,
  };
}
function preview(): Preview {
  return {
    valid: true,
    reconcile: {},
    plan: sampleDesign().plan,
    digest: "test",
    warnings: [],
    errors: [],
    trials: [],
  };
}
function mockApi() {
  return {
    catalog: vi.fn(),
    list: vi.fn(),
    get: vi.fn(),
    save: vi.fn(),
    publish: vi.fn(),
    copy: vi.fn(),
    state: vi.fn(),
    history: vi.fn(),
    historical: vi.fn(),
    restore: vi.fn(),
    download: vi.fn(),
    plan: vi.fn(),
    preview: vi.fn(),
  } satisfies PlatformApi;
}
describe("Vue 工作台管理流程", () => {
  it("保存使用不可变副本并携带已读取序号", () => {
    const w = createWorkbench(mockApi());
    w.accept(detail(8));
    const request = w.saveRequest();
    w.design.value.points[0].binding.side = "CHANGED";
    expect(request.design.points[0].binding.side).toBe("BASELINE");
    expect(request.expectedRevision).toBe(8);
  });
  it("保存冲突保留本地编辑与旧序号，释放操作锁", async () => {
    const api = mockApi();
    api.save.mockRejectedValue(Error("409 conflict"));
    const w = createWorkbench(api);
    w.accept(detail(8));
    w.design.value.plan.planId = "edited";
    await w.save();
    expect(w.design.value.plan.planId).toBe("edited");
    expect(w.current.value?.revision).toBe(8);
    expect(w.error.value).toContain("409");
    expect(w.busy.value).toBe(false);
  });
  it("发布先保存，再携带新的并发序号；原始试算不直接冒充发布", async () => {
    const api = mockApi();
    api.preview.mockResolvedValue(preview());
    api.save.mockResolvedValue(detail(9));
    api.publish.mockResolvedValue(detail(10));
    const w = createWorkbench(api);
    w.accept(detail(8));
    await w.trial();
    await w.publish();
    expect(api.save).toHaveBeenCalledTimes(1);
    expect(api.publish).toHaveBeenCalledWith({
      appId: "trade-source",
      sceneId: "LIMIT_CHECK",
      expectedRevision: 9,
    });
    expect(api.save.mock.invocationCallOrder[0]).toBeLessThan(
      api.publish.mock.invocationCallOrder[0],
    );
    expect(w.current.value?.revision).toBe(10);
  });
  it("保存失败阻止发布，并保留草稿", async () => {
    const api = mockApi();
    api.preview.mockResolvedValue(preview());
    api.save.mockRejectedValue(Error("save failed"));
    const w = createWorkbench(api);
    w.accept(detail());
    await w.trial();
    await w.publish();
    expect(api.publish).not.toHaveBeenCalled();
    expect(w.error.value).toBe("save failed");
  });
  it("修改规则使旧试算失效；无效JSON不允许发布", async () => {
    const api = mockApi();
    api.preview.mockResolvedValue(preview());
    const w = createWorkbench(api);
    await w.trial();
    expect(w.canPublish.value).toBe(true);
    w.setInvalid("sample", true);
    expect(w.canPublish.value).toBe(false);
    w.setInvalid("sample", false);
    w.design.value.plan.checks[0].required = false;
    expect(w.preview.value).toBe(null);
    expect(w.canPublish.value).toBe(false);
  });
  it("慢试算返回时若草稿已变化则忽略旧报告", async () => {
    const api = mockApi();
    let resolve!: (p: Preview) => void;
    api.preview.mockReturnValue(new Promise((r) => (resolve = r)));
    const w = createWorkbench(api);
    const pending = w.trial();
    w.design.value.sampleRate = 0.3;
    resolve(preview());
    await pending;
    expect(w.preview.value).toBe(null);
    expect(w.message.value).toContain("已忽略");
  });
  it("发布失败保留已成功保存的新序号，便于查询与重试", async () => {
    const api = mockApi();
    api.preview.mockResolvedValue(preview());
    api.save.mockResolvedValue(detail(9));
    api.publish.mockRejectedValue(Error("publish failed"));
    const w = createWorkbench(api);
    w.accept(detail(8));
    await w.trial();
    await w.publish();
    expect(w.current.value?.revision).toBe(9);
    expect(w.error.value).toBe("publish failed");
  });
  it("列表状态更新不覆盖当前未保存草稿", async () => {
    const api = mockApi();
    const saved = detail(9);
    saved.scene.status = "PAUSED";
    api.state.mockResolvedValue(saved);
    const w = createWorkbench(api);
    w.accept(detail(8));
    w.design.value.plan.planId = "local-edit";
    w.rows.value = [clone(w.current.value!)];
    await w.changeState(w.rows.value[0], "PAUSED", "test");
    expect(w.rows.value[0].status).toBe("PAUSED");
    expect(w.design.value.plan.planId).toBe("local-edit");
    expect(w.current.value?.revision).toBe(8);
  });
  it("读取已发布配置只使用冻结产物，不使用当前草稿", async () => {
    const api = mockApi();
    api.download.mockResolvedValue({
      reconcile: { sampleRate: 0 },
      scenes: [],
      message: "apply manually",
    });
    const w = createWorkbench(api);
    w.design.value.sampleRate = 1;
    await w.downloadPublished([
      { appId: "trade-source", sceneId: "LIMIT_CHECK" },
    ]);
    expect(w.artifact.value?.value).toEqual({ sampleRate: 0 });
    expect(w.design.value.sampleRate).toBe(1);
  });
  it("下线场景不能保存", async () => {
    const api = mockApi();
    const d = detail();
    d.scene.status = "OFFLINE";
    const w = createWorkbench(api);
    w.accept(d);
    await w.save();
    expect(api.save).not.toHaveBeenCalled();
    expect(w.error.value).toContain("只读");
  });
});
describe("数据与接口边界", () => {
  it("JSON Pointer转义、数组和自身属性读取", () => {
    const data = { "a/b": { "~key": [1, 2] } };
    expect(getAt(data, "/a~1b/~0key/1")).toBe(2);
    expect(fieldPaths(data)).toContain("/a~1b/~0key/1");
    expect(getAt({}, "/toString")).toBeUndefined();
  });
  it("大整数需要字符串，样例克隆互不影响", () => {
    expect(() => parseJson('{"id":9007199254740993}')).toThrow("大整数");
    expect(parseJson('{"id":"9007199254740993"}')).toEqual({
      id: "9007199254740993",
    });
    const a = sampleDesign();
    a.plan.checks.length = 0;
    expect(sampleDesign().plan.checks).toHaveLength(4);
  });
  it("API采用同源POST和内存令牌，409返回明确冲突提示", async () => {
    const fetcher = vi
      .fn()
      .mockResolvedValue(new Response('{"error":"conflict"}', { status: 409 }));
    const api = createPlatformApi(() => "secret", fetcher);
    await expect(api.get({ appId: "a", sceneId: "b" })).rejects.toThrow(
      "本地编辑已保留",
    );
    expect(fetcher.mock.calls[0][0]).toBe("/designer/scenes/get");
    expect(fetcher.mock.calls[0][1].headers.Authorization).toBe(
      "Bearer secret",
    );
    expect(fetcher.mock.calls[0][1].method).toBe("POST");
  });
});

it("严格接口只接受场景定位字段，列表摘要额外字段不会上送", async () => {
  const transport = vi
    .fn()
    .mockImplementation(async () => new Response("{}", { status: 200 }));
  const api = createPlatformApi(() => "token", transport);
  const row = detail().scene;
  await api.get(row);
  expect(JSON.parse(transport.mock.calls[0][1].body)).toEqual({
    appId: row.appId,
    sceneId: row.sceneId,
  });
  await api.download([row]);
  expect(JSON.parse(transport.mock.calls[1][1].body).scenes).toEqual([
    { appId: row.appId, sceneId: row.sceneId },
  ]);
  await api.history({ ...row, limit: 20 });
  expect(JSON.parse(transport.mock.calls[2][1].body)).toEqual({
    appId: row.appId,
    sceneId: row.sceneId,
    limit: 20,
  });
});
