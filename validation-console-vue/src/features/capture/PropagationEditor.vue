<script setup lang="ts">
import { computed, inject } from "vue";
import { WorkbenchKey } from "../../state/workbench";
/** 上下文通道独立于采集键来源；仅生成配置，不在浏览器探测中间件版本。 */
const w = inject(WorkbenchKey)!;
/** 当前草稿中的通道集合，旧草稿通过 normalizeDesign 补齐。 */
const channels = computed(() => w.design.value.propagation.channels);
/** 添加场景专用的关闭通道，必须由用户显式选择传递方式。 */
function addChannel() {
  const name = prompt(
    "逻辑通道名称（集成过滤器按此名称调用）",
    w.design.value.plan.sceneId + "-rpc",
  );
  if (!name) return;
  if (
    !/^[A-Za-z0-9_.-]{1,128}$/.test(name) ||
    Object.hasOwn(channels.value, name)
  ) {
    w.error.value = "通道名仅限字母、数字、点、下划线和短横线，且不能重复";
    return;
  }
  const next = { ...channels.value };
  Object.defineProperty(next, name, {
    enumerable: true,
    configurable: true,
    writable: true,
    value: {
      mode: "DISABLED",
      adapterId: "",
      inject: true,
      extract: true,
      scenes: [w.design.value.plan.sceneId],
      unsupportedPolicy: "DISABLE_AND_COUNT",
    },
  });
  w.design.value.propagation.channels = next;
}
/** 将逗号分隔的白名单转成数组，服务端继续校验合法性。 */
function updateScenes(name: string, event: Event) {
  channels.value[name].scenes = (event.target as HTMLInputElement).value
    .split(",")
    .map((s) => s.trim())
    .filter(Boolean);
}
</script>
<template>
  <section class="panel">
    <div class="section-heading">
      <h2>跨系统上下文传递</h2>
      <button @click="addChannel">添加通道</button>
    </div>
    <p class="hint">
      默认关闭。按业务字段关联不依赖透传；上下文关联需要共享入口及完整传递链路。HTTP/ROCKETMQ
      的实际支持情况由接入端适配器检查，配置不会自动安装过滤器。
    </p>
    <p v-if="!Object.keys(channels).length" class="hint">
      尚未配置通道，所有中间件透传关闭。
    </p>
    <div v-for="(channel, name) in channels" :key="name">
      <div class="section-heading">
        <h3>{{ name }}</h3>
        <button class="danger" @click="delete channels[name]">删除通道</button>
      </div>
      <div class="grid three">
        <label class="field"
          >传递方式<select v-model="channel.mode">
            <option value="DISABLED">关闭</option>
            <option value="EXPLICIT">显式附件 Map</option>
            <option value="MIDDLEWARE">中间件适配器</option>
          </select></label
        >
        <label v-if="channel.mode === 'MIDDLEWARE'" class="field"
          >适配器标识<input
            v-model="channel.adapterId"
            placeholder="已注册适配器的 id"
        /></label>
        <label class="field"
          >适配器缺失或不兼容<select v-model="channel.unsupportedPolicy">
            <option value="DISABLE_AND_COUNT">禁用该通道并记录</option>
            <option value="FAIL_STARTUP">SDK 启动失败</option>
          </select></label
        >
        <label class="field"
          >场景白名单（英文逗号分隔）<input
            :value="channel.scenes.join(',')"
            @change="updateScenes(String(name), $event)"
        /></label>
      </div>
      <div class="actions">
        <label class="checkline"
          ><input type="checkbox" v-model="channel.inject" />发送端注入</label
        ><label class="checkline"
          ><input type="checkbox" v-model="channel.extract" />接收端恢复</label
        >
      </div>
    </div>
    <p class="hint">
      运行时缺少上下文不会自动切换业务键规则。上下文采集点会记录失败；两端应使用同一关联方案。
    </p>
  </section>
</template>
