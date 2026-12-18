import { describe, expect, it, vi } from 'vitest';
import { mount } from '@vue/test-utils';
import { createQuickSetup, buildQuickDesign, validateQuickStep, quickOperators } from '../src/features/onboarding/model';
import QuickOnboarding from '../src/features/onboarding/QuickOnboarding.vue';
import { createWorkbench, WorkbenchKey } from '../src/state/workbench';
import type { Catalog } from '../src/types';
import type { PlatformApi } from '../src/api/platform';
import fixture from './fixtures/quick-pair.json';

/** 向导输入契约与后端真实引擎共用一个草稿样例。 */
const catalog = {
  operators: [{ name:'EQUAL', displayName:'相等', category:'COMPARISON', parameters:[], description:'比较值' }],
  validationTypes:['PAIR_COMPARE','SINGLE_VALIDATE'], ruleModes:['FIELD_COMPARE'],
  availableExecutorTypes:['BUILTIN'], executorTypes:['BUILTIN'], extensions:[], remoteRefs:[],
} as Catalog;
function setup() {
  const f=createQuickSetup();
  Object.assign(f,{title:'限额限次',appId:'trade-source',sceneId:'LIMIT_CHECK',planId:'quick-test'});
  f.sources.BASELINE.principal='trade-source';f.sources.CANDIDATE.principal='trade-target';
  return f;
}

describe('快速接入生成协议', () => {
  it('双边生成物与Java真实引擎共用契约，关联维度由一个草稿生成', () => {
    expect(buildQuickDesign(setup(),catalog)).toEqual(fixture);
  });
  it('单边支持多个字段与不同类型预期，不生成虚假的另一侧', () => {
    const f=setup();f.validationType='SINGLE_VALIDATE';
    f.comparisons.push({...f.comparisons[0],expected:'false',expectedStatus:'FAIL'});
    const d=buildQuickDesign(f,catalog);
    expect(d.points).toHaveLength(1);
    expect(d.points[0].binding.side).toBe('CANDIDATE');
    expect(d.plan.checks[0].params.right).toEqual({literal:true});
    expect(d.fixtures[0].expected).toEqual({CHECK_1:'PASS',CHECK_2:'FAIL'});
  });
  it('拒绝缺失键、重复别名、非法样例和未配置的后端算子', () => {
    const f=setup();f.keys[0].candidate='/missing';
    expect(()=>buildQuickDesign(f,catalog)).toThrow('路径');
    f.keys[0].candidate='/args/0/requestId';f.keys[1].alias='operation';
    expect(()=>buildQuickDesign(f,catalog)).toThrow('重复');
    f.keys[1].alias='item';f.sources.CANDIDATE.sample='{bad';
    expect(()=>buildQuickDesign(f,catalog)).toThrow();
    expect(()=>buildQuickDesign(setup(),null)).toThrow('连接平台');
    f.sources.CANDIDATE.sample=setup().sources.CANDIDATE.sample;f.comparisons[0].operator='UNKNOWN';
    expect(()=>buildQuickDesign(f,catalog)).toThrow('后端目录');
  });
  it('提交事实必须全量且显式确认，SDK和AOP时机均可追溯', () => {
    const f=setup();f.stage='COMMITTED';
    expect(()=>buildQuickDesign(f,catalog)).toThrow('事务');
    f.committedAcknowledged=true;f.sampleRate=.1;
    expect(()=>buildQuickDesign(f,catalog)).toThrow('全量');
    f.sampleRate=1;
    expect(buildQuickDesign(f,catalog).points[0].timing).toBe('AFTER_COMMIT');
  });
  it('嵌套转义路径和不同字段名保持原语义', () => {
    const f=setup();f.sources.CANDIDATE.sample=JSON.stringify({args:[{requestId:'request-1001',ruleCode:'daily'}],result:{'a/b':[{'~pass':true}]},context:{}});
    f.comparisons[0].candidate='/a~1b/0/~0pass';
    expect(buildQuickDesign(f,catalog).plan.checks[0].params.left?.path).toBe('/results/CANDIDATE/result/a~1b/0/~0pass');
  });
  it('算子目录可扩展，有专属必填参数的算子留在完整编辑器', () => {
    const c=structuredClone(catalog);
    c.operators.push({...c.operators[0],name:'CUSTOM'});
    c.operators.push({...c.operators[0],name:'DISTANCE',parameters:[{name:'max',required:true,type:'NUMBER',description:'距离'}]});
    expect(quickOperators(c).map(o=>o.name)).toEqual(['EQUAL','CUSTOM']);
  });
  it('不接受无限等待与零采样，不把配置关闭当成新场景接入成功', () => {
    const f=setup();f.waitSeconds=Infinity;
    expect(()=>validateQuickStep(f,3,catalog)).toThrow('等待');
    f.waitSeconds=30;f.sampleRate=0;
    expect(()=>validateQuickStep(f,3,catalog)).toThrow('采样');
  });
});

describe('快速接入界面与平台对接', () => {
  it('四步填写后输出草稿，只有后端目录里的算子可选', async () => {
    const w=createWorkbench();w.catalog.value=catalog;w.quickSetup.value=setup();
    const wrapper=mount(QuickOnboarding,{global:{provide:{[WorkbenchKey as symbol]:w}}});
    expect(wrapper.text()).toContain('数据库 CDC（待实现）');
    for(let i=0;i<3;i++) await wrapper.get('[data-test="next"]').trigger('click');
    await wrapper.get('[data-test="generate"]').trigger('click');
    expect(wrapper.emitted('complete')?.[0]).toEqual([fixture,'限额限次']);
    wrapper.unmount();
  });
  it('错误原始文本和步骤跨页面保留，不生成隐含成功', async () => {
    const w=createWorkbench();w.catalog.value=catalog;w.quickSetup.value=setup();
    const wrapper=mount(QuickOnboarding,{global:{provide:{[WorkbenchKey as symbol]:w}}});
    await wrapper.get('[data-test="CANDIDATE-sample"]').setValue('{bad');
    await wrapper.get('[data-test="next"]').trigger('click');
    expect(wrapper.find('[role="alert"]').exists()).toBe(true);
    expect(w.quickStep.value).toBe(0);expect(w.quickDirty.value).toBe(true);
    wrapper.unmount();
    expect(w.quickSetup.value.sources.CANDIDATE.sample).toBe('{bad');
  });
  it('已有编辑草稿时拒绝替换能保留双方输入', async () => {
    const w=createWorkbench();w.catalog.value=catalog;w.quickSetup.value=setup();w.quickStep.value=3;
    w.metadata.title='已有草稿';
    const confirm=vi.spyOn(window,'confirm').mockReturnValue(false);
    const wrapper=mount(QuickOnboarding,{global:{provide:{[WorkbenchKey as symbol]:w}}});
    try {
      await wrapper.get('[data-test="generate"]').trigger('click');
      expect(confirm).toHaveBeenCalled();expect(wrapper.emitted('complete')).toBeUndefined();
      expect(w.metadata.title).toBe('已有草稿');expect(w.quickSetup.value.title).toBe('限额限次');
    } finally { wrapper.unmount();confirm.mockRestore(); }
  });
  it('普通HTTP环境没有randomUUID也能创建草稿', () => {
    const random=vi.spyOn(globalThis.crypto,'randomUUID').mockReturnValue(undefined as never);
    try { expect(createQuickSetup().planId).toMatch(/^quick-[a-z0-9-]+$/); }
    finally { random.mockRestore(); }
  });
  it('完成向导调用既有后端preview，不自动发布；失败保留生成草稿', async () => {
    const preview=vi.fn().mockRejectedValue(Error('平台不可用'));
    const publish=vi.fn();
    const w=createWorkbench({preview,publish} as unknown as PlatformApi);
    const d=buildQuickDesign(setup(),catalog);
    await w.completeOnboarding(d,'限额限次');
    expect(preview).toHaveBeenCalledWith(d);
    expect(w.design.value.plan.planId).toBe('quick-test');
    expect(w.metadata.title).toBe('限额限次');
    expect(w.error.value).toBe('平台不可用');
    expect(w.view.value).toBe('editor');expect(w.step.value).toBe(3);
    expect(publish).not.toHaveBeenCalled();expect(w.canPublish.value).toBe(false);
  });
});
