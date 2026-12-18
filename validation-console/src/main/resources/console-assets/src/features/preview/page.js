import { button, el, panel, toast } from "../../shared/dom.js";
import { choose, field, jsonInput, textInput } from "../../shared/forms.js";
import { dirty, state } from "../../core/state.js";
import { render } from "../../core/render-channel.js";
import { copy } from "../../shared/json.js";
import { preview } from "./actions.js";
import { describe } from "../rules/expression.js";
import { download } from "../../shared/files.js";
import { publishManaged } from "./publish.js";

/** 测试向量、标准检查结果、计算轨迹与生成物预览。 */
/** 样例组支持逐规则期望状态，异常用例能验证规则确实识别差异。 */
function fixtureEditor(f, i) {
  const card = el(
    "fieldset",
    {},
    el("legend", {}, "附加样例 " + (i + 1)),
    field(
      "样例名称",
      textInput(f.name, (v) => (f.name = v)),
    ),
  );
  Object.entries(f.samples).forEach(([side, sample]) =>
    card.append(
      field(
        side + " 采集样例",
        jsonInput(
          sample,
          (v) => (f.samples[side] = v),
          "附加样例 " + i + " " + side,
          true,
        ),
      ),
    ),
  );
  state.design.plan.checks.forEach((c) =>
    card.append(
      field(
        c.checkId + " 预期检查状态",
        choose(
          f.expected[c.checkId] || "NONE",
          [
            { value: "NONE", label: "只展示，不断言预期" },
            "PASS",
            "FAIL",
            "UNCOMPARABLE",
            "SKIP",
          ],
          (v) => {
            if (v === "NONE") delete f.expected[c.checkId];
            else f.expected[c.checkId] = v;
          },
        ),
      ),
    ),
  );
  card.append(
    button(
      "删除样例",
      () => {
        dirty();
        state.design.fixtures.splice(i, 1);
        state.invalid.clear();
        render();
      },
      "compact danger",
    ),
  );
  return card;
}

/** 试算输出清晰区分配置有效、规则通过、差异和未执行的外部规则。 */
function previewPage(main) {
  const d = state.design;
  const f = panel("样例验证");
  f.append(
    el(
      "p",
      {},
      "默认使用每个采集点的样例。可以添加正常、边界、差异及缺失依据的测试向量。",
    ),
  );
  d.fixtures.forEach((x, i) => f.append(fixtureEditor(x, i)));
  f.append(
    button("＋ 添加样例组", () => {
      if (d.fixtures.length >= 9) return toast("最多 9 组附加样例");
      dirty();
      const samples = {};
      d.points.forEach((p) => (samples[p.binding.side] = copy(p.sample)));
      d.fixtures.push({
        name: "样例 " + (d.fixtures.length + 1),
        samples,
        expected: {},
      });
      render();
    }),
    el(
      "div",
      { class: "actions" },
      el(
        "button",
        { class: "primary", disabled: state.busy, onclick: preview },
        state.busy ? "正在执行…" : "生成配置并试算",
      ),
    ),
  );
  main.append(f);
  const p = state.preview;
  if (!p) {
    main.append(
      panel(
        "生成物与试算报告",
        el(
          "div",
          { class: "empty" },
          "完成配置后执行试算。修改任何配置都会使旧试算失效。",
        ),
      ),
    );
    return;
  }
  main.append(
    panel(
      "配置检查",
      el(
        "div",
        { class: "callout " + (p.valid ? "success" : "error") },
        p.valid
          ? "配置可执行；请分别查看业务检查结果。"
          : "配置未通过，不能发布。",
      ),
      p.errors.map((e) => el("div", { class: "callout error" }, e)),
      p.warnings.map((w) => el("div", { class: "callout warn" }, w)),
    ),
  );
  p.trials.forEach((t) => {
    const card = panel("试算 · " + t.name);
    card.append(
      el(
        "details",
        {},
        el("summary", {}, "查看关联键与采集快照"),
        el(
          "pre",
          { class: "code" },
          JSON.stringify(
            { matchKeys: t.matchKeys, results: t.results },
            null,
            2,
          ),
        ),
      ),
    );
    if (!t.checks.length)
      card.append(
        el(
          "p",
          {},
          d.plan.validationType === "OBSERVE_ONLY"
            ? "仅观测，不执行质量规则。"
            : "本组未执行检查；请查看错误或外部执行提示。",
        ),
      );
    t.checks.forEach((c) => {
      card.append(
        el(
          "div",
          { class: "panel-title" },
          el("strong", {}, c.checkId),
          el("span", { class: "status " + c.status }, c.status),
        ),
        el(
          "div",
          { class: "split" },
          el(
            "div",
            {},
            el("h3", {}, "实际值"),
            el(
              "pre",
              { class: "code" },
              JSON.stringify(c.actual, null, 2) ?? "—",
            ),
          ),
          el(
            "div",
            {},
            el("h3", {}, "期望值"),
            el(
              "pre",
              { class: "code" },
              JSON.stringify(c.expected, null, 2) ?? "—",
            ),
          ),
        ),
        el(
          "p",
          { class: "hint" },
          c.reasonCode + (c.message ? " · " + c.message : ""),
        ),
      );
      if (t.traces[c.checkId]?.length)
        card.append(
          el(
            "details",
            {},
            el("summary", {}, "展开取值与计算过程"),
            el(
              "div",
              { class: "overflow" },
              el(
                "table",
                {},
                el(
                  "thead",
                  {},
                  el(
                    "tr",
                    {},
                    ["位置", "表达式", "计算值"].map((v) => el("th", {}, v)),
                  ),
                ),
                el(
                  "tbody",
                  {},
                  t.traces[c.checkId].map((s) =>
                    el(
                      "tr",
                      {},
                      el("td", {}, s.location),
                      el("td", {}, describe(s.expression)),
                      el("td", {}, s.error || JSON.stringify(s.value)),
                    ),
                  ),
                ),
              ),
            ),
          ),
        );
    });
    main.append(card);
  });
  main.append(
    panel(
      "生成配置与发布",
      el(
        "div",
        { class: "actions" },
        el(
          "button",
          {
            disabled: !p.valid,
            onclick: () => download("reconcile.json", p.reconcile),
          },
          "下载试算 reconcile.json（未发布）",
        ),
        el(
          "button",
          { disabled: !p.valid, onclick: () => download("plan.json", p.plan) },
          "下载试算 plan.json（未发布）",
        ),
        el(
          "button",
          {
            id: "publish-plan",
            class: "primary",
            disabled: !p.valid || state.busy,
            onclick: publishManaged,
          },
          "发布规则到平台",
        ),
      ),
      el(
        "p",
        { class: "hint" },
        "发布会同时保存采集配置、规则计划和历史。这里展示的是当前试算生成物；已发布内容请从场景列表下载。SDK 仍需手动更新本地配置。",
      ),
      el(
        "details",
        {},
        el("summary", {}, "采集配置预览"),
        el("pre", { class: "code" }, JSON.stringify(p.reconcile, null, 2)),
      ),
      el(
        "details",
        {},
        el("summary", {}, "平台规则预览"),
        el("pre", { class: "code" }, JSON.stringify(p.plan, null, 2)),
      ),
    ),
  );
}

export { fixtureEditor, previewPage };
