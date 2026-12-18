<script setup lang="ts">
import { nextTick, onBeforeUnmount } from "vue";
import { createObservabilityState } from "./state";
import { statusLabels, resolutionLabels, checkLabels } from "./labels";
import type { Section } from "./types";
import ResultList from "./ResultList.vue";
import CaseDetail from "./CaseDetail.vue";
import Dashboard from "./Dashboard.vue";
import ExceptionAnalysis from "./ExceptionAnalysis.vue";
import "./observability.css";
/** 运行结果工作区入口，与配置编辑模块分离。 */
const props = defineProps<{
  token: string;
  section: Section;
  appId: string;
  sceneId: string;
}>();
/** 状态卡片下钻时由宿主切换到结果列表。 */
const emit = defineEmits<{ navigate: [section: Section] }>();
/** 只初始化一次上下文；用户可以手动查询其他已授权场景。 */
const s = createObservabilityState(
  () => props.token,
  () => props.section,
  { appId: props.appId, sceneId: props.sceneId },
);
/** 切换入口完成后提交状态筛选，保持时间窗口一致。 */
async function byStatus(status: string) {
  emit("navigate", "results");
  await nextTick();
  s.filters.status = status;
  s.filters.resolution = "";
  s.filters.checkId = "";
  s.filters.reasonCode = "";
  s.filters.checkStatus = "";
  s.filters.reasonCodeMissing = false;
  await s.load();
}
onBeforeUnmount(s.dispose);
</script>
<template>
  <div class="obs-workspace">
    <section class="panel">
      <h2>查询范围</h2>
      <p class="hint">
        应用和场景必填；默认最近一天，最长七天。按实例创建时间筛选，时间显示采用本地时区。更改条件后点击查询。
      </p>
      <form @submit.prevent="s.load()">
        <fieldset class="workspace" :disabled="s.busy.value">
          <div class="grid three">
            <label class="field"
              >应用标识<input
                v-model="s.filters.appId"
                required
                placeholder="对账计划 appId"
            /></label>
            <label class="field"
              >场景标识<input
                v-model="s.filters.sceneId"
                required
                placeholder="对账计划 sceneId"
            /></label>
            <label class="field"
              >业务关联键<input
                v-model="s.filters.matchKey"
                placeholder="matchKey 精确匹配"
            /></label>
            <label class="field"
              >创建时间起<input
                type="datetime-local"
                v-model="s.filters.from"
                required
            /></label>
            <label class="field"
              >创建时间止<input
                type="datetime-local"
                v-model="s.filters.to"
                required
            /></label>
            <label class="field"
              >当前结果<select v-model="s.filters.status">
                <option value="">全部结果</option>
                <option
                  v-for="(label, key) in statusLabels"
                  :key="key"
                  :value="key"
                >
                  {{ label }}
                </option>
              </select></label
            >
          </div>
          <details>
            <summary>更多筛选：计划、阶段、人工处理、异常规则</summary>
            <div class="grid three">
              <label class="field"
                >规则计划标识<input
                  v-model="s.filters.planId"
                  placeholder="planId" /></label
              ><label class="field"
                >数据阶段<input v-model="s.filters.stage" placeholder="stage"
              /></label>
              <label class="field"
                >人工处理状态<select v-model="s.filters.resolution">
                  <option value="">全部</option>
                  <option
                    v-for="(label, key) in resolutionLabels"
                    :key="key"
                    :value="key"
                  >
                    {{ label }}
                  </option>
                </select></label
              >
              <label class="field"
                >异常规则标识<input
                  v-model="s.filters.checkId"
                  placeholder="checkId" /></label
              ><label class="field"
                >异常原因码<input
                  v-model="s.filters.reasonCode"
                  :disabled="s.filters.reasonCodeMissing"
                  placeholder="reasonCode"
              /></label>
              <label class="field"
                >仅未提供原因码<input
                  type="checkbox"
                  v-model="s.filters.reasonCodeMissing"
                  @change="s.filters.reasonCode = ''"
              /></label>
              <label class="field"
                >规则异常状态<select v-model="s.filters.checkStatus">
                  <option value="">全部异常规则</option>
                  <option
                    v-for="key in ['FAIL', 'ERROR', 'UNCOMPARABLE', 'SKIP']"
                    :key="key"
                    :value="key"
                  >
                    {{ checkLabels[key] }}
                  </option>
                </select></label
              >
            </div>
          </details>
          <div class="actions">
            <button class="primary" type="submit">
              {{ s.busy.value ? "查询中…" : "查询 / 刷新" }}</button
            ><button type="button" @click="s.recent(1)">最近一小时</button
            ><button type="button" @click="s.recent(24)">最近一天</button>
          </div>
        </fieldset>
      </form>
      <p class="hint">
        精确在线统计最多 5000 个实例、20000
        条异常规则；超限请缩短时间窗。列表仍可独立分页查询。页面不会自动轮询。
      </p>
    </section>
    <p v-if="s.error.value" class="notice error" role="alert">
      {{ s.error.value }}
    </p>
    <p v-if="s.overviewError.value" class="notice error" role="alert">
      分析暂不可用：{{ s.overviewError.value }}
    </p>
    <p v-if="s.message.value" class="notice success" role="status">
      {{ s.message.value }}
    </p>
    <p v-if="s.busy.value" class="notice" role="status">正在读取平台数据…</p>
    <Dashboard
      v-if="section === 'dashboard' && s.overview.value"
      :data="s.overview.value"
      :busy="s.busy.value"
      @status="byStatus"
    />
    <ExceptionAnalysis
      v-if="section === 'analysis' && s.overview.value"
      :data="s.overview.value"
      :busy="s.busy.value"
      @drill="s.drill"
      @status="byStatus"
    />
    <p v-if="section === 'analysis' && s.page.value" class="hint">
      下方默认列出曾产生异常记录的实例；按规则下钻时也包含非必选规则异常的实例。
    </p>
    <CaseDetail
      v-if="s.detail.value"
      :detail="s.detail.value"
      :busy="s.busy.value"
      @handle="s.handle"
      @close="s.detail.value = null"
    />
    <ResultList
      v-if="s.page.value"
      :page="s.page.value"
      :busy="s.busy.value"
      @open="s.open"
      @next="s.load(true)"
    />
    <p
      v-if="
        !s.page.value &&
        !s.overview.value &&
        !s.detail.value &&
        !s.busy.value &&
        !s.error.value &&
        !s.overviewError.value
      "
      class="notice"
    >
      填写查询条件后点击“查询 / 刷新”，读取真实对账数据。
    </p>
  </div>
</template>
