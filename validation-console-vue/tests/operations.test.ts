import { describe,it,expect,vi } from "vitest";
import { ref } from "vue";
import { flushPromises } from "@vue/test-utils";
import { createOperationsApi,OperationsError,type OperationsApi } from "../src/features/operations/api";
import { createOperationsState } from "../src/features/operations/state";
import type { Detail,Audit } from "../src/features/operations/types";
/** 固定可补投任务。 */
function detail():Detail{return {work:{workId:"case-deadline:c",queue:"DEADLINE",state:"DEAD",availableAt:1,leaseUntil:0,attempts:20,lastError:"DatabaseUnavailable",caseId:"c",taskId:null,revision:"a".repeat(64),retryable:true,retryBlockedReason:null},history:[]};}
/** 受控异步接口。 */
function api():OperationsApi{return {list:vi.fn().mockResolvedValue({rows:[],afterAt:null,afterId:null}),detail:vi.fn().mockResolvedValue(detail()),retry:vi.fn(),history:vi.fn().mockResolvedValue([]),cancel:vi.fn()};}
/** 可等待测试审计。 */
function audit(requestId:string):Audit{return {requestId,workId:"case-deadline:c",operator:"admin",reason:"fixed",beforeState:"DEAD",beforeAttempts:20,lastError:"DatabaseUnavailable",createdAt:1};}
describe("任务运维",()=>{
 it("身份改变清除状态且迟到响应不覆盖",async()=>{const token=ref("alpha");const a=api();let resolve!:(d:Detail)=>void;a.detail=vi.fn().mockImplementation(()=>new Promise(r=>resolve=r));const s=createOperationsState(()=>token.value,a);const pending=s.open("case-deadline:c");token.value="beta";resolve(detail());await pending;expect(s.detail.value).toBeNull();expect(s.busy.value).toBe(false);expect(a.cancel).toHaveBeenCalled();s.dispose();});
 it("网络不确定时复用原命令，禁止改成另一个任务",async()=>{const a=api();a.retry=vi.fn().mockRejectedValueOnce(Error("网络超时")).mockImplementationOnce(q=>Promise.resolve(audit(q.requestId)));const s=createOperationsState(()=>"admin",a);await s.open("case-deadline:c");s.reason.value="已修复故障";await s.retry();const first={...s.pending.value};expect(first.requestId).toHaveLength(32);await s.open("different");expect(s.error.value).toContain("核实");s.reason.value="不应改变原命令";await s.retry();expect(a.retry).toHaveBeenNthCalledWith(2,first);expect(s.pending.value).toBeNull();expect(s.message.value).toContain("不代表比对通过");s.dispose();});
 it("服务器明确拒绝后可以刷新，不能将旧摘要重投",async()=>{const a=api();a.retry=vi.fn().mockRejectedValue(new OperationsError("任务已变化",409));const s=createOperationsState(()=>"admin",a);await s.open("case-deadline:c");s.reason.value="fixed";await s.retry();expect(s.pending.value).toBeNull();expect(s.error.value).toBe("任务已变化");s.dispose();});
 it("翻页复用原查询窗口，编辑筛选不会混入游标",async()=>{const a=api();a.list=vi.fn().mockResolvedValue({rows:[],afterAt:5,afterId:"last"});const s=createOperationsState(()=>"admin",a);await s.load();const first=vi.mocked(a.list).mock.calls[0][0];s.filters.queue="ROCKETMQ_OUTBOUND";await s.load(true);expect(a.list).toHaveBeenLastCalledWith({...first,afterAt:5,afterId:"last"});s.dispose();});
 it("详情发现补投审计即解除未决命令",async()=>{const a=api();a.retry=vi.fn().mockRejectedValue(Error("timeout"));const s=createOperationsState(()=>"admin",a);await s.open("case-deadline:c");s.reason.value="fixed";await s.retry();const d=detail();d.history=[audit(s.pending.value!.requestId)];a.detail=vi.fn().mockResolvedValue(d);await s.open("case-deadline:c");expect(s.pending.value).toBeNull();expect(s.message.value).toContain("查到");s.dispose();});
 it("HTTP请求携带认证且区分冲突响应",async()=>{const transport=vi.fn().mockResolvedValue({ok:false,status:409,text:async()=>'{"error":"conflict"}'});const a=createOperationsApi(()=>"secret",transport);await expect(a.retry({workId:"w",requestId:"r",reason:"fixed",expectedRevision:"v"})).rejects.toMatchObject({status:409});expect(transport.mock.calls[0][0]).toBe("/operations/work/retry");expect(transport.mock.calls[0][1].headers.Authorization).toBe("Bearer secret");a.cancel();await flushPromises();});
});
