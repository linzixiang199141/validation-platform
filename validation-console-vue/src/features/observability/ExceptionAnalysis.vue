<script setup lang="ts">
import { computed, ref, watch } from "vue";
import type { Overview, FailureGroup } from "./types";
import { statusLabels, checkLabels } from "./labels";
/** 原因分析只显示保存的规则结果；根因需结合详情证据定位，不自动推断业务错误。 */
const props = defineProps<{ data: Overview; busy: boolean }>();
/** 将原因组及实例状态作为明确筛选传给父页面。 */
defineEmits<{ drill: [group: FailureGroup]; status: [value: string] }>();
/** 浏览器内对已返回异常分组分页，避免大量 DOM。 */
const index = ref(0);
/** 当前页最多二十个原因组。 */
const groups = computed(() =>
  props.data.failures.slice(index.value * 20, (index.value + 1) * 20),
);
/** 查询变化重置原因分组页码。 */
watch(
  () => props.data,
  () => {
    index.value = 0;
  },
);
</script>
<template>
  <section class="panel">
    <h2>异常分析</h2>
    <p class="hint">
      基于
      {{
        data.total
      }}
      个可见实例的当前数据。规则数与实例数分开统计，一次请求可有多条异常规则。
    </p>
    <div class="obs-distribution">
      <button
        v-for="status in ['DIFF', 'MISSING', 'ERROR', 'UNCOMPARABLE', 'WAIT']"
        :key="status"
        :disabled="busy"
        @click="$emit('status', status)"
      >
        <span>{{ statusLabels[status] }}</span
        ><strong>{{ data.statuses[status] || 0 }}</strong>
      </button>
    </div>
    <h3>规则异常原因排行</h3>
    <p class="hint">
      按计划、规则、原因码、规则状态分组；包含非必选规则。缺数或尚未执行可能没有规则报告，请从上方状态进入实例。
    </p>
    <div class="obs-table-wrap">
      <table>
        <thead>
          <tr>
            <th>计划 / 规则</th>
            <th>原因码</th>
            <th>规则状态</th>
            <th>必选</th>
            <th>影响实例</th>
            <th>规则记录</th>
            <th>操作</th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="(g, i) in groups" :key="i">
            <td>
              {{ g.planId }}<small class="obs-line">{{ g.checkId }}</small>
            </td>
            <td>{{ g.reasonCode || "未提供原因码" }}</td>
            <td>{{ checkLabels[g.status] || g.status }}</td>
            <td>{{ g.required ? "是" : "否" }}</td>
            <td>{{ g.cases }}</td>
            <td>{{ g.checks }}</td>
            <td>
              <button :disabled="busy" @click="$emit('drill', g)">
                查看实例
              </button>
            </td>
          </tr>
        </tbody>
      </table>
    </div>
    <p v-if="!data.failures.length" class="notice">
      此范围没有已记录的异常规则；请同时关注缺数、等待和执行状态。
    </p>
    <div v-if="data.failures.length > 20" class="actions">
      <button :disabled="index === 0" @click="index--">上一组</button
      ><span>第 {{ index + 1 }} 页 / 共 {{ data.failures.length }} 组</span
      ><button
        :disabled="(index + 1) * 20 >= data.failures.length"
        @click="index++"
      >
        下一组
      </button>
    </div>
  </section>
</template>
