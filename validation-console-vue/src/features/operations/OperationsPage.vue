<script setup lang="ts">
import { onBeforeUnmount, onMounted } from "vue";
import { createOperationsState } from "./state";
/** 任务运维入口，权限最终由服务器校验。 */
const props=defineProps<{token:string;initialWorkId?:string}>();
/** 页面生命周期独占状态。 */ const s=createOperationsState(()=>props.token);
/** 队列名称只用于展示，提交仍使用协议常量。 */
const queues: Record<string,string>={DISPATCH:"规则执行",DEADLINE:"到期检查",ROCKETMQ_OUTBOUND:"平台 RocketMQ 待发",NOTIFICATION:"业务异常通知"};
/** 状态的中文说明。 */ const states: Record<string,string>={DEAD:"重试耗尽 / 死信",PENDING:"待执行 / 已领取",DONE:"工作已完成"};
/** 人类可读时间；0表示当前没有租约。 */
function time(at:number){return at?new Date(at).toLocaleString():"—";}
onMounted(()=>{if(props.initialWorkId){s.workId.value=props.initialWorkId;void s.open(props.initialWorkId);}});
onBeforeUnmount(s.dispose);
</script>
<template>
  <div class="work-operations">
    <p>管理平台内部失败任务。先修复依赖故障，再补投原任务；不会修改证据、规则或延长比对截止时间。需要当前租户管理员权限。</p>
    <a href="/studio/docs/work-operations.html" target="_blank" rel="noopener">查看任务运维说明 ↗</a>
    <p class="hint">此处不读取 RocketMQ Broker 死信队列，也不补回业务端尚未成功上报的数据。</p>
    <div v-if="s.error.value" class="notice error" role="alert">{{s.error.value}}</div>
    <div v-if="s.message.value" class="notice success" role="status">{{s.message.value}}</div>
    <fieldset :disabled="s.busy.value" class="panel">
      <h2>查询平台任务</h2>
      <div class="filters">
        <label>队列<select v-model="s.filters.queue"><option v-for="(name,key) in queues" :key="key" :value="key">{{name}}</option></select></label>
        <label>状态<select v-model="s.filters.state"><option v-for="(name,key) in states" :key="key" :value="key">{{name}}</option></select></label>
        <label>下次执行时间起<input v-model="s.filters.from" type="datetime-local" /></label>
        <label>下次执行时间止<input v-model="s.filters.to" type="datetime-local" /></label>
        <button @click="s.load()">查询</button>
      </div>
      <p class="hint">最长31天，最多50条/页。按任务当前下次执行时间筛选；未到期任务需选择未来时间。补投会更新时间，列表请重新查询。</p>
      <div class="filters"><label>精确工作键<input v-model="s.workId.value" placeholder="case-deadline:… / dispatch:…" maxlength="128" /></label><button :disabled="!s.workId.value.trim()" @click="s.open(s.workId.value.trim())">查看详情</button></div>
      <div v-if="s.page.value" class="table-wrap"><table><thead><tr><th>工作键</th><th>状态</th><th>本轮领取</th><th>最近错误</th><th>下次执行</th><th>操作</th></tr></thead><tbody>
        <tr v-for="row in s.page.value.rows" :key="row.workId"><td class="id">{{row.workId}}</td><td>{{states[row.state]}}</td><td>{{row.attempts}}</td><td>{{row.lastError || '—'}}</td><td>{{time(row.availableAt)}}</td><td><button @click="s.open(row.workId)">详情</button></td></tr>
        <tr v-if="!s.page.value.rows.length"><td colspan="6">此范围内没有任务</td></tr>
      </tbody></table><button :disabled="!s.page.value.afterId" @click="s.load(true)">下一页</button></div>
    </fieldset>
    <fieldset v-if="s.detail.value" :disabled="s.busy.value" class="panel">
      <h2>工作详情</h2>
      <dl><dt>工作键</dt><dd>{{s.detail.value.work.workId}}</dd><dt>队列 / 状态</dt><dd>{{queues[s.detail.value.work.queue] || s.detail.value.work.queue}} / {{states[s.detail.value.work.state]}}</dd><dt>关联实例</dt><dd>{{s.detail.value.work.caseId || '—'}}</dd><dt>规则任务</dt><dd>{{s.detail.value.work.taskId || '—'}}</dd><dt>本轮领取次数</dt><dd>{{s.detail.value.work.attempts}}</dd><dt>最近错误类型</dt><dd>{{s.detail.value.work.lastError || '—'}}</dd><dt>租约截止</dt><dd>{{time(s.detail.value.work.leaseUntil)}}</dd></dl>
      <button @click="s.open(s.detail.value.work.workId)">刷新详情 / 核实补投</button>
      <p v-if="!s.detail.value.work.retryable">{{s.detail.value.work.retryBlockedReason}}</p>
      <label>补投原因<textarea v-model="s.reason.value" maxlength="500" :disabled="!!s.pending.value" placeholder="说明故障原因及已完成的修复" /></label>
      <p v-if="s.pending.value" class="notice">待核实命令：{{s.pending.value.requestId}}。网络失败不能证明操作失败，请先刷新核实；重复提交会复用此命令。</p>
      <button :disabled="!s.pending.value && (!s.detail.value.work.retryable || !s.reason.value.trim())" @click="s.retry()">{{s.pending.value?'重试同一补投命令':'登记补投原任务'}}</button>
      <h3>补投审计</h3><div class="table-wrap"><table><thead><tr><th>时间 / 命令</th><th>操作人</th><th>原因</th><th>原次数 / 错误</th></tr></thead><tbody><tr v-for="a in s.detail.value.history" :key="a.requestId"><td>{{time(a.createdAt)}}<br/>{{a.requestId}}</td><td>{{a.operator}}</td><td>{{a.reason}}</td><td>{{a.beforeAttempts}} / {{a.lastError || '—'}}</td></tr><tr v-if="!s.detail.value.history.length"><td colspan="4">尚无人工补投记录</td></tr></tbody></table></div>
      <button v-if="s.moreHistory.value" @click="s.history()">读取更早审计</button>
    </fieldset>
    <p v-if="s.busy.value" role="status">正在处理…</p>
  </div>
</template>
<style scoped>
.work-operations{display:grid;gap:16px}.filters{display:flex;flex-wrap:wrap;gap:12px;align-items:end}label{display:grid;gap:6px;min-width:160px}input,select,textarea{padding:8px;border:1px solid #cbd5e1;border-radius:6px}textarea{min-height:70px;width:100%}.table-wrap{overflow:auto;margin-top:12px}table{width:100%;border-collapse:collapse}th,td{padding:10px;text-align:left;border-bottom:1px solid #e2e8f0}td.id{max-width:280px;overflow-wrap:anywhere}dl{display:grid;grid-template-columns:140px 1fr;gap:10px}dd{margin:0;overflow-wrap:anywhere}.hint{color:#64748b}fieldset{min-width:0}button{margin:4px 0}
</style>
