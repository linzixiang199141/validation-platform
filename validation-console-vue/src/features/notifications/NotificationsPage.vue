<script setup lang="ts">
import {onBeforeUnmount} from "vue";
import {createNotificationsState} from "./state";
import {eventLabels,stateLabels} from "./types";
/** 平台通知页面；所有权限由后端重新检查。 */
const props=defineProps<{token:string;appId?:string;sceneId?:string}>();
/** 将失败通知定位到已有审计补投页面。 */
const emit=defineEmits<{operations:[workId:string]}>();
/** 页面隔离的请求与状态。 */ const s=createNotificationsState(()=>props.token);
s.filters.appId=props.appId||"";s.filters.sceneId=props.sceneId||"";
/** 统一时间显示。 */ function time(at:number|null){return at?new Date(at).toLocaleString():"—";}
onBeforeUnmount(s.dispose);
</script>
<template>
<div class="notifications">
 <p>为场景选择异常、恢复或处理事件，按时间窗合并发送。通知不携带原始业务数据；渠道接收不代表问题已经修复。</p>
 <a href="/studio/docs/business-notifications.html" target="_blank" rel="noopener">通知配置与处理流程 ↗</a>
 <p v-if="s.error.value" class="notice error" role="alert">{{s.error.value}}</p>
 <p v-if="s.message.value" class="notice" role="status">{{s.message.value}}</p>
 <fieldset :disabled="s.busy.value">
 <section class="panel">
  <div class="filters"><label>应用标识<input v-model="s.filters.appId" placeholder="trade-source" /></label><label>场景标识<input v-model="s.filters.sceneId" placeholder="LIMIT_CHECK" /></label><button @click="s.load()">读取订阅和渠道</button></div>
  <template v-if="s.catalog.value">
   <h2>场景通知订阅</h2><p>部署状态：{{s.catalog.value.enabled?'已启用':'全局关闭'}}。订阅编辑需要管理员权限；渠道地址和凭据由部署配置管理。</p>
   <button :disabled="!s.catalog.value.channels.length||!!s.pending.value" @click="s.edit()">新建订阅</button><p v-if="!s.catalog.value.channels.length">当前租户尚未配置渠道，请先按接入文档配置。</p>
   <div class="table-wrap"><table><thead><tr><th>名称</th><th>应用 / 场景</th><th>渠道</th><th>状态</th><th>操作</th></tr></thead><tbody><tr v-for="row in s.subscriptions.value" :key="row.subscriptionId"><td>{{row.title}}</td><td>{{row.appId}} / {{row.sceneId}}</td><td>{{row.channelRef}}</td><td>{{row.enabled?'登记新事件':'已暂停登记'}}</td><td><button :disabled="!!s.pending.value" @click="s.edit(row)">编辑</button></td></tr></tbody></table></div>
  </template>
  <div v-if="s.draft.value" class="editor">
   <h3>编辑订阅 · {{s.draft.value.appId}} / {{s.draft.value.sceneId}}</h3>
   <p v-if="s.pending.value" class="notice">上次保存结果未确认，编辑已冻结。再次保存会复用同一订阅及内容。</p>
   <fieldset :disabled="!!s.pending.value"><div class="filters"><label>名称<input v-model="s.draft.value.title" maxlength="128" /></label><label>已配置渠道<select v-model="s.draft.value.channelRef"><option v-for="c in s.catalog.value?.channels" :key="c.ref" :value="c.ref">{{c.title}}（{{c.type}}）</option></select></label><label>合并窗口（毫秒）<input type="number" min="1000" max="3600000" v-model.number="s.draft.value.windowMs" /></label><label>新事件登记<select v-model="s.draft.value.enabled"><option :value="false">暂停</option><option :value="true">开启</option></select></label></div>
   <div class="events"><label v-for="event in s.catalog.value?.eventTypes" :key="event"><input type="checkbox" :checked="s.draft.value.eventTypes.split(',').includes(event)" @change="s.toggle(event,($event.target as HTMLInputElement).checked)" />{{eventLabels[event]||event}}</label></div></fieldset>
   <button @click="s.save()">{{s.pending.value?'重试原保存请求':'保存订阅'}}</button>
  </div>
 </section>
 <section class="panel"><h2>通知投递记录</h2><div class="filters"><label>批次创建起始<input type="datetime-local" v-model="s.filters.from" /></label><label>批次创建截止<input type="datetime-local" v-model="s.filters.to" /></label><label>投递状态<select v-model="s.filters.state"><option value="">全部</option><option v-for="(label,key) in stateLabels" :key="key" :value="key">{{label}}</option></select></label><button @click="s.query()">查询通知</button></div>
  <p>最多查询31天，每页50条。数量是事件条数，同一实例可能有多次事件。</p>
  <div v-if="s.page.value" class="table-wrap"><table><thead><tr><th>创建时间</th><th>事件</th><th>事件数</th><th>状态</th><th>尝试次数</th><th>操作</th></tr></thead><tbody><tr v-for="row in s.page.value.rows" :key="row.deliveryId"><td>{{time(row.createdAt)}}</td><td>{{eventLabels[row.eventType]||row.eventType}}</td><td>{{row.eventCount}}</td><td>{{stateLabels[row.state]||row.state}}</td><td>{{row.attempts}}</td><td><button @click="s.open(row.deliveryId)">详情</button></td></tr></tbody></table><p v-if="!s.page.value.rows.length">当前范围没有通知批次。</p><button :disabled="!s.page.value.beforeId" @click="s.query(true)">下一页</button></div>
 </section>
 <section v-if="s.detail.value" class="panel"><h2>批次详情</h2><dl><dt>投递ID / 幂等键</dt><dd>{{s.detail.value.delivery.deliveryId}}</dd><dt>状态</dt><dd>{{stateLabels[s.detail.value.delivery.state]}} · 尝试 {{s.detail.value.delivery.attempts}} 次</dd><dt>合并截止</dt><dd>{{time(s.detail.value.delivery.windowEnd)}}</dd><dt>下次执行</dt><dd>{{time(s.detail.value.delivery.availableAt)}}</dd><dt>渠道确认</dt><dd>{{time(s.detail.value.delivery.deliveredAt)}}</dd><dt>错误码</dt><dd>{{s.detail.value.delivery.lastError||'—'}}</dd></dl>
  <button @click="s.open(s.detail.value.delivery.deliveryId)">刷新详情</button> <button v-if="s.detail.value.delivery.state==='DEAD'" @click="emit('operations','notify:'+s.detail.value.delivery.deliveryId)">前往管理员审计补投</button>
  <p>下面是事件发生时的状态。复制实例ID到“对账结果”查看当前明细、登记处理原因或关联通过的重验实例。</p>
  <div class="table-wrap"><table><thead><tr><th>实例ID</th><th>结果序号</th><th>计算结论</th><th>处理结论</th><th>事件时间</th></tr></thead><tbody><tr v-for="event in s.detail.value.events" :key="event.eventId"><td class="id">{{event.caseId}}</td><td>{{event.eventSeq}}</td><td>{{event.status}}</td><td>{{event.resolution}}</td><td>{{time(event.occurredAt)}}</td></tr></tbody></table><button :disabled="!s.detail.value.afterEventId" @click="s.open(s.detail.value.delivery.deliveryId,true)">更多事件</button></div>
 </section>
 </fieldset>
</div>
</template>
<style scoped>
.notifications{display:grid;gap:16px}.filters{display:flex;gap:12px;flex-wrap:wrap;align-items:end}label{display:grid;gap:6px}input,select{padding:8px;border:1px solid #cbd5e1;border-radius:6px}.events{display:flex;gap:12px;flex-wrap:wrap;margin:16px 0}.events label{display:flex;align-items:center}.editor{margin-top:20px}.table-wrap{overflow:auto}table{width:100%;border-collapse:collapse}th,td{padding:10px;border-bottom:1px solid #e2e8f0;text-align:left}.id{max-width:300px;overflow-wrap:anywhere}dl{display:grid;grid-template-columns:150px 1fr;gap:10px}dd{margin:0;overflow-wrap:anywhere}fieldset{min-width:0}button{margin-top:8px}
</style>
