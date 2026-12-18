<script setup lang="ts">
import { inject, ref, watch, onBeforeUnmount, useId } from "vue";
import { WorkbenchKey } from "../state/workbench";
import { format, parseJson } from "../shared/json";
/** 有本地文本缓冲的 JSON 输入：错误时保留文字，阻止提交；只读用于报告展示。 */
const props = withDefaults(
  defineProps<{
    modelValue: unknown;
    label: string;
    rows?: number;
    readonly?: boolean;
    objectOnly?: boolean;
  }>(),
  { rows: 8, readonly: false, objectOnly: false },
);
const emit = defineEmits<{ "update:modelValue": [value: unknown] }>();
const workbench = inject(WorkbenchKey);
const id = useId();
const text = ref(format(props.modelValue));
const error = ref("");
watch(
  () => props.modelValue,
  (v) => {
    let same = false;
    try {
      same = format(parseJson(text.value)) === format(v);
    } catch {
      /* 外部替换应清理旧文本错误。 */
    }
    if (!same) text.value = format(v);
    error.value = "";
    workbench?.setInvalid(id, false);
  },
  { deep: true },
);
function input(e: Event) {
  text.value = (e.target as HTMLTextAreaElement).value;
  try {
    const parsed = parseJson(text.value);
    if (
      props.objectOnly &&
      (!parsed || typeof parsed !== "object" || Array.isArray(parsed))
    )
      throw Error("请输入 JSON 对象");
    error.value = "";
    workbench?.setInvalid(id, false);
    emit("update:modelValue", parsed);
  } catch (e) {
    error.value = e instanceof Error ? e.message : String(e);
    workbench?.setInvalid(id, true);
  }
}
onBeforeUnmount(() => workbench?.setInvalid(id, false));
</script>
<template>
  <label class="field json-field"
    ><span>{{ label }}</span
    ><textarea
      :value="text"
      :rows="rows"
      :readonly="readonly"
      :aria-invalid="!!error"
      spellcheck="false"
      @input="input"
    /><small v-if="error" class="error-text">{{ error }}</small></label
  >
</template>
