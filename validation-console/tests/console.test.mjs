import { test, beforeEach } from "node:test";
import assert from "node:assert/strict";
import {
  copy,
  getAt,
  parseSample,
} from "../src/main/resources/console-assets/src/shared/json.js";
import {
  state,
  dirty,
  assertEditable,
} from "../src/main/resources/console-assets/src/core/state.js";
import { installRenderer } from "../src/main/resources/console-assets/src/core/render-channel.js";
import {
  demo,
  collectionDemo,
} from "../src/main/resources/console-assets/src/features/templates/limit.js";
import {
  management,
  resetManaged,
  acceptDetail,
  saveRequest,
} from "../src/main/resources/console-assets/src/features/management/state.js";
import { saveManaged } from "../src/main/resources/console-assets/src/features/management/actions.js";
import { publishManaged } from "../src/main/resources/console-assets/src/features/preview/publish.js";
import { preview } from "../src/main/resources/console-assets/src/features/preview/actions.js";
import { sceneApi } from "../src/main/resources/console-assets/src/api/scenes.js";
import { post } from "../src/main/resources/console-assets/src/core/http.js";
import { toast } from "../src/main/resources/console-assets/src/shared/dom.js";

/** 测试只替换浏览器IO，不替换采集设计、管理状态及发布编排逻辑。 */
let notice;
beforeEach(() => {
  notice = { textContent: "", hidden: true };
  globalThis.document = { querySelector: () => notice };
  globalThis.confirm = () => true;
  installRenderer(
    () => {},
    () => {},
  );
  Object.assign(state, {
    design: demo(),
    catalog: { operators: [] },
    token: "test-token",
    preview: null,
    revision: 0,
    busy: false,
    invalid: new Map(),
  });
  resetManaged();
});
function response(value, status = 200) {
  return { ok: status < 400, status, json: async () => value };
}
function saved(design, revision = 1) {
  return {
    scene: {
      appId: design.plan.appId,
      sceneId: design.plan.sceneId,
      revision,
      status: "DRAFT",
    },
    design: copy(design),
    unpublishedChanges: true,
  };
}
function clearToast() {
  clearTimeout(toast.timer);
}

test("JSON Pointer转义和金额/大整数精度保护在拆分后保留", () => {
  assert.equal(getAt({ "a/b": { "~key": [5] } }, "/a~1b/~0key/0"), 5);
  assert.throws(() => parseSample('{"amount":1.23}'), /JSON 字符串/);
  assert.throws(() => parseSample('{"id":9007199254740993}'), /JSON 字符串/);
  assert.equal(parseSample('{"amount":"1.23"}').amount, "1.23");
});
test("模板之间及保存请求与当前草稿不共享可变字段", () => {
  const first = demo(),
    second = demo();
  first.points[0].sample.result.allowed = false;
  assert.equal(second.points[0].sample.result.allowed, true);
  assert.equal(collectionDemo().plan.checks[0].checkId, "LIMIT_ITEMS_EQUAL");
  acceptDetail(saved(second, 9));
  const request = saveRequest();
  request.design.points[0].binding.side = "OTHER";
  assert.equal(state.design.points[0].binding.side, "BASELINE");
  assert.equal(request.expectedRevision, 9);
});
test("编辑使旧试算失效，非法JSON阻止提交", () => {
  acceptDetail(saved(demo()));
  state.preview = { valid: true };
  dirty();
  assert.equal(state.preview, null);
  assert.notEqual(management.savedRevision, state.revision);
  state.invalid.set("样例", {});
  assert.throws(assertEditable, /修复 JSON/);
});
test("管理API只通过统一HTTP客户端发送身份及明确请求体", async () => {
  let sent;
  globalThis.fetch = async (url, options) => {
    sent = { url, options };
    return response({ items: [] });
  };
  await sceneApi.list({ appId: "trade-source" });
  assert.equal(sent.url, "/designer/scenes/list");
  assert.equal(sent.options.headers.Authorization, "Bearer test-token");
  assert.deepEqual(JSON.parse(sent.options.body), { appId: "trade-source" });
  globalThis.fetch = async () => response({ error: "无权访问" }, 403);
  await assert.rejects(post("/designer/scenes/list", {}), /无权访问/);
});
test("保存冲突保留本地编辑内容与服务器序号，解除busy", async () => {
  acceptDetail(saved(demo(), 5));
  state.design.sampleRate = 0.7;
  dirty();
  globalThis.fetch = async () => response({ error: "场景已被修改" }, 409);
  await saveManaged();
  assert.equal(state.design.sampleRate, 0.7);
  assert.equal(management.detail.scene.revision, 5);
  assert.equal(state.busy, false);
  assert.match(notice.textContent, /已被修改/);
  clearToast();
});
test("发布先保存再携带返回序号发布，不继续使用旧序号", async () => {
  state.preview = { valid: true };
  const calls = [];
  globalThis.fetch = async (url, options) => {
    const body = JSON.parse(options.body);
    calls.push({ url, body });
    return response(saved(state.design, url.endsWith("/save") ? 7 : 8));
  };
  await publishManaged();
  assert.deepEqual(
    calls.map((c) => c.url),
    ["/designer/scenes/save", "/designer/scenes/publish"],
  );
  assert.equal(calls[1].body.expectedRevision, 7);
  assert.equal(management.detail.scene.revision, 8);
  assert.equal(state.busy, false);
  clearToast();
});
test("保存失败不发起发布，用户编辑留在当前页面状态", async () => {
  state.preview = { valid: true };
  const calls = [];
  globalThis.fetch = async (url) => {
    calls.push(url);
    return response({ error: "并发冲突" }, 409);
  };
  await publishManaged();
  assert.deepEqual(calls, ["/designer/scenes/save"]);
  assert.equal(management.detail, null);
  assert.equal(state.busy, false);
  clearToast();
});
test("试算过期响应不能重新启用旧发布内容", async () => {
  let complete;
  globalThis.fetch = () => new Promise((resolve) => (complete = resolve));
  const pending = preview();
  dirty();
  complete(response({ valid: true, plan: {} }));
  await pending;
  assert.equal(state.preview, null);
  assert.equal(state.busy, false);
  assert.match(notice.textContent, /丢弃旧试算结果/);
  clearToast();
});
