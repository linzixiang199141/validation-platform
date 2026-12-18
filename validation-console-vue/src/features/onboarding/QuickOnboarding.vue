<script setup lang="ts">
import { computed, inject, ref, watch } from 'vue';
import { WorkbenchKey } from '../../state/workbench';
import { fieldPaths } from '../../shared/json';
import { catalogLabel } from '../../shared/labels';
import { buildQuickDesign, quickOperators, sourceSample, validateQuickStep } from './model';
import type { Design } from '../../types';
import { sampleDesign } from '../../domain/design';

/** 简化向导只生成草稿，复用后端试算和原有显式发布流程，不在前端执行比较。 */
const w = inject(WorkbenchKey)!;
const emit = defineEmits<{ complete: [design: Design, title: string] }>();
const form = w.quickSetup;
const step = w.quickStep;
const error = ref('');
const titles = ['数据从哪里来', '哪些数据属于同一笔', '比较什么', '等待多久'];
const sides = computed(() => form.value.validationType === 'PAIR_COMPARE' ? ['BASELINE', 'CANDIDATE'] as const : ['CANDIDATE'] as const);
const operators = computed(() => quickOperators(w.catalog.value));
watch(form, () => { w.quickDirty.value = true; error.value = ''; }, { deep: true, flush: 'sync' });

/** 字段候选来自用户样例，非法 JSON 暂时不生成候选且保留输入文本。 */
function paths(side: 'BASELINE' | 'CANDIDATE', result = false): string[] {
  try { const sample = sourceSample(form.value.sources[side]); return fieldPaths(result ? sample.result : sample); }
  catch { return []; }
}
/** 下一步只校验当前步骤，生成前完整校验全部字段。 */
function next() {
  try { validateQuickStep(form.value, step.value, w.catalog.value); step.value++; error.value = ''; }
  catch (e) { error.value = e instanceof Error ? e.message : String(e); }
}
/** 转入完整工作台后由其调用后端 preview，后续保存、发布、下载仍使用同一协议。 */
function generate() {
  try {
    const design = buildQuickDesign(form.value, w.catalog.value);
    const hasDraft = w.current.value || Object.values(w.metadata).some(Boolean) ||
      JSON.stringify(w.design.value) !== JSON.stringify(sampleDesign());
    if (hasDraft && !confirm('生成的新草稿将替换完整编辑器中的当前草稿。已保存的平台配置保持不变，是否继续？')) return;
    emit('complete', design, form.value.title.trim());
  }
  catch (e) { error.value = e instanceof Error ? e.message : String(e); }
}
</script>

<template>
  <section class="panel" aria-label="快速接入向导">
    <h2>四步接入</h2>
    <p class="hint">填写来源、关联字段、比较规则和等待时间。平台负责生成采集配置并执行规则；生成后仍需试算、发布和下载。</p>
    <ol class="quick-steps"><li v-for="(title, index) in titles" :key="title" :aria-current="step === index ? 'step' : undefined">{{ index + 1 }}．{{ title }}</li></ol>
    <p v-if="error" class="notice error" role="alert">{{ error }}</p>

    <div v-if="step === 0">
      <div class="grid three">
        <label class="field">场景名称<input v-model="form.title" data-test="title" placeholder="限额限次结果验证" /></label>
        <label class="field">归属应用<input v-model="form.appId" data-test="app" placeholder="填写平台中的应用标识" /></label>
        <label class="field">场景标识<input v-model="form.sceneId" data-test="scene" placeholder="LIMIT_CHECK" /></label>
        <label class="field">采集入口<select v-model="form.source"><option value="SDK">SDK 显式采集（Java / Python / Go）</option><option value="SPRING_AOP">Spring 方法采集（普通 Spring / Boot）</option><option disabled>已有业务消息订阅（待实现）</option><option disabled>数据库 CDC（待实现）</option></select></label>
        <label class="field">验证方式<select v-model="form.validationType"><option value="PAIR_COMPARE">两侧结果比较</option><option value="SINGLE_VALIDATE">单侧结果与预期值比较</option></select></label>
        <label class="field">结果产生时机<select v-model="form.stage"><option value="CALCULATION">计算完成，例如限额限次判断</option><option value="COMMITTED">业务事务成功提交</option></select></label>
      </div>
      <div v-for="side in sides" :key="side" class="inset">
        <h3>{{ side === 'BASELINE' ? '基准侧' : '待验证侧' }}</h3>
        <label class="field">生产者身份<input v-model="form.sources[side].principal" :data-test="side + '-principal'" placeholder="平台已授权的上报身份" /></label>
        <label v-if="form.source === 'SPRING_AOP'" class="field">完整方法签名<input v-model="form.sources[side].method" placeholder="com.example.LimitService#check(com.example.LimitRequest)" /></label>
        <label class="field">脱敏样例（args / result / context）<textarea v-model="form.sources[side].sample" rows="10" spellcheck="false" :data-test="side + '-sample'" /></label>
      </div>
      <p class="hint">Spring 方法采集依赖代理调用；显式 SDK 在业务已有的计算或提交回调位置采集。凭据由部署环境配置，不填写在样例中。</p>
    </div>

    <div v-if="step === 1">
      <p>选择能够唯一确定同一次业务操作的字段。两侧字段名可以不同，统一别名和实际值必须一致。</p>
      <div v-for="(key, index) in form.keys" :key="index" class="inset">
        <div class="grid three">
          <label class="field">统一别名<input v-model="key.alias" /></label>
          <label v-if="form.validationType === 'PAIR_COMPARE'" class="field">基准侧字段<input v-model="key.baseline" list="quick-base-keys" /></label>
          <label class="field">待验证侧字段<input v-model="key.candidate" list="quick-candidate-keys" /></label>
          <label class="field">双方值的格式<select v-model="key.transform"><option value="STRING">字符串</option><option value="DECIMAL">精确十进制</option></select></label>
        </div>
        <button :disabled="form.keys.length === 1" @click="form.keys.splice(index, 1)">删除关联字段</button>
      </div>
      <button :disabled="form.keys.length >= 16" @click="form.keys.push({ alias: '', baseline: '', candidate: '', transform: 'STRING' })">添加关联字段</button>
      <datalist id="quick-base-keys"><option v-for="p in paths('BASELINE')" :key="p" :value="p" /></datalist>
      <datalist id="quick-candidate-keys"><option v-for="p in paths('CANDIDATE')" :key="p" :value="p" /></datalist>
      <p class="hint">最终关联键由后端使用 SDK 同一算法试算。上下文传播、一次业务多次操作等复杂关系可在完整编辑器配置。</p>
    </div>

    <div v-if="step === 2">
      <p>每条规则均在平台执行。下列路径相对于 result，支持嵌套字段和数组下标；留空表示整个结果。</p>
      <div v-for="(rule, index) in form.comparisons" :key="index" class="inset">
        <h3>检查 {{ index + 1 }}</h3>
        <div class="grid three">
          <label class="field">待验证侧实际字段<input v-model="rule.candidate" list="quick-candidate-values" /></label>
          <label class="field">比较方式<select v-model="rule.operator"><option v-for="op in operators" :key="op.name" :value="op.name">{{ catalogLabel(op) }}</option></select></label>
          <label v-if="form.validationType === 'PAIR_COMPARE'" class="field">基准侧字段<input v-model="rule.baseline" list="quick-base-values" /></label>
          <label v-else class="field">预期值（JSON）<input v-model="rule.expected" placeholder='true、3 或 "字符串"' /></label>
          <label class="field">这组样例的预期结论<select v-model="rule.expectedStatus"><option value="PASS">应当通过</option><option value="FAIL">应当识别出差异</option></select></label>
        </div>
        <button :disabled="form.comparisons.length === 1" @click="form.comparisons.splice(index, 1)">删除检查</button>
      </div>
      <button :disabled="form.comparisons.length >= 20" @click="form.comparisons.push({ baseline: '', candidate: '', expected: 'true', operator: 'EQUAL', expectedStatus: 'PASS' })">添加检查</button>
      <datalist id="quick-base-values"><option v-for="p in paths('BASELINE', true)" :key="p" :value="p" /></datalist>
      <datalist id="quick-candidate-values"><option v-for="p in paths('CANDIDATE', true)" :key="p" :value="p" /></datalist>
      <p class="hint">算子由后端目录提供。需要“已用次数 + 本次次数 ≤ 限制”等计算、集合或脚本时，可在生成后进入规则编排继续修改。</p>
    </div>

    <div v-if="step === 3">
      <div class="grid three">
        <label class="field">等待数据到齐（秒）<input v-model.number="form.waitSeconds" type="number" min="0.001" max="604800" step="0.001" /></label>
        <label class="field">采样比例（1 表示全量）<input v-model.number="form.sampleRate" type="number" min="0.000001" max="1" step="0.01" /></label>
      </div>
      <p>等待时间从平台首次接收到该笔数据开始计算。两侧同时漏报无法靠超时发现，全量采集也不等于完整性已经得到保证。</p>
      <label v-if="form.stage === 'COMMITTED'" class="field"><span><input v-model="form.committedAcknowledged" type="checkbox" />我会在事务成功提交后采集；Spring 方法采用提交回调，Python/Go 由业务在提交成功后调用。</span></label>
      <p class="hint">默认采用有界异步队列，满时丢弃并计数；可在完整编辑器或语言 SDK 选项中调整。客户端不写本地消息表。</p>
      <details><summary>自动生成的高级参数</summary><p>计划标识：{{ form.planId }}</p><p>运行标识：default；关联方式：按字段；执行位置：平台内置。</p></details>
      <p>下一步生成草稿并调用平台真实试算。检查各侧关联键和预期结论后，再保存、发布、按生产者下载采集配置。</p>
    </div>

    <div class="actions quick-actions">
      <button @click="w.view.value = 'editor'">返回完整编辑器</button>
      <button v-if="step > 0" @click="step--; error = ''">上一步</button>
      <button v-if="step < 3" class="primary" data-test="next" @click="next">下一步</button>
      <button v-else class="primary" data-test="generate" @click="generate">生成草稿并试算</button>
    </div>
  </section>
</template>

<style scoped>
.quick-steps { display: flex; flex-wrap: wrap; gap: 1rem; padding: 0; list-style: none; }
.quick-steps li { padding: .6rem; border-radius: .5rem; background: #eef2f6; }
.quick-steps li[aria-current="step"] { background: #173e65; color: white; }
.quick-actions { margin-top: 1.5rem; }
textarea { width: 100%; font-family: ui-monospace, monospace; }
</style>
