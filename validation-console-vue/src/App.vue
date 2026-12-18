<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, provide, ref } from "vue";
import { createWorkbench, WorkbenchKey } from "./state/workbench";
import { labels, steps } from "./shared/labels";
import { download, parseJson } from "./shared/json";
import SceneList from "./features/management/SceneList.vue";
import HistoryPage from "./features/history/HistoryPage.vue";
import SceneEditor from "./features/scene/SceneEditor.vue";
import CaptureEditor from "./features/capture/CaptureEditor.vue";
import RulesEditor from "./features/rules/RulesEditor.vue";
import PreviewPage from "./features/preview/PreviewPage.vue";
import ObservabilityPage from "./features/observability/ObservabilityPage.vue";
import type { Section } from "./features/observability/types";
import ArtifactPanel from "./components/ArtifactPanel.vue";
import NotificationsPage from "./features/notifications/NotificationsPage.vue";
import OperationsPage from "./features/operations/OperationsPage.vue";
import QuickOnboarding from "./features/onboarding/QuickOnboarding.vue";
/** Vue 应用装配，工作台实例通过 provide/inject 提供给各独立功能组件。 */
const w = createWorkbench();
provide(WorkbenchKey, w);
const importInput = ref<HTMLInputElement | null>(null);
/** 结果导航独立于配置编辑步骤，返回编辑时保留草稿。 */
/** 从通知死信跳转时固定工作键。 */
const operationsWorkId=ref("");
/** 定位已有管理员审计补投页面。 */
function openNotificationWork(id:string){operationsWorkId.value=id;w.view.value="operations";}
const runtimeSection = ref<Section>("results");
const runtimeTitles = {
  results: "对账结果",
  analysis: "异常分析",
  dashboard: "结果看板",
};
function openRuntime(section: Section) {
  runtimeSection.value = section;
  w.view.value = "runtime";
}
const title = computed(() =>
  w.view.value === "notifications" ? "业务异常通知" : w.view.value === "operations" ? "失败任务与补投" : w.view.value === "onboarding"
    ? "快速接入"
    : w.view.value === "runtime"
    ? runtimeTitles[runtimeSection.value]
    : w.view.value === "list"
      ? "应用与场景"
      : w.view.value === "history"
        ? "操作历史"
        : steps[w.step.value],
);
function canReplace() {
  return !w.dirty.value || confirm("当前草稿存在未保存内容，确认替换？");
}
function load(kind: "limit" | "collection") {
  if (canReplace()) w.loadSample(kind);
}
async function connect() {
  await w.connect();
  if (!w.error.value) await w.list();
}
function selectStep(index: number) {
  w.step.value = index;
  w.view.value = "editor";
}
async function importFile(e: Event) {
  const input = e.target as HTMLInputElement;
  const file = input.files?.[0];
  if (!file) return;
  if (!canReplace()) {
    input.value = "";
    return;
  }
  await w.run(async () => {
    if (file.size > 1048576) throw Error("设计草稿不能超过 1 MiB");
    w.importDesign(parseJson(await file.text()));
    w.message.value = "已导入草稿，请保存到平台并重新试算";
  });
  input.value = "";
}
function beforeUnload(e: BeforeUnloadEvent) {
  if (w.dirty.value) {
    e.preventDefault();
    e.returnValue = "";
  }
}
onMounted(() => window.addEventListener("beforeunload", beforeUnload));
onBeforeUnmount(() => window.removeEventListener("beforeunload", beforeUnload));
</script>
<template>
  <div class="app-shell">
    <aside class="sidebar">
      <div class="brand">
        <span class="brand-mark">◈</span>
        <div>对账管理平台<small>VALIDATION PLATFORM</small></div>
      </div>
      <div class="connection">
        <label class="field"
          >平台访问令牌<input
            v-model="w.token.value"
            type="password"
            autocomplete="off"
            placeholder="输入平台访问令牌"
            @keydown.enter="connect"
            :disabled="w.busy.value" /></label
        ><button class="connect" :disabled="w.busy.value" @click="connect">
          {{ w.catalog.value ? "重新连接" : "连接平台" }}</button
        ><small>{{
          w.catalog.value
            ? "已连接 · " + w.catalog.value.operators.length + " 项算子"
            : "令牌仅保存在当前页面内存"
        }}</small>
      </div>
      <nav aria-label="工作台导航">
        <button
          :disabled="w.busy.value"
          :class="{ active: w.view.value === 'list' }"
          @click="w.list()"
        >
          应用与场景管理
        </button>
        <a class="docs-link" href="/studio/docs/index.html" target="_blank" rel="noopener">文档中心 ↗</a>
        <a class="docs-link" href="/studio/docs/reporting-modules.html" target="_blank" rel="noopener">分模块接入 ↗</a>
        <p class="nav-label">结果与分析</p>
        <button
          v-for="(label, key) in runtimeTitles"
          :key="key"
          :disabled="w.busy.value"
          :class="{
            active: w.view.value === 'runtime' && runtimeSection === key,
          }"
          @click="openRuntime(key)"
        >
          {{ label }}
        </button>
        <button :disabled="w.busy.value" :class="{ active: w.view.value === 'onboarding' }" @click="w.view.value = 'onboarding'">快速接入 · 四步向导</button>
        <a class="docs-link" href="/studio/docs/quickstart.html" target="_blank" rel="noopener">首次使用指南 ↗</a>
        <button :disabled="w.busy.value" :class="{active:w.view.value==='notifications'}" @click="w.view.value='notifications'">业务异常通知</button>
        <p class="nav-label">平台运维</p>
        <button :disabled="w.busy.value" :class="{active:w.view.value==='operations'}" @click="operationsWorkId='';w.view.value='operations'">失败任务与补投</button>
        <p class="nav-label">配置流程</p>
        <button
          v-for="(step, index) in steps"
          :key="step"
          :disabled="w.busy.value"
          :class="{
            active: w.view.value === 'editor' && w.step.value === index,
          }"
          @click="selectStep(index)"
        >
          <span class="step-number">0{{ index + 1 }}</span
          >{{ step }}
        </button>
      </nav>
      <div class="sidebar-footer">
        <p>采集配置交给 SDK<br />规则计算留在平台</p>
        <a href="/studio" target="_blank" rel="noopener">打开原版工作台 ↗</a>
      </div>
    </aside>
    <main>
      <header class="page-header">
        <div>
          <p class="eyebrow">
            {{
              w.view.value === "editor"
                ? "CONFIGURATION / STEP 0" + (w.step.value + 1)
                : "CONFIGURATION CENTER"
            }}
          </p>
          <h1>{{ title }}</h1>
          <p>
            {{
              w.view.value === "operations" ? "查询平台任务、修复失败并追溯补投操作。" : w.view.value === "runtime"
                ? "查看对账结论、定位异常并记录处理结果。"
                : "统一管理业务采集配置与平台比对规则。"
            }}
          </p>
        </div>
        <span class="badge vue-badge">Vue 3 · TypeScript</span>
      </header>
      <div v-if="w.view.value !== 'runtime' && w.view.value !== 'onboarding' && w.view.value !== 'operations' && w.view.value !== 'notifications'" class="toolbar">
        <button :disabled="w.busy.value" @click="load('limit')">
          载入限额限次示例</button
        ><button :disabled="w.busy.value" @click="load('collection')">
          载入集合比对示例</button
        ><button :disabled="w.busy.value" @click="importInput?.click()">
          导入设计草稿</button
        ><button
          :disabled="w.busy.value || w.invalid.size > 0"
          @click="download('validation-design.json', w.design.value)"
        >
          导出设计草稿</button
        ><input
          ref="importInput"
          type="file"
          class="file-input"
          accept=".json,application/json"
          @change="importFile"
        />
      </div>
      <div v-if="w.busy.value" class="notice" role="status">
        正在处理，请稍候…
      </div>
      <div v-if="w.error.value" class="notice error" role="alert">
        {{ w.error.value }}
      </div>
      <div v-if="w.message.value" class="notice success" role="status">
        {{ w.message.value }}
      </div>
      <fieldset class="workspace" :disabled="w.busy.value">
        <NotificationsPage v-if="w.view.value === 'notifications'" :token="w.token.value" :app-id="w.current.value?.appId || w.filters.appId" :scene-id="w.current.value?.sceneId || w.filters.sceneId" @operations="openNotificationWork" />
        <OperationsPage v-if="w.view.value === 'operations'" :token="w.token.value" :initial-work-id="operationsWorkId" />
        <QuickOnboarding v-if="w.view.value === 'onboarding'" @complete="w.completeOnboarding" />
        <ObservabilityPage
          v-if="w.view.value === 'runtime'"
          :token="w.token.value"
          :section="runtimeSection"
          :app-id="w.current.value?.appId || w.filters.appId"
          :scene-id="w.current.value?.sceneId || w.filters.sceneId"
          @navigate="openRuntime"
        />
        <SceneList v-if="w.view.value === 'list'" /><HistoryPage
          v-if="w.view.value === 'history'"
        />
        <div v-show="w.view.value === 'editor'">
          <section class="panel">
            <div class="section-heading">
              <div>
                <h2>平台配置管理</h2>
                <p>
                  {{
                    w.current.value
                      ? w.current.value.appId + " / " + w.current.value.sceneId
                      : "尚未保存到平台"
                  }}
                  ·
                  {{
                    w.current.value ? labels[w.current.value.status] : "新草稿"
                  }}
                  · {{ w.dirty.value ? "有未保存编辑" : "当前编辑已保存" }}
                </p>
              </div>
              <div class="actions">
                <button @click="w.list()">返回场景列表</button
                ><button
                  class="primary"
                  :disabled="w.readOnly.value || w.invalid.size > 0"
                  @click="w.save()"
                >
                  保存草稿到平台
                </button>
              </div>
            </div>
            <fieldset class="workspace" :disabled="w.readOnly.value">
              <div class="grid three">
                <label class="field"
                  >场景名称<input v-model="w.metadata.title" /></label
                ><label class="field"
                  >负责人<input v-model="w.metadata.owner" /></label
                ><label class="field"
                  >用途说明<input v-model="w.metadata.description"
                /></label>
              </div>
            </fieldset>
            <div v-if="w.current.value" class="actions">
              <button @click="w.showHistory(w.current.value)">操作历史</button
              ><button
                v-if="w.current.value.publishedKey"
                @click="w.downloadPublished([w.current.value])"
              >
                读取已发布采集配置</button
              ><button
                v-if="w.current.value.publishedKey"
                @click="w.viewPlan(w.current.value)"
              >
                读取已发布规则
              </button>
            </div>
            <p class="hint">
              保存包含采集定义、规则和样例。SDK 仍需手动加载
              reconcile.json，平台不跟踪 SDK 部署状态。
            </p>
            <p v-if="w.readOnly.value" class="callout">
              当前场景已下线，只能查看或从列表复制为新场景。
            </p>
          </section>
          <fieldset class="workspace" :disabled="w.readOnly.value">
            <div v-show="w.step.value === 0"><SceneEditor /></div>
            <div v-show="w.step.value === 1"><CaptureEditor /></div>
            <div v-show="w.step.value === 2"><RulesEditor /></div>
            <div v-show="w.step.value === 3"><PreviewPage /></div>
          </fieldset>
        </div>
        <ArtifactPanel />
      </fieldset>
      <footer>采集、规则与发布共享现有平台接口 · 原版工作台继续保留</footer>
    </main>
  </div>
</template>
