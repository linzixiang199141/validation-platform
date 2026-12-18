import { reactive, ref, watch } from "vue";
import { createOperationsApi, OperationsError, type OperationsApi } from "./api";
import type { Page, Detail, Retry, Query } from "./types";
/** 日期控件使用浏览器本地时区，传输仍使用Unix毫秒。 */
export function localTime(at: number) {const d=new Date(at);return new Date(at-d.getTimezoneOffset()*60000).toISOString().slice(0,16);}
/** 独立运维状态，令牌变化会清除全部数据并阻止旧请求覆盖新身份。 */
export function createOperationsState(token: () => string, api: OperationsApi=createOperationsApi(token)) {
  /** 可编辑筛选，不直接用作翻页条件。 */
  const filters=reactive({queue:"DISPATCH",state:"DEAD",from:localTime(Date.now()-86400000),to:localTime(Date.now()+60000)});
  /** 当前结果页。 */ const page=ref<Page|null>(null);
  /** 当前查看的工作及审计。 */ const detail=ref<Detail|null>(null);
  /** 精确工作键查询输入。 */ const workId=ref("");
  /** 人工说明，发出不确定的请求后冻结。 */ const reason=ref("");
  /** 等待响应中的互斥状态。 */ const busy=ref(false);
  /** 可见错误。 */ const error=ref("");
  /** 成功或注意信息。 */ const message=ref("");
  /** 网络不确定时保留同一命令，禁止自动生成新命令重复提交。 */ const pending=ref<Retry|null>(null);
  /** 还有更早的审计可读取。 */ const moreHistory=ref(false);
  /** 固定查询快照，防止编辑筛选后错用旧游标。 */ let snapshot: Query|null=null;
  /** 身份/生命周期代数。 */ let generation=0;
  /** 串行操作包装，旧身份结果不写回。 */
  async function run(action: (valid:()=>boolean)=>Promise<void>) {
    if(busy.value)return;
    const g=generation;busy.value=true;error.value="";
    try {await action(()=>g===generation);} catch(e){if(g===generation)error.value=e instanceof Error?e.message:String(e);}
    finally {if(g===generation)busy.value=false;}
  }
  /** 首次查询固定范围；下一页沿用相同条件。 */
  async function load(next=false) {return run(async valid=>{
    const q: Query=next && snapshot ? {...snapshot,afterAt:page.value?.afterAt,afterId:page.value?.afterId} :
      {queue:filters.queue,state:filters.state,fromAt:Date.parse(filters.from),toAt:Date.parse(filters.to),limit:50};
    if(!Number.isFinite(q.fromAt)||!Number.isFinite(q.toAt)||q.toAt<=q.fromAt||q.toAt-q.fromAt>31*86400000)throw Error("请选择最多31天的有效时间范围");
    const result=await api.list(q);if(valid()){page.value=result;snapshot={...q};}
  });}
  /** 查看或刷新详情；未决命令只能继续核实同一任务。 */
  async function open(id: string) {return run(async valid=>{
    if(pending.value && pending.value.workId!==id)throw Error("请先核实当前补投命令结果");
    const result=await api.detail(id);if(valid()){detail.value=result;workId.value=id;moreHistory.value=result.history.length===50;
      if(pending.value && result.history.some(a=>a.requestId===pending.value?.requestId)){pending.value=null;message.value="已查到该命令的补投审计；是否执行完成请查看任务状态。";}
      if(!pending.value)reason.value="";
    }
  });}
  /** 请求超时保留原命令，再次点击复用同一ID及原摘要。 */
  async function retry() {return run(async valid=>{
    if(!pending.value){
      if(!detail.value?.work.retryable)throw Error("当前任务不能补投，请刷新详情");
      if(!reason.value.trim() || reason.value.length>500)throw Error("请填写1至500字的补投原因");
      const bytes=crypto.getRandomValues(new Uint8Array(16));
      pending.value={workId:detail.value.work.workId,requestId:Array.from(bytes,b=>b.toString(16).padStart(2,"0")).join(""),expectedRevision:detail.value.work.revision,reason:reason.value};
    }
    const command={...pending.value};
    try {
      const audit=await api.retry(command);if(!valid())return;
      pending.value=null;message.value="补投已登记，后台将按原任务执行；此处成功不代表比对通过。";
      if(detail.value){detail.value.history.unshift(audit);detail.value.work.retryable=false;detail.value.work.retryBlockedReason="补投已登记，请刷新查看最新状态";}
      const result=await api.detail(command.workId);if(valid()){detail.value=result;moreHistory.value=result.history.length===50;reason.value="";}
    }catch(e){if(valid() && e instanceof OperationsError && e.status>=400 && e.status<500 && ![408,429].includes(e.status))pending.value=null;throw e;}
  });}
  /** 沿二元游标追加更早审计，不重复请求第一页。 */
  async function history() {return run(async valid=>{
    if(!detail.value)return;const last=detail.value.history.at(-1);if(!last)return;
    const rows=await api.history({workId:detail.value.work.workId,beforeAt:last.createdAt,beforeRequestId:last.requestId});
    if(valid() && detail.value){detail.value.history.push(...rows);moreHistory.value=rows.length===50;}
  });}
  /** 清理认证相关状态；正在发送的写入需用原命令审计核实。 */
  function reset(){generation++;api.cancel();page.value=null;detail.value=null;pending.value=null;snapshot=null;reason.value="";workId.value="";message.value="";error.value="";busy.value=false;moreHistory.value=false;}
  /** 同步触发身份隔离，避免微任务中的旧响应先写回。 */ const stop=watch(token,reset,{flush:"sync"});
  /** 组件卸载释放监听和请求。 */ function dispose(){stop();reset();}
  return {filters,page,detail,workId,reason,busy,error,message,pending,moreHistory,load,open,retry,history,dispose};
}
