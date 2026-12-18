<script setup lang="ts">
import { computed, inject } from "vue";
import { WorkbenchKey } from "../../state/workbench";
import { defaultParams, sampleDesign } from "../../domain/design";
import { clone, fieldPaths, getAt } from "../../shared/json";
import { labels, catalogLabel } from "../../shared/labels";
import type { Rule, RuleMode, RuleParams } from "../../types";
import ExpressionEditor from "./ExpressionEditor.vue";
import OperatorParams from "./OperatorParams.vue";
import JsonEditor from "../../components/JsonEditor.vue";
/** 规则页面只编排声明式参数，目录、校验、试算均取自平台。 */
const w = inject(WorkbenchKey)!;
const d = computed(() => w.design.value);
const root = computed(() => ({
  results: Object.fromEntries(
    d.value.points.map((p) => [
      p.binding.side,
      {
        result: getAt(p.sample, p.binding.resultPath),
        evidence: getAt(p.sample, p.binding.contextPath),
      },
    ]),
  ),
}));
const paths = computed(() => fieldPaths(root.value));
function addRule(template?: Rule) {
  const rule = template
    ? clone(template)
    : {
        checkId: "CUSTOM",
        mode: "FIELD_COMPARE" as RuleMode,
        executorRef: Object.keys(d.value.plan.executors)[0] || "platform",
        validatorId: "BUILTIN",
        required: true,
        params: defaultParams("FIELD_COMPARE", []),
      };
  const base = rule.checkId;
  let i = 2;
  while (d.value.plan.checks.some((r) => r.checkId === rule.checkId))
    rule.checkId = base + "_" + i++;
  if (!d.value.plan.executors[rule.executorRef])
    rule.executorRef = Object.keys(d.value.plan.executors)[0] || "";
  d.value.plan.checks.push(rule);
}
function changeMode(rule: Rule, e: Event) {
  const mode = (e.target as HTMLSelectElement).value as RuleMode;
  if (!confirm("切换规则模式将重置此项参数，是否继续？")) {
    (e.target as HTMLSelectElement).value = rule.mode;
    return;
  }
  rule.mode = mode;
  rule.params = defaultParams(
    mode,
    d.value.points.map((p) => p.binding.side),
  );
}
function changeExecutor(rule: Rule, e: Event) {
  const key = (e.target as HTMLSelectElement).value;
  if (!confirm("切换执行器将重置此项参数，是否继续？")) {
    (e.target as HTMLSelectElement).value = rule.executorRef;
    return;
  }
  rule.executorRef = key;
  rule.validatorId = "BUILTIN";
  rule.params =
    d.value.plan.executors[key]?.type === "SCRIPT"
      ? { script: "return input.results.CANDIDATE.result.allowed == true" }
      : defaultParams(
          rule.mode,
          d.value.points.map((p) => p.binding.side),
        );
}
function setCondition(rule: Rule, e: Event) {
  if ((e.target as HTMLInputElement).checked)
    rule.params.when = { literal: true };
  else delete rule.params.when;
}
</script>
<template>
  <section v-if="d.plan.validationType === 'OBSERVE_ONLY'" class="panel">
    <h2>仅观测</h2>
    <p>采集数据后只记录观测结果，不能认定质量通过。</p>
  </section>
  <section v-else-if="!w.catalog.value" class="panel">
    <h2>请先连接平台</h2>
    <p>规则模式、执行器和算子选项从服务端目录加载。</p>
  </section>
  <template v-else
    ><section class="panel">
      <div class="section-heading">
        <h2>规则编排</h2>
        <span class="badge"
          >{{ w.catalog.value.operators.length }} 项平台算子</span
        >
      </div>
      <div class="actions">
        <button
          v-for="r in sampleDesign().plan.checks"
          :key="r.checkId"
          @click="addRule(r)"
        >
          ＋ {{ r.checkId }}</button
        ><button class="primary" @click="addRule()">添加自定义规则</button>
      </div>
      <p class="hint">
        限额限次模板按“已使用量不含本次、达到上限允许”计算。金额使用字符串和
        DECIMAL，请按业务口径调整。
      </p>
    </section>
    <section
      v-for="(rule, i) in d.plan.checks"
      :key="i"
      class="panel rule-card"
    >
      <div class="section-heading">
        <h2>检查项 {{ i + 1 }}</h2>
        <button class="danger" @click="d.plan.checks.splice(i, 1)">
          删除检查项
        </button>
      </div>
      <div class="grid three">
        <label class="field">规则标识<input v-model="rule.checkId" /></label
        ><label class="field"
          >RuleMode<select
            :value="rule.mode"
            @change="changeMode(rule, $event)"
          >
            <option v-for="m in w.catalog.value.ruleModes" :key="m" :value="m">
              {{ labels[m] }}
            </option>
          </select></label
        ><label class="field"
          >执行器引用<select
            :value="rule.executorRef"
            @change="changeExecutor(rule, $event)"
          >
            <option
              v-for="(executor, key) in d.plan.executors"
              :key="key"
              :value="key"
            >
              {{ key }} · {{ labels[executor.type] }}
            </option>
          </select></label
        >
      </div>
      <label class="checkline"
        ><input
          v-model="rule.required"
          type="checkbox"
        />必须通过（参与最终通过认定）</label
      >
      <template v-if="d.plan.executors[rule.executorRef]?.type === 'BUILTIN'"
        ><template
          v-if="['FIELD_COMPARE', 'AGGREGATE_COMPARE'].includes(rule.mode)"
          ><label class="field"
            >比较算子<select v-model="rule.params.operator">
              <option
                v-for="o in w.catalog.value.operators.filter(
                  (o) => o.category === 'COMPARISON',
                )"
                :key="o.name"
                :value="o.name"
              >
                {{ catalogLabel(o) }}
              </option>
            </select></label
          ><OperatorParams
            category="COMPARISON"
            :name="rule.params.operator"
            :model="rule.params" />
          <div class="split">
            <ExpressionEditor
              v-if="rule.params.left"
              v-model="rule.params.left"
              label="实际值 / 左值"
              :paths="paths"
            /><ExpressionEditor
              v-if="rule.params.right"
              v-model="rule.params.right"
              label="期望值 / 右值"
              :paths="paths"
            /></div
        ></template>
        <template v-if="rule.mode === 'ASSERTION'"
          ><label class="checkline"
            ><input
              type="checkbox"
              :checked="!!rule.params.when"
              @change="setCondition(rule, $event)"
            />配置适用条件（不满足为 SKIP）</label
          ><ExpressionEditor
            v-if="rule.params.when"
            v-model="rule.params.when"
            label="适用条件"
            :paths="paths" /><ExpressionEditor
            v-if="rule.params.assertion"
            v-model="rule.params.assertion"
            label="必须为真的断言"
            :paths="paths"
        /></template>
        <template v-if="rule.mode === 'COMPLETENESS'"
          ><p>检查指定数据侧。运行时缺侧超时由实例到期机制认定。</p>
          <label v-for="p in d.points" :key="p.binding.side" class="checkline"
            ><input
              type="checkbox"
              :value="p.binding.side"
              v-model="rule.params.sides"
            />{{ p.binding.side }}</label
          ></template
        ></template
      >
      <label
        v-else-if="d.plan.executors[rule.executorRef]?.type === 'SCRIPT'"
        class="field"
        >平台 Lua 脚本<textarea
          v-model="rule.params.script"
          rows="8"
          spellcheck="false"
        />
      </label>
      <template v-else
        ><label class="field"
          >validatorId<select
            v-if="d.plan.executors[rule.executorRef]?.type === 'EXTENSION'"
            v-model="rule.validatorId"
          >
            <option
              v-for="id in w.catalog.value.extensions"
              :key="id"
              :value="id"
            >
              {{ id }}
            </option></select
          ><input v-else v-model="rule.validatorId"
        /></label>
        <p class="hint">
          扩展参数由平台部署能力定义；远程模式需独立联调。
        </p></template
      >
      <details>
        <summary>规则参数 JSON（高级编辑）</summary>
        <JsonEditor
          object-only
          :model-value="rule.params"
          @update:model-value="rule.params = $event as RuleParams"
          label="params"
          :rows="10"
        />
      </details>
    </section>
    <section class="panel">
      <details>
        <summary>可引用的上报字段</summary>
        <div class="path-list">
          <code v-for="p in paths" :key="p">{{ p || "（根对象）" }}</code>
        </div>
      </details>
    </section></template
  >
</template>
