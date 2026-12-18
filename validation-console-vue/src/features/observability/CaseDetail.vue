<script setup lang="ts">
import { computed, reactive, watch } from "vue";
import type { Detail, Handling } from "./types";
import {
  time,
  json,
  statusLabels,
  resolutionLabels,
  checkLabels,
} from "./labels";
/** 详情展示事实证据、冻结规则及每条规则的实际/预期值。 */
const props = defineProps<{ detail: Detail; busy: boolean }>();
/** 人工处理统一交给已有平台写接口。 */
const emit = defineEmits<{ handle: [body: Handling]; close: [] }>();
/** 独立编辑表单，不直接修改后端返回的处理记录。 */
const form = reactive({ resolution: "OPEN", note: "", verifiedCaseId: "" });
/** 展示应到侧和实到侧的并集，单边场景不伪造 BASELINE。 */
const sides = computed(() =>
  Array.from(
    new Set([
      ...Object.keys(props.detail.instance.plan.sources),
      ...Object.keys(props.detail.instance.results),
    ]),
  ),
);
/** 将每个任务的规则报告展开，保留 executorRef 便于定位。 */
const checks = computed(() =>
  Object.values(props.detail.instance.tasks).flatMap((t) =>
    (t.report?.checks || []).map((c) => ({
      ...c,
      taskId: t.task.taskId,
      executorRef: t.task.executorRef,
      required: props.detail.instance.plan.checks.find(
        (r) => r.checkId === c.checkId,
      )?.required,
    })),
  ),
);
/** 切换详情或完成写入后以服务端事实重建表单。 */
watch(
  () => props.detail,
  (d) => {
    form.resolution = d.finding?.resolution || "OPEN";
    form.note = d.finding?.note || "";
    form.verifiedCaseId = d.finding?.verifiedCaseId || "";
  },
  { immediate: true },
);
/** FIXED 关联值仅在修复处理时提交，避免其他状态误挂验证实例。 */
function submit() {
  emit("handle", {
    caseId: props.detail.summary.caseId,
    resolution: form.resolution,
    note: form.note,
    ...(form.resolution === "FIXED"
      ? { verifiedCaseId: form.verifiedCaseId.trim() }
      : {}),
  });
}
</script>
<template>
  <section class="panel obs-detail">
    <div class="section-heading">
      <h2>实例详情</h2>
      <button :disabled="busy" @click="$emit('close')">关闭详情</button>
    </div>
    <p v-if="detail.instance.archivedAt" class="hint">采集与校验明细已归档（{{ time(detail.instance.archivedAt) }}），当前内容由归档回读。重新验证请使用新的 runId。</p>
    <p class="obs-id">{{ detail.summary.caseId }}</p>
    <div class="grid three">
      <p>
        业务关联键<br /><strong>{{ detail.summary.matchKey }}</strong>
      </p>
      <p>
        当前结果<br /><strong>{{
          statusLabels[detail.summary.status] || detail.summary.status
        }}</strong>
      </p>
      <p>
        人工处理<br /><strong>{{
          detail.finding
            ? resolutionLabels[detail.finding.resolution]
            : "无异常记录"
        }}</strong>
      </p>
      <p>
        应用 / 场景<br />{{ detail.summary.appId }} /
        {{ detail.summary.sceneId }}
      </p>
      <p>
        计划 / 阶段<br />{{ detail.summary.planId }} /
        {{ detail.summary.stage }}
      </p>
      <p>
        创建 / 更新时间<br />{{ time(detail.summary.createdAt) }}<br />{{
          time(detail.summary.updatedAt)
        }}
      </p>
    </div>
    <p class="hint">
      数据齐备截止：{{
        time(detail.summary.deadlineAt)
      }}。各执行任务有独立截止时间。等待、仅观察、缺数均不代表质量通过。
    </p>
    <h3>各侧采集数据</h3>
    <div class="obs-sides">
      <article v-for="side in sides" :key="side" class="obs-evidence">
        <h4>{{ side }}</h4>
        <template v-if="detail.instance.results[side]">
          <p class="hint">
            采集时间：{{ time(detail.instance.results[side].observedAt)
            }}<br />事件：{{ detail.instance.results[side].eventId }}
          </p>
          <details open>
            <summary>业务结果 result</summary>
            <pre>{{ json(detail.instance.results[side].result) }}</pre>
          </details>
          <details>
            <summary>输入 input</summary>
            <pre>{{ json(detail.instance.results[side].input) }}</pre>
          </details>
          <details>
            <summary>上下文 context / evidence</summary>
            <pre>{{ json(detail.instance.results[side].evidence) }}</pre>
          </details>
          <p
            v-if="detail.instance.results[side].executionError"
            class="notice error"
          >
            {{ json(detail.instance.results[side].executionError) }}
          </p>
        </template>
        <p v-else class="notice error">此侧尚未到达，不能按结果一致处理。</p>
      </article>
    </div>
    <h3>逐规则验证结果</h3>
    <p v-if="!checks.length" class="notice">
      尚无规则报告。可检查任务状态；仅观察场景不生成质量判定。
    </p>
    <article v-for="c in checks" :key="c.taskId + c.checkId" class="obs-check">
      <h4>
        {{ c.checkId }} · {{ checkLabels[c.status] || c.status }}
        <small
          >{{ c.required ? "必选规则" : "非必选规则" }} ·
          {{ c.executorRef }}</small
        >
      </h4>
      <p>
        {{ c.reasonCode || "未提供原因码" }}
        <span v-if="c.message">· {{ c.message }}</span>
      </p>
      <div class="obs-sides">
        <div>
          <strong>预期值 expected</strong>
          <pre>{{ json(c.expected) }}</pre>
        </div>
        <div>
          <strong>实际值 actual</strong>
          <pre>{{ json(c.actual) }}</pre>
        </div>
      </div>
      <details>
        <summary>规则诊断证据</summary>
        <pre>{{ json(c.evidence) }}</pre>
      </details>
    </article>
    <details>
      <summary>执行任务与截止时间</summary>
      <ul>
        <li v-for="t in detail.instance.tasks" :key="t.task.taskId">
          {{ t.task.executorRef }} · {{ t.status }} ·
          {{ time(t.task.deadlineAt) }} · {{ t.task.taskId }}
        </li>
      </ul>
    </details>
    <details>
      <summary>本实例使用的冻结规则计划</summary>
      <pre>{{ json(detail.instance.plan) }}</pre>
    </details>
    <div v-if="detail.finding">
      <h3>异常处理</h3>
      <p class="hint">
        “已修复”必须关联同应用、场景、业务键和阶段的另一条通过实例；原始比对结果保留。
      </p>
      <p>
        最后处理者：{{ detail.finding.owner || "—" }} ·
        {{ time(detail.finding.updatedAt) }}
      </p>
      <p v-if="!detail.canHandle" class="notice">
        当前身份仅可查看，归属应用或管理员可处理。
      </p>
      <form @submit.prevent="submit">
        <fieldset class="workspace" :disabled="busy || !detail.canHandle">
          <label class="field"
            >处理状态<select v-model="form.resolution">
              <option
                v-for="(label, key) in resolutionLabels"
                :key="key"
                :value="key"
              >
                {{ label }}
              </option>
            </select></label
          >
          <label v-if="form.resolution === 'FIXED'" class="field"
            >通过的重验实例标识<input
              v-model="form.verifiedCaseId"
              required
              placeholder="另一个 PASS / MATCH 实例的 caseId"
          /></label>
          <label class="field"
            >处理说明<textarea
              v-model="form.note"
              required
              rows="3"
              placeholder="说明根因、修复或认定依据"
            />
          </label>
          <button class="primary" type="submit">保存处理</button>
        </fieldset>
      </form>
      <details open>
        <summary>处理与结果变更历史</summary>
        <ul>
          <li v-for="(h, i) in detail.finding.history" :key="i">{{ h }}</li>
        </ul>
      </details>
    </div>
  </section>
</template>
