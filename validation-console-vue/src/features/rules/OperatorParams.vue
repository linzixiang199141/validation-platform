<script setup lang="ts">
import { computed, inject } from "vue";
import { WorkbenchKey } from "../../state/workbench";
import { catalogLabel } from "../../shared/labels";
import JsonEditor from "../../components/JsonEditor.vue";
/** 由服务端算子元数据生成专属参数输入，不硬编码算子参数名单。 */
const props = defineProps<{
  category: string;
  name?: string;
  model: Record<string, unknown>;
}>();
const w = inject(WorkbenchKey)!;
const definition = computed(() =>
  w.catalog.value?.operators.find(
    (o) => o.category === props.category && o.name === props.name,
  ),
);
function setText(name: string, e: Event) {
  props.model[name] = (e.target as HTMLInputElement).value;
}
function setNumber(name: string, e: Event) {
  const v = (e.target as HTMLInputElement).value;
  if (v === "") delete props.model[name];
  else props.model[name] = Number(v);
}
</script>
<template>
  <div v-if="definition" class="operator-params">
    <p class="hint">{{ definition.description }}</p>
    <template v-for="p in definition.parameters" :key="p.name"
      ><JsonEditor
        v-if="p.type === 'OBJECT'"
        :label="catalogLabel(p) + (p.required ? ' *' : '') + ' · ' + p.description"
        :model-value="model[p.name] ?? {}"
        @update:model-value="model[p.name] = $event"
        :rows="4"
      /><label v-else class="field"
        >{{ catalogLabel(p) }}{{ p.required ? " *" : ""
        }}<input
          :value="model[p.name] as string | number | undefined"
          :type="p.type === 'NUMBER' ? 'number' : 'text'"
          step="any"
          @input="
            p.type === 'NUMBER'
              ? setNumber(p.name, $event)
              : setText(p.name, $event)
          "
        /><small>{{ p.description }}</small></label
      ></template
    >
  </div>
</template>
