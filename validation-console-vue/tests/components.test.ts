import { describe, it, expect } from "vitest";
import { mount } from "@vue/test-utils";
import { nextTick } from "vue";
import JsonEditor from "../src/components/JsonEditor.vue";
import OperatorParams from "../src/features/rules/OperatorParams.vue";
import { catalogLabel } from "../src/shared/labels";
import ExpressionEditor from "../src/features/rules/ExpressionEditor.vue";
import { createWorkbench, WorkbenchKey } from "../src/state/workbench";
import type { Catalog } from "../src/types";
/** 实际挂载Vue组件，验证错误文本保留及递归表达式的数据绑定。 */
describe("Vue 输入与规则组件", () => {
  it("无效JSON保留原文并阻止提交，修正后解除错误", async () => {
    const w = createWorkbench();
    const wrapper = mount(JsonEditor, {
      props: { modelValue: { ok: true }, label: "测试样例" },
      global: { provide: { [WorkbenchKey as symbol]: w } },
    });
    await wrapper.get("textarea").setValue("{bad");
    expect(wrapper.get("textarea").element.value).toBe("{bad");
    expect(w.invalid.size).toBe(1);
    expect(wrapper.emitted("update:modelValue")).toBeUndefined();
    await wrapper.get("textarea").setValue('{"ok":false}');
    expect(w.invalid.size).toBe(0);
    expect(wrapper.emitted("update:modelValue")?.[0]).toEqual([{ ok: false }]);
    wrapper.unmount();
  });
  it("父组件切换样例后更新编辑文本，卸载清理输入错误", async () => {
    const w = createWorkbench();
    const wrapper = mount(JsonEditor, {
      props: { modelValue: { ok: true }, label: "样例" },
      global: { provide: { [WorkbenchKey as symbol]: w } },
    });
    await wrapper.setProps({ modelValue: { other: 1 } });
    expect(wrapper.get("textarea").element.value).toContain("other");
    await wrapper.get("textarea").setValue("invalid");
    wrapper.unmount();
    expect(w.invalid.size).toBe(0);
  });
  it("嵌套表达式读取后端算子目录并保留子节点取值", async () => {
    const w = createWorkbench();
    w.catalog.value = {
      operators: [
        {
          name: "ADD",
          displayName: "加法",
          category: "EXPRESSION",
          description: "加法",
          parameters: [],
        },
        {
          name: "PLATFORM_CUSTOM",
          displayName: "次数扩展计算",
          category: "EXPRESSION",
          description: "平台扩展",
          parameters: [],
        },
      ],
      validationTypes: [],
      ruleModes: [],
      executorTypes: [],
      availableExecutorTypes: [],
      extensions: [],
      remoteRefs: [],
    } as Catalog;
    const model = {
      op: "ADD",
      args: [{ path: "/results/CANDIDATE/evidence/usedTimes" }, { literal: 1 }],
    };
    const wrapper = mount(ExpressionEditor, {
      props: { modelValue: model, label: "次数计算", paths: [] },
      global: { provide: { [WorkbenchKey as symbol]: w } },
    });
    expect(wrapper.text()).toContain("次数扩展计算（PLATFORM_CUSTOM）");
    expect(wrapper.text()).toContain("加法（ADD）");
    const option = wrapper.findAll("option").find(o => o.element.value === "PLATFORM_CUSTOM");
    expect(option?.text()).toBe("次数扩展计算（PLATFORM_CUSTOM）");
    expect(model.op).toBe("ADD");
    expect(wrapper.findAllComponents(ExpressionEditor)).toHaveLength(2);
    const input = wrapper.find("input");
    await input.setValue("/results/CANDIDATE/evidence/requestedTimes");
    await nextTick();
    expect(model.args[0].path).toBe(
      "/results/CANDIDATE/evidence/requestedTimes",
    );
    wrapper.unmount();
  });
  it("扩展参数按服务端中文元数据展示，编辑仍写入原字段名", async () => {
    const w = createWorkbench();
    w.catalog.value = { operators: [{
      name: "LIMIT_CUSTOM", displayName: "自定义限次", category: "COMPARISON",
      description: "比较次数差距", parameters: [{
        name: "distance", displayName: "次数差距", type: "NUMBER",
        required: true, description: "允许的最大次数差距",
      }],
    }] } as Catalog;
    const model: Record<string, unknown> = {};
    const wrapper = mount(OperatorParams, {
      props: { category: "COMPARISON", name: "LIMIT_CUSTOM", model },
      global: { provide: { [WorkbenchKey as symbol]: w } },
    });
    expect(wrapper.text()).toContain("次数差距（distance）");
    await wrapper.get("input").setValue("2");
    expect(model.distance).toBe(2);
    expect(Object.keys(model)).toEqual(["distance"]);
    wrapper.unmount();
  });
  it("旧目录缺少中文名时保留编码并明确提示，不伪造含义", () => {
    expect(catalogLabel({name: "LEGACY"})).toBe("LEGACY（未提供中文名称）");
  });

});
