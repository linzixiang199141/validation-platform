<script setup lang="ts">
import { inject } from "vue";
import { WorkbenchKey } from "../state/workbench";
import { copyText, download } from "../shared/json";
import JsonEditor from "./JsonEditor.vue";
/** 冻结产物展示与复制下载，文件内容由服务端直接返回。 */
const w = inject(WorkbenchKey)!;
function copy() {
  void w.run(async () => {
    await copyText(w.artifact.value!.value);
    w.message.value = "内容已复制";
  });
}
</script>
<template>
  <section v-if="w.artifact.value" class="panel">
    <div class="section-heading">
      <h2>{{ w.artifact.value.title }}</h2>
      <button @click="w.artifact.value = null">收起</button>
    </div>
    <p>{{ w.artifact.value.message }}</p>
    <div class="actions">
      <button @click="copy">复制内容</button
      ><button
        class="primary"
        @click="download(w.artifact.value.name, w.artifact.value.value)"
      >
        下载 {{ w.artifact.value.name }}
      </button>
    </div>
    <JsonEditor
      :model-value="w.artifact.value.value"
      label="配置正文"
      readonly
      :rows="16"
    />
  </section>
</template>
