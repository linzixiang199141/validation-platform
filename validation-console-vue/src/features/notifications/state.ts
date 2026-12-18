import {ref,reactive,watch} from "vue";
import {createNotificationsApi,NotificationsError,type NotificationsApi} from "./api";
import type {Subscription,Catalog,Page,Detail,Query} from "./types";
import {localTime} from "../operations/state";
/** 为新订阅生成固定命令标识，重试保存不会创建第二条。 */
function newDraft(appId:string,sceneId:string):Subscription {return {subscriptionId:crypto.randomUUID(),appId,sceneId,title:"",channelRef:"",eventTypes:"DIFF,ERROR,UNCOMPARABLE,MISSING",windowMs:60000,enabled:false,revision:0};}
/** 订阅与查询状态独立模块；身份变化会清空数据并屏蔽迟到响应。 */
export function createNotificationsState(token:()=>string,api:NotificationsApi=createNotificationsApi(token)){
 /** 场景与创建时间筛选。 */ const filters=reactive({appId:"",sceneId:"",state:"",from:localTime(Date.now()-86400000),to:localTime(Date.now()+60000)});
 /** 可选择的部署渠道。 */ const catalog=ref<Catalog|null>(null);
 /** 已保存订阅。 */ const subscriptions=ref<Subscription[]>([]);
 /** 当前编辑草稿。 */ const draft=ref<Subscription|null>(null);
 /** 请求结果不确定时冻结重试正文。 */ const pending=ref<Subscription|null>(null);
 /** 当前投递页。 */ const page=ref<Page|null>(null);
 /** 当前批次及事件索引。 */ const detail=ref<Detail|null>(null);
 /** 等待请求互斥。 */ const busy=ref(false);
 /** 可见错误。 */ const error=ref("");
 /** 操作结果说明。 */ const message=ref("");
 /** 固定翻页查询快照。 */ let snapshot:Query|null=null;
 /** 身份与生命周期代数。 */ let generation=0;
 /** 串行执行，保证旧身份请求不能写入新页面。 */
 async function run(action:(valid:()=>boolean)=>Promise<void>){if(busy.value)return;const g=generation;busy.value=true;error.value="";try{await action(()=>g===generation);}catch(e){if(g===generation)error.value=e instanceof Error?e.message:String(e);}finally{if(g===generation)busy.value=false;}}
 /** 读取场景配置前记录筛选，避免请求期间修改导致错用返回数据。 */
 async function load(){return run(async valid=>{const app=filters.appId.trim(),scene=filters.sceneId.trim();if(!app||!scene)throw Error("请填写应用和场景标识");const [c,s]=await Promise.all([api.catalog(),api.subscriptions(app,scene)]);if(valid()){catalog.value=c;subscriptions.value=s;message.value=c.enabled?"通知模块已启用":"部署总开关关闭：不会登记或发送通知";}});}
 /** 新建或编辑订阅，未决保存必须先核实。 */
 function edit(s?:Subscription){if(busy.value||pending.value)return;draft.value=s?{...s}:newDraft(filters.appId.trim(),filters.sceneId.trim());if(!s&&catalog.value?.channels.length)draft.value.channelRef=catalog.value.channels[0]!.ref;}
 /** 单次选择事件，协议值由后端目录限制。 */
 function toggle(type:string,checked:boolean){if(!draft.value||pending.value)return;const set=new Set(draft.value.eventTypes.split(",").filter(Boolean));checked?set.add(type):set.delete(type);draft.value.eventTypes=[...set].join(",");}
 /** 保存成功不代表部署全局开关开启；不确定失败保留同一正文再次提交。 */
 async function save(){return run(async valid=>{if(!draft.value)return;if(!pending.value)pending.value={...draft.value};const command={...pending.value};try{const saved=await api.save(command);if(valid()){pending.value=null;draft.value={...saved};const i=subscriptions.value.findIndex(s=>s.subscriptionId===saved.subscriptionId);if(i>=0)subscriptions.value[i]=saved;else subscriptions.value.push(saved);message.value="订阅已保存；关闭订阅只停止登记新事件，已排队通知仍会发送。";}}catch(e){if(valid()&&e instanceof NotificationsError&&e.status>=400&&e.status<500&&![408,429].includes(e.status))pending.value=null;throw e;}});}
 /** 查询与翻页始终使用同一时间窗口。 */
 async function query(next=false){return run(async valid=>{const q:Query=next&&snapshot?{...snapshot,beforeAt:page.value?.beforeAt,beforeId:page.value?.beforeId}:{appId:filters.appId.trim(),sceneId:filters.sceneId.trim(),state:filters.state||undefined,fromAt:Date.parse(filters.from),toAt:Date.parse(filters.to)};if(!q.appId||!q.sceneId||!Number.isFinite(q.fromAt)||!Number.isFinite(q.toAt)||q.toAt<=q.fromAt||q.toAt-q.fromAt>31*86400000)throw Error("请填写应用、场景和最多31天的时间范围");const result=await api.list(q);if(valid()){page.value=result;snapshot={...q};}});}
 /** 查看某批次，或追加下一页事件。 */
 async function open(id:string,next=false){return run(async valid=>{const cursor=next&&detail.value?.delivery.deliveryId===id?detail.value.afterEventId||undefined:undefined;const result=await api.detail(id,cursor);if(valid()){if(cursor&&detail.value){detail.value={...result,events:[...detail.value.events,...result.events]};}else detail.value=result;}});}
 /** 清空上一身份的订阅、草稿和结果；不撤销服务器已经接受的保存。 */
 function reset(){generation++;api.cancel();catalog.value=null;subscriptions.value=[];draft.value=null;pending.value=null;page.value=null;detail.value=null;snapshot=null;busy.value=false;error.value="";message.value="";filters.appId="";filters.sceneId="";}
 /** 同步阻止旧请求在微任务中写回。 */ const stop=watch(token,reset,{flush:"sync"});
 /** 组件卸载释放请求和监听。 */ function dispose(){stop();reset();}
 return {filters,catalog,subscriptions,draft,pending,page,detail,busy,error,message,load,edit,toggle,save,query,open,dispose};
}
