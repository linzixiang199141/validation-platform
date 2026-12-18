from PIL import Image, ImageDraw, ImageFont
from pathlib import Path
import math
import re

OUT = Path(__file__).resolve().parent
OUT.mkdir(parents=True, exist_ok=True)
FONT = '/System/Library/Fonts/STHeiti Medium.ttc'
W = 1800
INK = '#172B4D'
MUTED = '#526580'
BLUE = '#2563EB'
GREEN = '#0F766E'
ORANGE = '#B45309'
BG = '#F5F7FB'
im = None
d = None

def ft(size):
    return ImageFont.truetype(FONT, size)

def text(x, y, s, size=30, color=INK):
    d.text((x,y), s, font=ft(size), fill=color)

def wrap(s, width, size):
    lines = []
    for paragraph in s.split('\n'):
        line = ''
        for c in re.findall(r"[A-Za-z0-9_./]+|.", paragraph):
            if d.textlength(line+c, font=ft(size)) > width and line:
                lines.append(line)
                line = c
            else:
                line += c
        lines.append(line)
    return lines

def start(title, subtitle, h):
    global im, d
    im = Image.new('RGB', (W,h), BG)
    d = ImageDraw.Draw(im)
    d.rounded_rectangle((40,30,W-40,136),radius=18,fill=INK)
    text(70,49,title,42,'white')
    text(70,103,subtitle,24,'#DAE5F5')

def card(x,y,w,h,title,body,color=BLUE):
    d.rounded_rectangle((x,y,x+w,y+h),radius=15,fill='white',outline='#CCD7E5',width=2)
    d.rounded_rectangle((x,y,x+9,y+h),radius=4,fill=color)
    lines = wrap(title,w-46,31)
    yy=y+20
    for line in lines:
        text(x+24,yy,line,31,color); yy+=39
    yy+=8
    for line in wrap(body,w-48,26):
        text(x+24,yy,line,26,INK); yy+=36
    assert yy<=y+h+3, (title,yy,y+h)

def arrow(points,label=None,color=BLUE):
    d.line(points,fill=color,width=4)
    (x0,y0),(x1,y1)=points[-2:]
    a=math.atan2(y1-y0,x1-x0)
    d.polygon([(x1,y1),(x1-15*math.cos(a-.5),y1-15*math.sin(a-.5)),(x1-15*math.cos(a+.5),y1-15*math.sin(a+.5))],fill=color)
    if label:
        segments=list(zip(points,points[1:]))
        (ax,ay),(bx,by)=max(segments,key=lambda v: (v[1][0]-v[0][0])**2+(v[1][1]-v[0][1])**2)
        x,y=(ax+bx)/2,(ay+by)/2
        tw=d.textlength(label,font=ft(23))
        d.rectangle((x-tw/2-6,y-35,x+tw/2+6,y-5),fill=BG)
        text(x-tw/2,y-34,label,23,color)

def foot(s,h):
    text(65,h-59,s,25,MUTED)

def save(n):
    im.save(OUT/f'figure-{n}.png',optimize=True)

# 1: Overall data and control flow.
start('图 1  整体架构与数据流','配置形成固定计划；业务结果异步进入平台，由平台统一完成规则校验',1120)
xs=[70,680,1290]; cw=440
card(70,185,cw,195,'工作台','Vue 3 / 原生控制台\n编辑样例、采集规则、比对规则')
card(680,185,cw,195,'配置服务','生成 → 试算 → 发布\n保存设计与采集配置')
card(1290,185,cw,195,'固定运行计划','scene_plan + validation_rule\n应到侧、检查项、执行器')
arrow([(510,280),(680,280)],'设计配置')
arrow([(1120,280),(1290,280)],'发布')
card(70,490,cw,225,'业务应用 + 采集 SDK','AOP / 显式采集 / 消息适配\n真实结果 + 同时刻依据\n业务自行控制旁路与灰度',GREEN)
card(680,490,cw,225,'平台接入与持久化','鉴权 → 去重 → 按业务键归组\ncase / evidence / inbox\n同事务登记调度工作')
card(1290,490,cw,225,'调度与规则执行','MySQL 队列（默认）\nROCKETMQ 普通 / 延迟调度（预留）\n平台算子 / Lua / 扩展规则')
arrow([(680,355),(585,355),(585,420),(290,420),(290,490)],'下载配置并部署',GREEN)
arrow([(510,599),(680,599)],'ROCKETMQ / RPC')
arrow([(1120,599),(1290,599)],'齐边触发')
arrow([(1510,380),(1510,490)],'引用计划')
card(70,845,cw,180,'业务生效结果','老逻辑 / 灰度新逻辑\n平台校验不回写业务决策',GREEN)
card(680,845,cw,180,'结果与问题记录','check_result / outcome\nfinding + 处理历史')
card(1290,845,cw,180,'分析与可观察性','已有查询与诊断计数\n数仓 / 告警 / 大盘待接入',ORANGE)
arrow([(290,715),(290,845)],'正常业务流',GREEN)
arrow([(1510,715),(1510,780),(900,780),(900,845)],'标准报告落库')
arrow([(1120,935),(1290,935)],'查询 / 后续 CDC')
foot('实线表示数据或控制依赖；ROCKETMQ 调度、数仓与企业监控的实际部署边界见正文。',1120)
save(1)

# 2: Three independent scenario lanes.
start('图 2  旁路、灰度与单边验证','是否生效由业务决定；是否上报由采样决定；是否通过由平台规则决定',1330)
lanes=[
 ('旁路：老结果生效',195,'同一输入与依据快照','老逻辑正常执行\n候选逻辑无副作用执行','业务使用老结果','候选结果不参与决策\n两边实际结果按采样上报','PAIR_COMPARE','BASELINE + CANDIDATE\n字段映射比较 → MATCH / DIFF'),
 ('灰度：命中新结果生效',535,'业务灰度路由','命中灰度执行新逻辑\n未命中执行原业务逻辑','开启独立质量采样','采集真实生效的新结果\n可安全执行时补老结果','双边或单边验证','有参考结果 → 双边比较\n只有新结果 → 业务规则认定'),
 ('新增逻辑：单边质量认定',875,'执行新增限次逻辑','旁路：新判断不生效\n灰度：新判断实际生效','采集结果与决策依据','CANDIDATE.allowed\n已用次数 / 申请量 / 上限','SINGLE_VALIDATE','平台独立计算预期并比较\n无可信规则 → OBSERVE_ONLY')]
for title,y,t1,b1,t2,b2,t3,b3 in lanes:
 text(72,y,title,31,GREEN)
 for x,t,b in [(70,t1,b1),(680,t2,b2),(1290,t3,b3)]:card(x,y+58,440,215,t,b,GREEN if x<1200 else BLUE)
 arrow([(510,y+163),(680,y+163)],'执行 / 采样',GREEN)
 arrow([(1120,y+163),(1290,y+163)],'按关联键上报')
foot('灰度未开启质量采样时不产生本平台验证数据；写场景的候选执行必须隔离真实写副作用。',1330)
save(2)

# 3: Correlation lanes converge.
start('图 3  接入、快照与双边关联','各侧路径可以不同；归组字段与标准化后的业务键必须一致',1140)
card(70,185,740,210,'路径 A：CONTEXT 可传递上下文','分流前创建 CorrelationScope\n同线程共享；线程池使用 TTL 包装\n跨进程通过附件传递并恢复',GREEN)
card(990,185,740,210,'路径 B：RULE 无法传递上下文','老侧 requestId、新侧 bizRequestNo\n均映射为 operation；统一类型与格式\n必要时再加入限额项 item 标识',GREEN)
arrow([(440,395),(440,450),(900,450),(900,505)],None,GREEN)
arrow([(1360,395),(1360,450),(900,450)],None,GREEN)
card(350,505,1100,165,'统一归组键','appId + sceneId + planId + runId + stage + matchKey\nside 标记来源，不参与 case_id；eventId 仅用于事件去重')
arrow([(900,670),(900,735)])
card(70,735,440,225,'采集快照','固定 input / result / evidence\n按稳定业务键采样\n可选事务提交后发送',GREEN)
card(680,735,440,225,'上报与可靠边界','本地异步投递 → ROCKETMQ / HTTP\n同一事件重试保持内容不变\n异步入队 ≠ 平台落库')
card(1290,735,440,225,'平台同一实例','case_id 相同\nBASELINE 一行证据\nCANDIDATE 一行证据')
arrow([(510,847),(680,847)],'固定事件')
arrow([(1120,847),(1290,847)],'鉴权 / 去重')
foot('同一 case 的同一 side 只接受一份终态快照；主流程新老调用安排由业务实现。',1140)
save(3)

# 4: configuration.
start('图 4  配置保存、试算、发布与加载','页面与后端已对接；发布计划和加载业务采集配置是两个步骤',1020)
card(70,190,440,220,'用户输入与配置','一份或两份脱敏样例\n配置关联键、字段路径\n选择中文算子与执行方式')
card(680,190,440,220,'后端生成与试算','DesignService\n生成 reconcile + plan\n执行正常 / 差异 / 边界样例')
card(1290,190,440,220,'草稿统一保存','managed_scene / design\ncapture / rule / executor\n历史与并发修改校验')
arrow([(510,300),(680,300)],'提交设计')
arrow([(1120,300),(1290,300)],'保存草稿')
card(680,535,1050,175,'发布：重新试算并保存固定产物','scene_plan / validation_rule / sources / executors\n冻结设计与采集配置；审批接身份与审批体系尚为 TODO')
arrow([(1510,410),(1510,535)],'发布请求')
card(70,785,740,150,'业务端：下载并加载 reconcile.json','按生产者导出；部署到 Spring / Boot / 显式 SDK',GREEN)
card(990,785,740,150,'平台端：处理数据时引用 planId','固定规则口径，防止历史实例受后续编辑影响')
arrow([(1030,710),(1030,750),(440,750),(440,785)],None,GREEN)
arrow([(1370,710),(1370,785)])
foot('当前没有自动拉取或推送；暂停场景拒绝新实例，但不会远程关闭已经运行的采集器。',1020)
save(4)

# 5: execution detailed rows.
start('图 5  采集入库、规则执行与结果认定','每次到达推进状态；按执行器分组；计算在数据库事务外执行',1390)
card(70,185,440,215,'① 接收一侧事件','鉴权与来源校验\n校验固定计划与场景状态\n事件摘要去重 / 冲突拒绝')
card(680,185,440,215,'② 同事务保存','创建 / 锁定 case\n写 evidence + inbox\n首次登记 CASE_DEADLINE')
card(1290,185,440,215,'③ 判断应到侧是否齐全','未齐：WAIT 等待另一侧\n到期仍缺：MISSING\n齐边：创建固定证据任务')
arrow([(510,292),(680,292)],'接受事件')
arrow([(1120,292),(1290,292)],'归组后判断')
card(1290,540,440,215,'④ 任务与调度登记','同 executorRef 一组检查\n登记派发与任务到期工作\n与证据、任务同事务提交')
card(680,540,440,215,'⑤ 平台执行规则','PlatformWorker → RuleEngine\n规则模式处理器 → 取值 / 算子\n生成全部检查项的标准报告')
card(70,540,440,215,'⑥ 验证并保存报告','身份 / 摘要 / 覆盖度校验\n保存 validation_check_result\n更新任务状态')
arrow([(1510,400),(1510,540)],'齐边且需验证')
arrow([(1290,647),(1120,647)],'异步派发')
arrow([(680,647),(510,647)],'标准报告')
card(70,895,440,260,'⑦ 汇总当前实例','双边通过 MATCH / 单边 PASS\n差异 DIFF；缺依据则无法比较\n执行失败 ERROR\n仅观测齐边为 OBSERVED')
card(680,895,440,260,'⑧ 保存历史与问题','追加 validation_outcome\n保留任务 / 证据引用\n异常创建或更新 finding\n成功检查结果同样保留')
card(1290,895,440,260,'⑨ 查询、排查与复验','查看实际值 / 期望值 / 依据\n按新 runId 发起复验\n关联通过实例后标记 FIXED\n原始结果不被人工覆盖',GREEN)
arrow([(290,755),(290,895)],'汇总必需检查')
arrow([(510,1010),(680,1010)],'记录认定')
arrow([(1120,1010),(1290,1010)],'定位问题')
foot('未齐边时不执行双边规则；OBSERVE_ONLY 齐边后直接记录观测结果，无规则任务。',1390)
save(5)

# 6: durable ROCKETMQ flow.
start('图 6  ROCKETMQ 普通消息与延迟检查','已实现 Apache 客户端和消费装配；默认 MYSQL，消息模式显式配置 Broker',1240)
card(70,190,440,225,'平台接收事务','证据 / 实例 / 任务写入\n同事务登记 ROCKETMQ_OUTBOUND\npayload 只保存调度元数据')
card(680,190,440,225,'平台待发队列','durable_work\n提交后按 available_at 领取\n发送失败退避重试')
card(1290,190,440,225,'发送适配器','PlatformScheduleTransport\nRocketMqScheduleTransport\n签名 + 真实客户端桥接')
arrow([(510,300),(680,300)],'提交成功')
arrow([(1120,300),(1290,300)],'发送工作')
card(1290,555,440,215,'ROCKETMQ 普通 / 延迟 Topic','DISPATCH：普通消息\nCASE_DEADLINE：延迟消息\nTASK_DEADLINE：延迟消息',ORANGE)
card(680,555,440,215,'监听器与平台入口','验签 / eventId 一致性\n派发规则或复核截止时间\n异常抛出，由 Broker 重投')
card(70,555,440,215,'数据库状态决定结果','齐边：执行任务\n缺侧到期：MISSING\n未报告到期：TIMEOUT')
arrow([(1510,415),(1510,555)],'executeAt 控制到期')
arrow([(1290,660),(1120,660)],'投递 / 重投')
arrow([(680,660),(510,660)],'幂等状态推进')
card(70,920,740,165,'可靠性边界','Broker 确认后待发项 DONE；不代表比对已完成\n重复可能重算，报告及终态按平台协议幂等',GREEN)
card(990,920,740,165,'三种 ROCKETMQ 用途互相独立','业务采集通道 / 平台内部调度 / 可选远程执行器\n内部 ROCKETMQ 模式仍需轮询平台待发队列',ORANGE)
foot('到期依据始终来自 case / task 的 deadline_at；提前消息拒绝处理，不能提前判缺失。',1240)
save(6)

# 7: issue loop.
start('图 7  异常分析与修复闭环','机器认定与人工处理分别保存；复验必须保留原始失败证据',1070)
card(70,190,440,220,'异常产生','DIFF / MISSING\nERROR / UNCOMPARABLE\nfinding 进入 OPEN')
card(680,190,440,220,'定位原因','查看真实输入 / 结果 / 依据\n检查字段映射和规则口径\n区分业务差异与采集失败')
card(1290,190,440,220,'人工分类处理','EXPECTED：确认预期\nIGNORED：说明忽略原因\n待修复：继续 OPEN',GREEN)
arrow([(510,300),(680,300)],'查询依据')
arrow([(1120,300),(1290,300)],'备注与审计')
card(70,555,440,230,'修复并重新采集','修复业务或平台规则\n同业务键使用新 runId\n新建独立验证实例',GREEN)
card(680,555,440,230,'平台重新认定','仍不通过：继续排查\n新实例 PASS / MATCH\n保留原实例 DIFF 等结论')
card(1290,555,440,230,'关联复验关闭问题','提交 verifiedCaseId\n校验应用 / 场景 / 键 / 阶段\n标记 FIXED 并记录处理历史',GREEN)
arrow([(900,410),(900,465),(290,465),(290,555)],'需要修复',GREEN)
arrow([(510,665),(680,665)],'新实例')
arrow([(1120,665),(1290,665)],'验证通过',GREEN)
card(290,840,1220,150,'分析出口','按实例状态统计差异与完整性；按处理历史统计修复进度',ORANGE)
foot('数仓 / 监控后续通过可靠 CDC 或事件接入；不能直接把 outcome 变化条数当作请求数。',1070)
save(7)

print('Generated:', ', '.join(p.name for p in OUT.glob('*.png')))
