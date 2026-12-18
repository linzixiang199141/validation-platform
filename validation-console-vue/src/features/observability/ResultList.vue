<script setup lang="ts">
import type { Page } from "./types";
import { time, statusLabels, resolutionLabels, typeLabels } from "./labels";
/** 轻量实例表，仅在打开详情时读取各侧采集 JSON。 */
defineProps<{ page: Page; busy: boolean }>();
/** 将实例选择和下一页交回状态层处理。 */
defineEmits<{ open: [id: string]; next: [] }>();
</script>
<template>
  <section class="panel">
    <h2>
      对账实例 <small>本页 {{ page.rows.length }} 条</small>
    </h2>
    <p class="hint">
      创建时间倒序；“当前结果”与“人工处理”独立。不会因标记已处理而改写比对结果。
    </p>
    <div class="obs-table-wrap">
      <table>
        <thead>
          <tr>
            <th>业务关联键 / 实例</th>
            <th>计划 / 数据阶段</th>
            <th>校验类型</th>
            <th>当前结果</th>
            <th>人工处理</th>
            <th>创建时间</th>
            <th>操作</th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="row in page.rows" :key="row.caseId">
            <td>
              <strong>{{ row.matchKey }}</strong
              ><small class="obs-id" :title="row.caseId">{{
                row.caseId
              }}</small>
            </td>
            <td>
              {{ row.planId
              }}<small class="obs-line"
                >{{ row.stage }} · {{ row.runId }}</small
              >
            </td>
            <td>{{ typeLabels[row.validationType] || row.validationType }}</td>
            <td>
              <span class="obs-status" :data-state="row.status">{{
                statusLabels[row.status] || row.status
              }}</span>
            </td>
            <td>
              {{
                row.resolution
                  ? resolutionLabels[row.resolution] || row.resolution
                  : "—"
              }}
            </td>
            <td>{{ time(row.createdAt) }}</td>
            <td>
              <button :disabled="busy" @click="$emit('open', row.caseId)">
                详情
              </button>
            </td>
          </tr>
        </tbody>
      </table>
    </div>
    <p v-if="!page.rows.length" class="notice">
      此条件下没有可见实例。发布配置后还需要上报采集数据才会产生结果。
    </p>
    <div class="actions">
      <button v-if="page.beforeCaseId" :disabled="busy" @click="$emit('next')">
        下一页</button
      ><span v-else class="hint">已到末页</span>
    </div>
  </section>
</template>
