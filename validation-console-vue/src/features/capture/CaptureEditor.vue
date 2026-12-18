<script setup lang="ts">
import { computed, inject } from "vue";
import { WorkbenchKey } from "../../state/workbench";
import PropagationEditor from "./PropagationEditor.vue";
import JsonEditor from "../../components/JsonEditor.vue";
import { clone, fieldPaths, getAt, parseJson } from "../../shared/json";
import type { Json } from "../../types";
/** 样例和采集路径编辑；最终配置生成与参数校验均由平台执行。 */
const w = inject(WorkbenchKey)!;
const d = computed(() => w.design.value);
const deliveryFields = [
  ["workerThreads", "工作线程数"],
  ["queueCapacity", "队列容量"],
  ["sendAttempts", "发送次数"],
  ["sendTimeoutMs", "发送总预算（毫秒）"],
  ["maxSnapshotBytes", "快照字节上限"],
  ["maxSnapshotDepth", "快照深度上限"],
  ["shutdownTimeoutMs", "关闭等待（毫秒）"],
] as const;
function addPoint() {
  if (d.value.points.length >= 16) {
    w.error.value = "最多 16 个数据侧";
    return;
  }
  const p = clone(d.value.points[0]);
  p.binding.bindingId = "capture-" + Date.now();
  p.binding.side = "SIDE_" + (d.value.points.length + 1);
  d.value.points.push(p);
}
function addKey(index: number) {
  const name = prompt("关联字段统一名称，如 requestId", "requestId");
  if (!name) return;
  Object.defineProperty(d.value.points[index].binding.keyPaths, name, {
    value: "",
    enumerable: true,
    writable: true,
    configurable: true,
  });
}
async function upload(index: number, e: Event) {
  const input = e.target as HTMLInputElement;
  const f = input.files?.[0];
  if (!f) return;
  await w.run(async () => {
    if (f.size > 1048576) throw Error("样例不能超过 1 MiB");
    const value = parseJson(await f.text());
    if (!value || typeof value !== "object" || Array.isArray(value))
      throw Error("样例根必须是对象");
    d.value.points[index].sample = value as Json;
  });
  input.value = "";
}
</script>
<template>
  <section class="panel">
    <h2>采集与关联</h2>
    <div class="grid three">
      <label class="field"
        >采样比例<input
          v-model.number="d.sampleRate"
          type="number"
          min="0"
          max="1"
          step="0.01" /></label
      ><label class="field">运行批次<input v-model="d.runId" /></label
      ><label class="field"
        >关联方式<select v-model="d.correlationMode">
          <option value="RULE">规则取键 · 双侧各自提取相同业务键</option>
          <option value="CONTEXT">上下文 · 入口建立共享关联键</option>
        </select></label
      >
    </div>
    <template v-if="d.correlationMode === 'CONTEXT'"
      ><label class="field"
        >共享入口方法签名<input
          v-model="d.scopeMethod"
          placeholder="完整类名#方法名(参数类型)" /></label
      ><label class="checkline"
        ><input type="checkbox" v-model="d.sharedContextProvided" />
        已通过注解或 SDK 建立并传播共享上下文</label
      ></template
    >
    <p class="hint">
      关联键名称两侧保持一致，取值路径可不同。args/result/context
      是方法采集根；依据快照用于平台单边校验。
    </p>
  </section>
  <PropagationEditor />
  <section class="panel">
    <h2>上报与线程隔离</h2>
    <div class="grid three">
      <label class="field"
        >投递方式<select v-model="d.deliveryMode">
          <option value="ASYNC">ASYNC · 异步</option>
          <option value="SYNC">SYNC · 同步</option>
        </select></label
      ><label class="field"
        >队列满策略<select v-model="d.overflowPolicy">
          <option value="DROP_AND_COUNT">DROP_AND_COUNT · 丢弃并计数</option>
          <option value="CALLER_RUNS">CALLER_RUNS · 调用线程执行</option>
        </select></label
      ><label v-for="[key, title] in deliveryFields" :key="key" class="field"
        >{{ title }}<input v-model.number="d[key]" type="number" min="1"
      /></label>
    </div>
    <p
      class="callout"
      v-if="d.deliveryMode === 'SYNC' || d.overflowPolicy === 'CALLER_RUNS'"
    >
      同步上报或调用线程回退会增加业务请求耗时。
    </p>
  </section>
  <section v-for="(p, index) in d.points" :key="index" class="panel">
    <div class="section-heading">
      <h2>采集侧 {{ p.binding.side || index + 1 }}</h2>
      <button
        class="danger"
        :disabled="d.points.length <= 1"
        @click="d.points.splice(index, 1)"
      >
        删除采集侧
      </button>
    </div>
    <div class="grid three">
      <label class="field"
        >采集点标识<input v-model="p.binding.bindingId" /></label
      ><label class="field">side<input v-model="p.binding.side" /></label
      ><label class="field">生产者身份<input v-model="p.principal" /></label
      ><label class="field full"
        >采集方法完整签名<input
          v-model="p.method"
          placeholder="留空时使用注解或显式 SDK 绑定" /></label
      ><label class="field"
        >采集时机<select v-model="p.timing">
          <option value="RETURN">方法返回</option>
          <option value="AFTER_COMMIT">事务提交后</option>
        </select></label
      >
    </div>
    <div class="split">
      <div>
        <JsonEditor
          object-only
          v-model="p.sample"
          label="原始样例（args / result / context）"
          :rows="14"
        /><label class="field"
          >从文件载入样例<input
            type="file"
            accept=".json,application/json"
            @change="upload(index, $event)"
        /></label>
      </div>
      <div>
        <datalist :id="'paths-' + index">
          <option
            v-for="path in fieldPaths(p.sample)"
            :key="path"
            :value="path"
          /></datalist
        ><label class="field"
          >结果路径<input
            v-model="p.binding.resultPath"
            :list="'paths-' + index" /></label
        ><label class="field"
          >依据路径<input
            v-model="p.binding.contextPath"
            :list="'paths-' + index"
        /></label>
        <label class="field"
          >稳定观测时间路径（可选）<input
            v-model="p.binding.observedAtPath"
            :list="'paths-' + index"
            placeholder="业务发生时间的 JSON Pointer"
        /></label>
        <h3>关联字段</h3>
        <div
          v-for="(_path, name) in p.binding.keyPaths"
          :key="name"
          class="actions"
        >
          <label class="field grow"
            >{{ name
            }}<input
              v-model="p.binding.keyPaths[name]"
              :list="'paths-' + index" /></label
          ><button class="danger" @click="delete p.binding.keyPaths[name]">
            删除
          </button>
        </div>
        <button @click="addKey(index)">添加关联字段</button>
        <details>
          <summary>关联值转换配置</summary>
          <JsonEditor
            object-only
            v-model="p.binding.keyTransforms"
            label="keyTransforms"
          />
        </details>
      </div>
    </div>
    <details>
      <summary>提取预览与字段路径</summary>
      <JsonEditor
        :model-value="{
          result: getAt(p.sample, p.binding.resultPath),
          evidence: getAt(p.sample, p.binding.contextPath),
        }"
        label="提取结果"
        readonly
      />
      <div class="path-list">
        <code v-for="path in fieldPaths(p.sample)" :key="path">{{
          path || "（根对象）"
        }}</code>
      </div>
    </details>
  </section>
  <button class="secondary" @click="addPoint">添加采集侧</button>
</template>
