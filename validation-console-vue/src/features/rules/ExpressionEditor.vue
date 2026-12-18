<script setup lang="ts">
import { computed, inject, useId } from "vue";
import { WorkbenchKey } from "../../state/workbench";
import type { Expression, Json } from "../../types";
import { catalogLabel } from "../../shared/labels";
import { newNode } from "../../domain/design";
import JsonEditor from "../../components/JsonEditor.vue";
import OperatorParams from "./OperatorParams.vue";
/** 递归 Vue 表达式组件，支持嵌套路径、计算、聚合、对象投影和集合流水线。 */
const props = withDefaults(
  defineProps<{
    modelValue: Expression;
    label: string;
    paths: string[];
    depth?: number;
  }>(),
  { depth: 0 },
);
const emit = defineEmits<{ "update:modelValue": [value: Expression] }>();
const w = inject(WorkbenchKey)!;
const node = computed(() => props.modelValue);
const kind = computed(
  () =>
    ["path", "literal", "op", "aggregate", "object", "select"].find((k) =>
      Object.hasOwn(node.value, k),
    ) || "path",
);
const listId = useId();
const kinds: Record<string, string> = {
  path: "字段取值",
  literal: "固定值",
  op: "计算表达式",
  aggregate: "集合聚合",
  object: "字段投影对象",
  select: "集合处理流水线",
};
function names(category: string) {
  return (
    w.catalog.value?.operators.filter((o) => o.category === category) || []
  );
}
function changeKind(e: Event) {
  emit("update:modelValue", newNode((e.target as HTMLSelectElement).value));
}
function transform(e: Event) {
  const value = (e.target as HTMLSelectElement).value;
  if (value) node.value.transform = value;
  else {
    delete node.value.transform;
    delete node.value.mapping;
  }
}
function addField() {
  const name = prompt("输出字段名", "field");
  if (!name) return;
  if (Object.hasOwn(node.value.object!, name)) {
    w.error.value = "字段已存在";
    return;
  }
  Object.defineProperty(node.value.object!, name, {
    enumerable: true,
    writable: true,
    configurable: true,
    value: { path: "/" + name.replace(/~/g, "~0").replace(/\//g, "~1") },
  });
}
function changeStep(index: number, e: Event) {
  const operation = (e.target as HTMLSelectElement).value;
  node.value.select!.steps[index] =
    operation === "FILTER"
      ? { operation, predicate: { literal: true } }
      : { operation, value: { path: "" } };
}
</script>
<template>
  <div v-if="depth <= 16" class="expression">
    <div class="section-heading">
      <strong>{{ label }}</strong
      ><select :value="kind" aria-label="取值方式" @change="changeKind">
        <option v-for="(text, value) in kinds" :key="value" :value="value">
          {{ text }}
        </option>
      </select>
    </div>
    <template v-if="kind === 'path'"
      ><label class="field"
        >字段路径<input
          v-model="node.path"
          :list="listId"
          placeholder="/results/CANDIDATE/result/allowed" /></label
      ><datalist :id="listId">
        <option v-for="p in paths" :key="p" :value="p" /></datalist
      ><label class="field"
        >作用域<select v-model="node.scope">
          <option :value="undefined">CURRENT · 当前元素 / 顶层任务</option>
          <option value="ROOT">ROOT · 完整任务</option>
        </select></label
      ></template
    >
    <JsonEditor
      v-else-if="kind === 'literal'"
      :model-value="node.literal"
      label="JSON 常量"
      :rows="2"
      @update:model-value="node.literal = $event as Json"
    />
    <template v-else-if="kind === 'op'"
      ><label class="field"
        >表达式算子<select v-model="node.op">
          <option
            v-for="o in names('EXPRESSION')"
            :key="o.name"
            :value="o.name"
          >
            {{ catalogLabel(o) }}
          </option>
        </select></label
      ><OperatorParams
        category="EXPRESSION"
        :name="node.op"
        :model="node" /><ExpressionEditor
        v-for="(arg, i) in node.args"
        :key="i"
        :model-value="arg"
        :label="'操作数 ' + (i + 1)"
        :paths="paths"
        :depth="depth + 1"
        @update:model-value="node.args![i] = $event"
    /></template>
    <template v-else-if="kind === 'aggregate'"
      ><label class="field"
        >聚合算子<select v-model="node.aggregate">
          <option v-for="o in names('AGGREGATE')" :key="o.name" :value="o.name">
            {{ catalogLabel(o) }}
          </option>
        </select></label
      ><OperatorParams
        category="AGGREGATE"
        :name="node.aggregate"
        :model="node" /><ExpressionEditor
        v-if="node.source"
        v-model="node.source"
        label="集合来源"
        :paths="paths"
        :depth="depth + 1"
    /></template>
    <template v-else-if="kind === 'object'"
      ><div v-for="(value, key) in node.object" :key="key">
        <ExpressionEditor
          :model-value="value"
          :label="'输出字段 ' + key"
          :paths="paths"
          :depth="depth + 1"
          @update:model-value="node.object![key] = $event"
        /><button class="danger" @click="delete node.object![key]">
          删除 {{ key }}
        </button>
      </div>
      <button @click="addField">添加投影字段</button></template
    >
    <template v-else-if="kind === 'select' && node.select"
      ><ExpressionEditor
        v-model="node.select.source"
        label="原始集合"
        :paths="paths"
        :depth="depth + 1"
      />
      <div v-for="(s, i) in node.select.steps" :key="i" class="inset">
        <div class="actions">
          <strong>步骤 {{ i + 1 }}</strong
          ><select :value="s.operation" @change="changeStep(i, $event)">
            <option value="FILTER">过滤</option>
            <option value="PROJECT">投影 / 映射</option>
            <option value="FLATTEN">展开子集合</option></select
          ><button class="danger" @click="node.select.steps.splice(i, 1)">
            删除步骤
          </button>
        </div>
        <ExpressionEditor
          :model-value="
            (s.operation === 'FILTER' ? s.predicate : s.value) || { path: '' }
          "
          :label="s.operation === 'FILTER' ? '布尔条件' : '当前项取值'"
          :paths="paths"
          :depth="depth + 1"
          @update:model-value="
            s.operation === 'FILTER'
              ? (s.predicate = $event)
              : (s.value = $event)
          "
        />
      </div>
      <button
        @click="
          node.select.steps.push({
            operation: 'FILTER',
            predicate: { literal: true },
          })
        "
      >
        添加集合步骤
      </button></template
    >
    <template v-if="kind !== 'literal'"
      ><label class="field"
        >结果转换<select :value="node.transform || ''" @change="transform">
          <option value="">不转换</option>
          <option
            v-for="o in names('TRANSFORMER')"
            :key="o.name"
            :value="o.name"
          >
            {{ catalogLabel(o) }}
          </option>
        </select></label
      ><OperatorParams
        v-if="node.transform"
        category="TRANSFORMER"
        :name="node.transform"
        :model="node"
    /></template>
  </div>
  <p v-else class="error-text">
    表达式超过 16 层，请通过参数 JSON 简化后继续编辑。
  </p>
</template>
