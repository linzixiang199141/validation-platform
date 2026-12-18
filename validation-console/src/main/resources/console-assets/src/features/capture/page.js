import { dirty, state } from "../../core/state.js";
import { deliveryDefaults } from "../../core/defaults.js";
import { button, el, panel, toast } from "../../shared/dom.js";
import {
  choose,
  field,
  jsonInput,
  numberInput,
  textInput,
} from "../../shared/forms.js";
import { fieldTree, pathInput } from "../../shared/field-tree.js";
import { upload } from "../../shared/files.js";
import { render } from "../../core/render-channel.js";
import { demo } from "../templates/limit.js";

/** 采集点、关联映射、样例、采样与投递隔离参数。 */
/** 采集页面：公共关联设置、按侧样例、方法映射及 SDK 参数。 */
function capturePage(main) {
  const d = state.design;
  Object.entries(deliveryDefaults).forEach(([key, value]) => {
    if (d[key] === undefined) d[key] = value;
  });
  main.append(
    panel(
      "关联与采样",
      el(
        "div",
        { class: "grid three" },
        field(
          "关联方式",
          choose(
            d.correlationMode,
            [
              { value: "RULE", label: "按字段关联" },
              { value: "CONTEXT", label: "共享上下文" },
            ],
            (v) => (d.correlationMode = v),
          ),
        ),
        field(
          "采样比例（0～1）",
          numberInput(d.sampleRate, (v) => (d.sampleRate = v), 0, 1),
        ),
        field(
          "执行批次",
          textInput(d.runId, (v) => (d.runId = v)),
        ),
      ),
      el(
        "div",
        { class: "callout" },
        "双方必须使用能区分每次请求的相同业务关联键。平台将复用 SDK 算法试算关联结果。",
      ),
    ),
  );
  main.append(
    panel(
      "采集隔离与上报",
      el(
        "div",
        { class: "grid three" },
        field(
          "上报模式",
          choose(
            d.deliveryMode,
            [
              { value: "ASYNC", label: "ASYNC · 异步" },
              { value: "SYNC", label: "SYNC · 调用线程等待" },
            ],
            (v) => (d.deliveryMode = v),
          ),
        ),
        field(
          "异步队列满策略",
          choose(
            d.overflowPolicy,
            [
              { value: "DROP_AND_COUNT", label: "DROP_AND_COUNT · 丢弃并计数" },
              { value: "CALLER_RUNS", label: "CALLER_RUNS · 调用线程执行" },
            ],
            (v) => (d.overflowPolicy = v),
          ),
          "仅 ASYNC 生效；SYNC 不使用编排队列",
        ),
        field(
          "每个池的固定线程数",
          numberInput(d.workerThreads, (v) => (d.workerThreads = v), 1, 64),
        ),
        field(
          "每个池的队列容量",
          numberInput(d.queueCapacity, (v) => (d.queueCapacity = v), 1, 100000),
        ),
        field(
          "最多发送次数",
          numberInput(d.sendAttempts, (v) => (d.sendAttempts = v), 1, 10),
        ),
        field(
          "投递总等待预算（毫秒）",
          numberInput(d.sendTimeoutMs, (v) => (d.sendTimeoutMs = v), 1, 60000),
        ),
        field(
          "快照字节上限",
          numberInput(
            d.maxSnapshotBytes,
            (v) => (d.maxSnapshotBytes = v),
            1024,
            1048576,
          ),
        ),
        field(
          "快照嵌套层数上限",
          numberInput(
            d.maxSnapshotDepth,
            (v) => (d.maxSnapshotDepth = v),
            4,
            128,
          ),
        ),
        field(
          "关闭排空时间（毫秒）",
          numberInput(
            d.shutdownTimeoutMs,
            (v) => (d.shutdownTimeoutMs = v),
            0,
            60000,
          ),
        ),
      ),
      el(
        "div",
        { class: "callout" },
        d.deliveryMode === "SYNC"
          ? "SYNC 会增加业务或事务提交回调耗时，调用线程等待传输确认。"
          : d.overflowPolicy === "CALLER_RUNS"
            ? "CALLER_RUNS 会在编排队列满时占用提交线程等待上报，增加业务耗时。"
            : "默认异步且满队列丢弃；需监控 dropped、failed 和 timedOut，发现采集缺口。",
      ),
      el(
        "small",
        { class: "hint" },
        "快照仍在采集线程固定；超限整条拒绝。编排池与网络传输隔离池均有界。超时取消等待不等于远端未接收，ROCKETMQ/HTTP 客户端仍需配置原生超时。",
      ),
    ),
  );
  if (d.correlationMode === "CONTEXT")
    main.append(
      panel(
        "共享上下文入口",
        field(
          "公共入口完整方法签名",
          textInput(d.scopeMethod, (v) => (d.scopeMethod = v)),
          "包名.Service#method(包名.Request)，必须包围两侧调用",
        ),
        el(
          "label",
          { class: "checkline" },
          el("input", {
            type: "checkbox",
            checked: d.sharedContextProvided,
            onchange: (e) => {
              dirty();
              d.sharedContextProvided = e.target.checked;
            },
          }),
          "已通过注解或显式代码建立并传播同一个上下文",
        ),
      ),
    );
  d.points.forEach((point, index) => {
    const b = point.binding;
    const sampleEditor = jsonInput(
      point.sample,
      (v) => (point.sample = v),
      "样例 " + b.side,
      true,
    );
    const tree = fieldTree(point.sample);
    const config = el(
      "div",
      { class: "grid" },
      field(
        "采集点名称",
        textInput(b.bindingId, (v) => (b.bindingId = v)),
      ),
      field(
        "数据侧",
        textInput(b.side, (v) => (b.side = v)),
      ),
      field(
        "生产者身份",
        textInput(point.principal, (v) => (point.principal = v)),
      ),
      field(
        "结果路径",
        pathInput(b.resultPath, (v) => (b.resultPath = v), point.sample),
      ),
      field(
        "计算依据路径",
        pathInput(b.contextPath, (v) => (b.contextPath = v), point.sample),
        "AOP 从 args/result 取依据",
      ),
      field(
        "稳定观测时间路径（可选）",
        textInput(b.observedAtPath, (v) => (b.observedAtPath = v || null)),
      ),
      field(
        "采集方法完整签名（可选）",
        textInput(point.method, (v) => (point.method = v)),
        "留空使用注解或显式 SDK 调用",
      ),
      field(
        "采集时机",
        choose(
          point.timing,
          ["RETURN", "AFTER_COMMIT"],
          (v) => (point.timing = v),
        ),
      ),
    );
    const card = panel(
      "数据侧 · " + b.side,
      config,
      el(
        "div",
        { class: "split" },
        el(
          "div",
          {},
          el("h3", {}, "输入样例"),
          sampleEditor,
          upload((sample) => {
            point.sample = sample;
            state.invalid.delete("样例 " + b.side);
            dirty();
            render();
          }),
          button("刷新字段树", render, "compact"),
        ),
        el("div", {}, el("h3", {}, "原始字段树 · 点击复制路径"), tree),
      ),
    );
    if (d.correlationMode === "RULE") {
      const keys = el("div", {}, el("h3", {}, "关联字段映射"));
      Object.entries(b.keyPaths || {}).forEach(([name, pointer]) => {
        keys.append(
          el(
            "div",
            { class: "grid three" },
            field(
              "统一键名",
              textInput(name, (v) => {
                if (v === name) return;
                if (["__proto__", "constructor", "prototype"].includes(v))
                  return toast("键名称非法");
                if (Object.hasOwn(b.keyPaths, v)) {
                  toast("统一键名已存在");
                  return;
                }
                const prior = b.keyPaths[name];
                delete b.keyPaths[name];
                b.keyPaths[v] = prior;
                if (b.keyTransforms && b.keyTransforms[name]) {
                  b.keyTransforms[v] = b.keyTransforms[name];
                  delete b.keyTransforms[name];
                }
                name = v;
              }),
            ),
            field(
              "本侧取值路径",
              pathInput(pointer, (v) => (b.keyPaths[name] = v), point.sample),
            ),
            field(
              "类型标准化",
              choose(
                (b.keyTransforms || {})[name] || "NONE",
                [{ value: "NONE", label: "保持原类型" }, "STRING", "DECIMAL"],
                (v) => {
                  b.keyTransforms = b.keyTransforms || {};
                  if (v === "NONE") delete b.keyTransforms[name];
                  else b.keyTransforms[name] = v;
                },
              ),
            ),
          ),
          button(
            "删除 " + name,
            () => {
              dirty();
              delete b.keyPaths[name];
              delete (b.keyTransforms || {})[name];
              render();
            },
            "compact danger",
          ),
        );
      });
      keys.append(
        button(
          "＋ 增加关联字段",
          () => {
            const name = prompt("双方统一使用的键名称", "requestId");
            if (!name) return;
            if (["__proto__", "constructor", "prototype"].includes(name))
              return toast("键名称非法");
            dirty();
            b.keyPaths = b.keyPaths || {};
            b.keyPaths[name] = "/args/0/" + name;
            render();
          },
          "compact",
        ),
      );
      card.append(keys);
    }
    if (d.plan.validationType !== "SINGLE_VALIDATE")
      card.append(
        button(
          "删除此侧",
          () => {
            dirty();
            d.points.splice(index, 1);
            state.invalid.clear();
            render();
          },
          "danger compact",
        ),
      );
    main.append(card);
  });
  if (d.plan.validationType !== "SINGLE_VALIDATE")
    main.append(
      button("＋ 添加数据侧", () => {
        dirty();
        const p = demo().points[1];
        p.binding.side = "SIDE_" + (d.points.length + 1);
        p.binding.bindingId = "capture-" + (d.points.length + 1);
        d.points.push(p);
        render();
      }),
    );
}

export { capturePage };
