import { describe, it, expect, vi } from "vitest";
import { mount } from "@vue/test-utils";
import PropagationEditor from "../src/features/capture/PropagationEditor.vue";
import { createWorkbench, WorkbenchKey } from "../src/state/workbench";
import { normalizeDesign, sampleDesign } from "../src/domain/design";
/** 验证可见的通道编辑、保存快照和旧草稿兼容。 */
describe("上下文传递配置", () => {
  it("旧草稿默认关闭且每次载入独立", () => {
    const old = JSON.parse(JSON.stringify(sampleDesign()));
    delete old.propagation;
    const a = normalizeDesign(old),
      b = normalizeDesign(old);
    expect(a.propagation.channels).toEqual({});
    expect(a.propagation.channels).not.toBe(b.propagation.channels);
  });
  it("页面支持新增、设置中间件和启动策略，并保留在保存请求", async () => {
    const w = createWorkbench();
    const wrapper = mount(PropagationEditor, {
      global: { provide: { [WorkbenchKey as symbol]: w } },
    });
    const prompt = vi.spyOn(window, "prompt").mockReturnValue("limit-rpc");
    try {
      await wrapper.get("button").trigger("click");
      const selects = wrapper.findAll("select");
      await selects[0].setValue("MIDDLEWARE");
      await selects[1].setValue("FAIL_STARTUP");
      await wrapper
        .get('input[placeholder="已注册适配器的 id"]')
        .setValue("http-context");
      const saved = w.saveRequest().design.propagation.channels["limit-rpc"];
      expect(saved.mode).toBe("MIDDLEWARE");
      expect(saved.unsupportedPolicy).toBe("FAIL_STARTUP");
      expect(saved.adapterId).toBe("http-context");
      w.design.value.propagation.channels["limit-rpc"].mode = "DISABLED";
      expect(saved.mode).toBe("MIDDLEWARE");
    } finally {
      prompt.mockRestore();
      wrapper.unmount();
    }
  });
});
