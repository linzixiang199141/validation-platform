<script setup lang="ts">
import { inject } from "vue";
import { WorkbenchKey } from "../../state/workbench";
import { clone, download, format } from "../../shared/json";
import JsonEditor from "../../components/JsonEditor.vue";
import type { Json } from "../../types";
/** 附加样例、真实平台试算报告和发布入口；不在浏览器计算业务结论。 */
const w = inject(WorkbenchKey)!;
function addFixture() {
  if (w.design.value.fixtures.length >= 9) {
    w.error.value = "最多添加 9 组额外样例";
    return;
  }
  w.design.value.fixtures.push({
    name: "样例 " + (w.design.value.fixtures.length + 1),
    samples: Object.fromEntries(
      w.design.value.points.map((p) => [p.binding.side, clone(p.sample)]),
    ),
    expected: {},
  });
}
</script>
<template>
  <section class="panel">
    <div class="section-heading">
      <h2>样例验证</h2>
      <button @click="addFixture">添加样例组</button>
    </div>
    <p class="hint">
      默认使用各采集点样例。增加正常、边界、差异和缺失依据样例，按规则标识声明
      PASS / FAIL / UNCOMPARABLE / SKIP 预期。
    </p>
    <div
      v-for="(fixture, index) in w.design.value.fixtures"
      :key="index"
      class="inset"
    >
      <div class="actions">
        <label class="field grow"
          >样例名称<input v-model="fixture.name" /></label
        ><button
          class="danger"
          @click="w.design.value.fixtures.splice(index, 1)"
        >
          删除样例
        </button>
      </div>
      <JsonEditor
        object-only
        :model-value="fixture.samples"
        @update:model-value="fixture.samples = $event as Record<string, Json>"
        label="各 side 的原始样例"
      /><JsonEditor
        object-only
        :model-value="fixture.expected"
        @update:model-value="
          fixture.expected = $event as Record<string, string>
        "
        label="每条规则预期状态"
        :rows="3"
      />
    </div>
    <button class="primary" @click="w.trial()" :disabled="w.invalid.size > 0">
      生成配置并试算
    </button>
  </section>
  <template v-if="w.preview.value"
    ><section class="panel">
      <h2>配置检查</h2>
      <span class="badge" :class="w.preview.value.valid ? 'PASS' : 'FAIL'">{{
        w.preview.value.valid ? "配置可执行" : "配置需要修正"
      }}</span>
      <p>配置可执行不等于业务检查全部通过，请查看逐项结果。</p>
      <p
        v-for="(e, i) in w.preview.value.errors"
        :key="'e' + i"
        class="error-text"
      >
        {{ e }}
      </p>
      <p
        v-for="(warning, i) in w.preview.value.warnings"
        :key="'w' + i"
        class="hint"
      >
        {{ warning }}
      </p>
    </section>
    <section
      v-for="(trial, index) in w.preview.value.trials"
      :key="index"
      class="panel"
    >
      <h2>试算 · {{ trial.name }}</h2>
      <details>
        <summary>关联键与采集快照</summary>
        <JsonEditor
          :model-value="{ matchKeys: trial.matchKeys, results: trial.results }"
          label="平台提取结果"
          readonly
        />
      </details>
      <article v-for="check in trial.checks" :key="check.checkId" class="inset">
        <div class="section-heading">
          <h3>{{ check.checkId }}</h3>
          <span class="badge" :class="check.status">{{ check.status }}</span>
        </div>
        <div class="split">
          <div>
            <small>实际值</small>
            <pre>{{ format(check.actual) }}</pre>
          </div>
          <div>
            <small>期望值</small>
            <pre>{{ format(check.expected) }}</pre>
          </div>
        </div>
        <p>{{ check.reason || check.message || check.code }}</p>
        <details>
          <summary>完整结果与取值轨迹</summary>
          <JsonEditor
            :model-value="{ check, trace: trial.traces?.[check.checkId] }"
            label="执行轨迹"
            readonly
          />
        </details>
      </article>
    </section>
    <section class="panel">
      <h2>生成物与发布</h2>
      <div class="actions">
        <button @click="download('reconcile.json', w.preview.value.reconcile)">
          下载试算采集配置（未发布）</button
        ><button @click="download('plan.json', w.preview.value.plan)">
          下载试算规则（未发布）</button
        ><button
          class="primary"
          :disabled="!w.canPublish.value"
          @click="w.publish()"
        >
          保存并发布
        </button>
      </div>
      <p class="hint">
        发布时平台重新试算并写入历史；SDK
        仍需加载下载的配置。已发布内容请从场景列表读取。
      </p>
      <details>
        <summary>采集配置预览</summary>
        <JsonEditor
          :model-value="w.preview.value.reconcile"
          label="reconcile.json"
          readonly
        />
      </details>
      <details>
        <summary>平台规则预览</summary>
        <JsonEditor
          :model-value="w.preview.value.plan"
          label="plan.json"
          readonly
        />
      </details></section
  ></template>
  <section v-else class="panel empty">
    尚无当前配置的有效试算报告。修改设计后需重新试算。
  </section>
</template>
