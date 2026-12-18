<script setup lang="ts">
import { inject } from "vue";
import { WorkbenchKey } from "../../state/workbench";
import { labels } from "../../shared/labels";
/** 历史恢复仅修改草稿；使用当前场景并发序号，拒绝过期操作。 */
const w = inject(WorkbenchKey)!;
function restore(revision: number) {
  if (w.dirty.value && !confirm("恢复将替换当前未保存编辑，是否继续？")) return;
  if (confirm("将此历史恢复到草稿？已发布配置保持当前值。"))
    void w.restore(revision);
}
</script>
<template>
  <section v-if="w.historyScene.value" class="panel">
    <div class="section-heading">
      <div>
        <h2>场景操作历史</h2>
        <p>
          {{ w.historyScene.value.appId }} / {{ w.historyScene.value.sceneId }}
        </p>
      </div>
      <button @click="w.list()">返回场景列表</button>
    </div>
    <p class="hint">
      历史内容只读；恢复后需重新试算、发布。下线场景不能直接恢复。
    </p>
    <div class="table-scroll">
      <table>
        <thead>
          <tr>
            <th>序号</th>
            <th>操作</th>
            <th>状态</th>
            <th>操作者</th>
            <th>说明</th>
            <th>操作</th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="h in w.history.value" :key="h.revision">
            <td>{{ h.revision }}</td>
            <td>{{ h.operation }}</td>
            <td>{{ labels[h.status] || h.status }}</td>
            <td>{{ h.actor }}</td>
            <td>{{ h.note || "—" }}</td>
            <td>
              <div class="actions">
                <button @click="w.inspectHistory(h.revision)">
                  查看 / 下载</button
                ><button
                  :disabled="w.historyScene.value.status === 'OFFLINE'"
                  @click="restore(h.revision)"
                >
                  恢复为草稿
                </button>
              </div>
            </td>
          </tr>
        </tbody>
      </table>
    </div>
    <div class="actions">
      <button @click="w.showHistory(w.historyScene.value)">最近记录</button
      ><button
        :disabled="!w.historyBefore.value"
        @click="w.showHistory(w.historyScene.value, w.historyBefore.value)"
      >
        更早记录
      </button>
    </div>
  </section>
</template>
