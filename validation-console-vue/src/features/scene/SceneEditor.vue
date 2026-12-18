<script setup lang="ts">
import { computed, inject } from "vue";
import { WorkbenchKey } from "../../state/workbench";
import { labels } from "../../shared/labels";
import type { ValidationType, ExecutorType } from "../../types";
/** 场景类型与执行方式独立配置，切换类型不会静默删除用户规则。 */
const w = inject(WorkbenchKey)!;
const d = computed(() => w.design.value);
function changeType(e: Event) {
  const value = (e.target as HTMLSelectElement).value as ValidationType;
  if (
    value === "OBSERVE_ONLY" &&
    d.value.plan.checks.length &&
    !confirm("仅观测不运行规则，是否清空当前检查项？")
  ) {
    (e.target as HTMLSelectElement).value = d.value.plan.validationType;
    return;
  }
  d.value.plan.validationType = value;
  if (value === "OBSERVE_ONLY") d.value.plan.checks = [];
}
function addExecutor() {
  const id = prompt(
    "执行器引用",
    "platform_" + (Object.keys(d.value.plan.executors).length + 1),
  );
  if (!id) return;
  if (Object.hasOwn(d.value.plan.executors, id)) {
    w.error.value = "执行器引用已经存在";
    return;
  }
  Object.defineProperty(d.value.plan.executors, id, {
    enumerable: true,
    configurable: true,
    writable: true,
    value: {
      type: "BUILTIN",
      principal: "platform",
      executorRef: id,
      timeoutMs: 5000,
    },
  });
}
function changeExecutor(key: string, e: Event) {
  const type = (e.target as HTMLSelectElement).value as ExecutorType;
  d.value.plan.executors[key].type = type;
}
</script>
<template>
  <section class="panel">
    <h2>验证目标</h2>
    <div class="grid three">
      <label class="field"
        >ValidationType<select
          :value="d.plan.validationType"
          @change="changeType"
        >
          <option
            v-for="t in w.catalog.value?.validationTypes || [
              'PAIR_COMPARE',
              'SINGLE_VALIDATE',
              'OBSERVE_ONLY',
            ]"
            :value="t"
            :key="t"
          >
            {{ labels[t] }}
          </option>
        </select></label
      ><label class="field"
        >应用标识<input
          v-model="d.plan.appId"
          :readonly="!!w.current.value" /></label
      ><label class="field"
        >场景标识<input
          v-model="d.plan.sceneId"
          :readonly="!!w.current.value" /></label
      ><label class="field"
        >规则计划标识<input v-model="d.plan.planId" /><small
          >已发布计划不可覆盖，改动规则后填写新的计划标识。</small
        ></label
      ><label class="field"
        >数据到齐等待（毫秒）<input
          v-model.number="d.plan.evidenceTimeoutMs"
          type="number"
          min="1" /></label
      ><label class="field"
        >数据阶段<input v-model="d.stage" placeholder="CALCULATION / COMMIT"
      /></label>
    </div>
    <p class="hint">
      双边比对关联多侧结果；单边校验使用业务依据计算预期。仅观测不会认定质量通过。切换为单边后，请在采集配置中保留所需侧，并调整引用规则。
    </p>
  </section>
  <section class="panel">
    <div class="section-heading">
      <h2>执行方式</h2>
      <button @click="addExecutor">添加执行器</button>
    </div>
    <div v-for="(executor, key) in d.plan.executors" :key="key" class="inset">
      <h3>{{ key }}</h3>
      <div class="grid three">
        <label class="field"
          >ExecutorType<select
            :value="executor.type"
            @change="changeExecutor(String(key), $event)"
          >
            <option
              v-for="t in w.catalog.value?.executorTypes || [
                'BUILTIN',
                'SCRIPT',
              ]"
              :key="t"
              :value="t"
              :disabled="
                w.catalog.value
                  ? !w.catalog.value.availableExecutorTypes.includes(
                      t as ExecutorType,
                    )
                  : t !== 'BUILTIN'
              "
            >
              {{ labels[t]
              }}{{
                w.catalog.value &&
                !w.catalog.value.availableExecutorTypes.includes(
                  t as ExecutorType,
                )
                  ? "（未部署）"
                  : ""
              }}
            </option>
          </select></label
        ><label class="field"
          >执行者身份<input v-model="executor.principal" /></label
        ><label class="field"
          >超时（毫秒）<input
            v-model.number="executor.timeoutMs"
            type="number"
            min="1" /></label
        ><label class="field"
          >调用引用<input v-model="executor.executorRef"
        /></label>
      </div>
      <label v-if="['RPC', 'REMOTE'].includes(executor.type)" class="field"
        >远程执行地址<input
          v-model="executor.endpoint"
          placeholder="部署配置允许的地址"
      /></label>
      <button
        class="danger"
        :disabled="d.plan.checks.some((r) => r.executorRef === key)"
        @click="delete d.plan.executors[key]"
      >
        删除未引用的执行器
      </button>
    </div>
    <p class="hint">
      平台扩展和远程模式按实际部署目录开放；Lua 脚本由平台执行。
    </p>
  </section>
</template>
