<script setup lang="ts">
import { inject, reactive, ref } from "vue";
import { WorkbenchKey } from "../../state/workbench";
import { labels } from "../../shared/labels";
import type { Scene } from "../../types";
/** 场景列表、游标翻页、跨页选择与复制。打开和复制前保护未保存编辑。 */
const w = inject(WorkbenchKey)!;
const copying = ref<Scene | null>(null);
const target = reactive({
  targetAppId: "",
  targetSceneId: "",
  targetPlanId: "",
  title: "",
});
function canReplace() {
  return !w.dirty.value || confirm("当前草稿有未保存内容，确认替换？");
}
function open(row: Scene) {
  if (canReplace()) void w.open(row);
}
function startCopy(row: Scene) {
  if (!canReplace()) return;
  copying.value = row;
  Object.assign(target, {
    targetAppId: row.appId,
    targetSceneId: row.sceneId + "_COPY",
    targetPlanId: (row.publishedPlanId || "plan") + "_COPY",
    title: (row.title || row.sceneId) + "（副本）",
  });
}
async function copy() {
  await w.copyScene(copying.value!, { ...target });
  if (!w.error.value) copying.value = null;
}
function change(row: Scene, status: string) {
  const note = prompt(
    status === "OFFLINE"
      ? "下线后场景只读，不能直接恢复。请输入说明："
      : "更改平台接收状态，SDK 不会自动同步。请输入说明：",
    "",
  );
  if (note !== null) void w.changeState(row, status, note);
}
function select(row: Scene, e: Event) {
  if ((e.target as HTMLInputElement).checked) w.selected.set(row.sceneKey, row);
  else w.selected.delete(row.sceneKey);
}
</script>
<template>
  <section class="panel">
    <div class="section-heading">
      <div>
        <h2>应用与场景</h2>
        <p>采集配置、比对规则和样例统一管理。</p>
      </div>
      <button
        class="primary"
        @click="w.view.value = 'onboarding'"
      >
        新建场景
      </button>
    </div>
    <div class="grid three">
      <label class="field"
        >应用标识<input
          v-model="w.filters.appId"
          placeholder="精确匹配" /></label
      ><label class="field"
        >场景标识<input
          v-model="w.filters.sceneId"
          placeholder="精确匹配" /></label
      ><label class="field"
        >平台状态<select v-model="w.filters.status">
          <option value="">全部</option>
          <option
            v-for="s in ['DRAFT', 'ACTIVE', 'PAUSED', 'OFFLINE']"
            :key="s"
            :value="s"
          >
            {{ labels[s] }}
          </option>
        </select></label
      >
    </div>
    <div class="actions">
      <button class="primary" @click="w.list()">查询场景</button
      ><button @click="w.view.value = 'editor'">继续编辑草稿</button>
    </div>
  </section>
  <section v-if="copying" class="panel">
    <h2>复制为新场景</h2>
    <div class="grid">
      <label class="field">目标应用<input v-model="target.targetAppId" /></label
      ><label class="field"
        >目标场景<input v-model="target.targetSceneId" /></label
      ><label class="field"
        >新规则计划<input v-model="target.targetPlanId" /></label
      ><label class="field">名称<input v-model="target.title" /></label>
    </div>
    <div class="actions">
      <button class="primary" @click="copy">确认复制</button
      ><button @click="copying = null">取消</button>
    </div>
  </section>
  <section class="panel">
    <div class="section-heading">
      <h2>
        已保存场景 <span class="count">{{ w.rows.value.length }}</span>
      </h2>
      <div class="actions">
        <input
          v-model="w.producer.value"
          aria-label="实际生产者"
          placeholder="多生产者时填写实际生产者"
        /><button @click="w.downloadPublished([...w.selected.values()])">
          合并导出选中场景
        </button>
      </div>
    </div>
    <p class="hint">
      暂停／下线只阻止新实例，已接收实例继续比对。SDK
      仍使用本地配置；导出暂停／下线场景时采样比例为 0。
    </p>
    <div class="table-scroll">
      <table>
        <thead>
          <tr>
            <th>选择</th>
            <th>应用 / 场景</th>
            <th>名称 / 负责人</th>
            <th>状态</th>
            <th>已发布计划</th>
            <th>操作</th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="row in w.rows.value" :key="row.sceneKey">
            <td>
              <input
                type="checkbox"
                :aria-label="'选择 ' + row.sceneId"
                :disabled="!row.publishedKey"
                :checked="w.selected.has(row.sceneKey)"
                @change="select(row, $event)"
              />
            </td>
            <td>
              <strong>{{ row.sceneId }}</strong
              ><small>{{ row.appId }}</small>
            </td>
            <td>
              {{ row.title || "—" }}<small>{{ row.owner || "—" }}</small>
            </td>
            <td>
              <span class="badge" :class="row.status">{{
                labels[row.status]
              }}</span>
            </td>
            <td>{{ row.publishedPlanId || "未发布" }}</td>
            <td>
              <div class="actions compact">
                <button @click="open(row)">打开</button
                ><button @click="startCopy(row)">复制</button
                ><button @click="w.showHistory(row)">历史</button
                ><button
                  v-if="row.publishedKey"
                  @click="w.downloadPublished([row])"
                >
                  采集配置</button
                ><button v-if="row.publishedKey" @click="w.viewPlan(row)">
                  平台规则</button
                ><button
                  v-if="row.status === 'ACTIVE'"
                  @click="change(row, 'PAUSED')"
                >
                  暂停</button
                ><button
                  v-if="row.status === 'PAUSED'"
                  @click="change(row, 'ACTIVE')"
                >
                  恢复接收</button
                ><button
                  v-if="row.status !== 'OFFLINE'"
                  class="danger"
                  @click="change(row, 'OFFLINE')"
                >
                  下线
                </button>
              </div>
            </td>
          </tr>
        </tbody>
      </table>
    </div>
    <p v-if="!w.rows.value.length" class="empty">
      暂无场景。连接平台后查询，或载入限额限次样例开始配置。
    </p>
    <div class="actions">
      <button @click="w.list()">首页</button
      ><button :disabled="!w.next.value" @click="w.list(w.next.value)">
        下一页</button
      ><span>已选 {{ w.selected.size }} 个场景</span>
    </div>
  </section>
</template>
