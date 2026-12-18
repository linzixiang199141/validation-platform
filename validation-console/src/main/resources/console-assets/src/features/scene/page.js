import { dirty, state } from "../../core/state.js";
import { demo, limitRule } from "../templates/limit.js";
import { button, el, panel, toast } from "../../shared/dom.js";
import { choose, field, numberInput, textInput } from "../../shared/forms.js";
import { labels } from "../../core/labels.js";
import { defaultParams } from "../rules/factories.js";
import { render } from "../../core/render-channel.js";

/** 场景验证类型、身份与执行器设置。 */
/** 场景类型改变时显式移除不再适用的数据侧/规则，避免隐式拼装单边与双边。 */
function changeType(value) {
  const d = state.design;
  d.plan.validationType = value;
  if (value === "SINGLE_VALIDATE") {
    d.points = d.points.filter((p) => p.binding.side === "CANDIDATE");
    if (!d.points.length) d.points = [demo().points[1]];
    d.plan.checks = d.plan.checks.filter(
      (c) => !JSON.stringify(c).includes("/BASELINE/"),
    );
    d.fixtures = [];
  }
  if (value === "PAIR_COMPARE" && d.points.length < 2)
    d.points.unshift(demo().points[0]);
  if (value === "OBSERVE_ONLY") d.plan.checks = [];
  if (value !== "OBSERVE_ONLY" && !d.plan.checks.length)
    d.plan.checks = [limitRule("times")];
  state.invalid.clear();
  toast("类型已切换，请核对数据侧、规则和附加样例");
}

/** 场景级设置和共享执行器配置。 */
function scenePage(main) {
  const d = state.design,
    p = d.plan;
  main.append(
    panel(
      "验证目标",
      el(
        "div",
        { class: "grid three" },
        field(
          "ValidationType",
          choose(
            p.validationType,
            ["PAIR_COMPARE", "SINGLE_VALIDATE", "OBSERVE_ONLY"],
            changeType,
          ),
        ),
        field(
          "应用 / 租户",
          textInput(p.appId, (v) => (p.appId = v), {
            "data-identity": "appId",
          }),
        ),
        field(
          "场景标识",
          textInput(p.sceneId, (v) => (p.sceneId = v), {
            "data-identity": "sceneId",
          }),
        ),
        field(
          "规则计划标识",
          textInput(p.planId, (v) => (p.planId = v)),
          "已发布计划不可原地覆盖",
        ),
        field(
          "数据到齐等待时间（毫秒）",
          numberInput(
            p.evidenceTimeoutMs,
            (v) => (p.evidenceTimeoutMs = v),
            1,
            604800000,
          ),
        ),
        field(
          "数据阶段",
          textInput(d.stage, (v) => (d.stage = v)),
        ),
      ),
      el(
        "div",
        { class: "callout" },
        "ValidationType 决定数据侧；RuleMode 描述每项判断；ExecutorType 决定执行方式。三个维度分别配置。",
      ),
    ),
  );
  if (p.validationType === "OBSERVE_ONLY") {
    main.append(
      panel(
        "仅观测",
        el("p", {}, "只生成采集配置并登记场景，不配置规则，不宣称质量通过。"),
      ),
    );
    return;
  }
  const card = panel("执行方式");
  Object.entries(p.executors).forEach(([ref, e]) => {
    const options = [
      "BUILTIN",
      "SCRIPT",
      "EXTENSION",
      "RPC",
      "REMOTE",
      "ROCKETMQ",
    ].map((type) => ({
      value: type,
      label:
        labels[type] +
        (state.catalog && !state.catalog.availableExecutorTypes.includes(type)
          ? "（未部署）"
          : ""),
      disabled:
        state.catalog && !state.catalog.availableExecutorTypes.includes(type),
    }));
    card.append(
      el(
        "fieldset",
        {},
        el("legend", {}, ref),
        el(
          "div",
          { class: "grid" },
          field(
            "ExecutorType",
            choose(e.type, options, (type) => {
              e.type = type;
              e.principal = ["BUILTIN", "SCRIPT", "EXTENSION"].includes(type)
                ? "platform"
                : "external";
              p.checks
                .filter((c) => c.executorRef === ref)
                .forEach((c) => {
                  c.validatorId = "BUILTIN";
                  c.params =
                    type === "SCRIPT"
                      ? {
                          script:
                            "return input.results.CANDIDATE.result.allowed == true",
                        }
                      : defaultParams(c.mode);
                });
            }),
          ),
          field(
            "执行超时（毫秒）",
            numberInput(e.timeoutMs, (v) => (e.timeoutMs = v), 1, 300000),
          ),
          field(
            "执行者身份",
            textInput(e.principal, (v) => (e.principal = v)),
          ),
          ["RPC", "REMOTE", "ROCKETMQ"].includes(e.type)
            ? field(
                "已受信的执行地址",
                textInput(e.endpoint, (v) => (e.endpoint = v)),
              )
            : null,
        ),
        el(
          "small",
          { class: "hint" },
          e.type === "SCRIPT"
            ? "脚本由平台 LuaJ 子进程执行，金额精确计算使用内置算子。"
            : ["RPC", "REMOTE", "ROCKETMQ"].includes(e.type)
              ? "保留模式；工作台不会反向调用使用方，需单独联调。"
              : e.type === "EXTENSION"
                ? "使用平台已部署的 RuleExecutor Bean，业务 SDK 无需实现。"
                : "字段、断言、集合与完整性规则均可使用平台内置执行。",
        ),
        ref !== "platform"
          ? button(
              "删除执行器",
              () => {
                if (p.checks.some((c) => c.executorRef === ref))
                  return toast("请先移除规则引用");
                dirty();
                delete p.executors[ref];
                render();
              },
              "compact danger",
            )
          : null,
      ),
    );
  });
  card.append(
    button("＋ 添加执行器", () => {
      const ref = prompt(
        "执行器引用名称（远程引用须与部署配置一致）",
        "executor_" + (Object.keys(p.executors).length + 1),
      );
      if (!ref) return;
      if (
        !/^[A-Za-z0-9_.:-]{1,128}$/.test(ref) ||
        ["__proto__", "constructor", "prototype"].includes(ref)
      )
        return toast("执行器名称非法");
      if (Object.hasOwn(p.executors, ref)) return toast("引用已存在");
      dirty();
      p.executors[ref] = {
        executorRef: ref,
        principal: "platform",
        type: "BUILTIN",
        timeoutMs: 5000,
      };
      render();
    }),
  );
  main.append(card);
}

export { changeType, scenePage };
