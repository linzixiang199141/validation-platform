/* 自动生成：修改 docs/catalog.json 和 Markdown 后运行 build-docs.py。 */
export const searchIndex = [
  {
    "title": "文档首页",
    "summary": "按任务查找操作、接入、运维和开发说明。",
    "group": "开始使用",
    "href": "index.html",
    "terms": "导航 目录 先看懂对账怎么运转 一、第一次使用 二、按你现在要做的事查找 三、三个容易混淆的地方 四、页面在哪里"
  },
  {
    "title": "快速开始",
    "summary": "用一组限额限次数据走通试算、发布、上报和查结果。",
    "group": "开始使用",
    "href": "quickstart.html",
    "terms": "入门 体验 一、准备平台和身份 二、在四步向导中创建场景 关联同一笔数据 配置规则与等待时间 三、保存、发布和下载 四、让业务应用实际采集 五、确认对账结论 六、接下来怎么用"
  },
  {
    "title": "选择验证场景",
    "summary": "旁路、灰度、单边新逻辑、写入和上下游对账怎么选。",
    "group": "开始使用",
    "href": "scenarios.html",
    "terms": "新接口 灰度 影子 一、场景怎么选 二、结果如何使用与验证 三、读、计算和写分别怎么采集 四、单边怎样认定质量 五、下一步"
  },
  {
    "title": "核心概念",
    "summary": "应用、租户、计划、阶段、关联键与回执有什么区别。",
    "group": "开始使用",
    "href": "concepts.html",
    "terms": "side planId runId stage matchKey bindingId 一、一笔对账如何关联 二、输入、实际结果和计算依据 三、验证类型、规则模式和执行位置 四、几种成功不是同一件事 五、三个配置文件交给谁"
  },
  {
    "title": "工作台操作",
    "summary": "上传样例、配置采集和关联、编排规则、试算与发布。",
    "group": "配置场景与规则",
    "href": "workbench.html",
    "terms": "ValidationType RuleMode ExecutorType 使用入口 四步交互 场景与执行方式 样例与采集配置 比对规则编排 试算与发布 模块与接口 已知边界 采集隔离配置"
  },
  {
    "title": "管理与发布配置",
    "summary": "保存、复制、查看历史、按生产者下载、暂停及下线。",
    "group": "配置场景与规则",
    "href": "configuration.html",
    "terms": "reconcile.json 使用流程 草稿与发布隔离 多场景配置下载 平台生命周期 存储结构 管理接口 代码入口与数据库升级"
  },
  {
    "title": "规则配置与执行",
    "summary": "字段比较、断言、聚合、完整性和执行器。",
    "group": "配置场景与规则",
    "href": "rules.html",
    "terms": "Lua BUILTIN SINGLE_VALIDATE 业务和平台的职责 三个独立维度 发布计划 取值与比较 单边限次断言 集合与汇总 平台 Lua 平台 Java 扩展 独立计算模块 平台算子扩展 Spring 注册示例 非 Spring 平台注册 执行与错误约定 结果与处理"
  },
  {
    "title": "嵌套与集合规则",
    "summary": "JSON Pointer、金额、数组、过滤、投影与集合汇总。",
    "group": "配置场景与规则",
    "href": "expressions.html",
    "terms": "算子 复杂表达式 职责与接口 嵌套取值 集合流水线 新老限次明细完整规则 集合规则与表达式组合 扩展元数据 边界与错误"
  },
  {
    "title": "业务接入总流程",
    "summary": "身份准备、框架选择、接入代码和验收。",
    "group": "接入业务应用",
    "href": "onboarding.html",
    "terms": "Spring Python Go 一、接入流程与双方分工 二、先确定接入方式 三、平台先准备好场景 四、普通 Spring / Spring MVC 接入 1. 引入依赖 2. 装配采集组件 3. 标记采集方法 4. 不加注解时 五、Spring Boot 接入 六、切换到 RocketMQ 上报 七、数据关联和不同业务场景 双系统无法传上下文：RULE 同一调用链可传上下文：CONTEXT 新接口、单边新增逻辑 写操作与灰度 显式 SDK / 已有消息 八、先用 HTTP 跑通一组数据 九、接入验收和常见问题 十、详细参考"
  },
  {
    "title": "低侵入数据采集",
    "summary": "公共组件、Python/Go HTTP与gRPC拦截、已有业务消息和CDC接入。",
    "group": "接入业务应用",
    "href": "low-intrusion.html",
    "terms": "AOP ASGI HTTP CDC Debezium RocketMQ 一、先选择采集位置 二、公共组件统一采集 三、HTTP 接口统一采集 Python ASGI Go HTTP 四、gRPC 接口统一采集 Python 同步 gRPC Go gRPC 五、已有消息与 CDC 六、可观察性与验收 七、实现与部署边界"
  },
  {
    "title": "Java SDK 详解",
    "summary": "Spring XML、JavaConfig、Boot、注解、事务和线程池。",
    "group": "接入业务应用",
    "href": "sdk.html",
    "terms": "AOP AFTER_COMMIT CALLER_RUNS 选择接入方式 普通 Spring XML 普通 Spring Java 配置 Spring Boot 上下文关联：新老逻辑共享一个键 规则关联：双边无法传上下文 无注解 AOP 单边新增逻辑与计算依据 写入结果与事务 消息和查询接入 采样、异常与容量 上报模式与线程池策略 业务隔离与时间边界 监控字段"
  },
  {
    "title": "向导与统一客户端",
    "summary": "四步向导以及 Java/Python/Go 简化采集门面。",
    "group": "接入业务应用",
    "href": "quick-onboarding.html",
    "terms": "ReconcileClient 一、当前已实现与后续范围 二、四步向导 三、Python 最小接入 四、Go 最小接入 五、Java、普通 Spring 和 Boot 六、接收与质量认定的边界 七、能力边界 八、关键代码位置"
  },
  {
    "title": "Python / Go 接入",
    "summary": "非 Java 应用的采集与标准事件协议。",
    "group": "接入业务应用",
    "href": "cross-language.html",
    "terms": " 一、接入结构 二、应用怎样接入 三、限额限次字段映射 四、事件与故障边界 五、验证与扩展方式 六、验收记录 七、Go 接入补充"
  },
  {
    "title": "按模块选择上报通道",
    "summary": "选择客户端依赖及对应服务端。",
    "group": "接入业务应用",
    "href": "reporting-modules.html",
    "terms": "HTTP OpenFeign Dubbo gRPC Thrift SOFA bRPC Tars 一、接入顺序 二、采集组件 三、上报客户端 四、平台服务端 五、选择实例 六、文档发布与维护 监控平台接入"
  },
  {
    "title": "RocketMQ 上报",
    "summary": "消息采集、HTTP 降级、确认与重试。",
    "group": "接入业务应用",
    "href": "rocketmq.html",
    "terms": "消息队列 模块与基础设施 数据流 业务 SDK 发送 平台部署与配置 延迟与重试 可配置上下文 验证范围"
  },
  {
    "title": "Python / Go RPC",
    "summary": "两种语言的 gRPC、Thrift 及支持边界。",
    "group": "接入业务应用",
    "href": "cross-language-rpc.html",
    "terms": " 一、接入架构与支持范围 二、平台先开放接收入口 三、Python 接入 四、Go 接入 五、协议与投递结果 六、验收与测试入口"
  },
  {
    "title": "关联与上下文传递",
    "summary": "共享上下文或规则取键，区分同一次业务操作。",
    "group": "接入业务应用",
    "href": "correlation.html",
    "terms": "TTL 跨线程 一、能力与默认行为 二、两种关联流程 三、配置示例 四、具体接入代码 五、能力检查和运行时处理 六、平台保存、升级与验收"
  },
  {
    "title": "直连与注册发现",
    "summary": "协议支持矩阵、地址模式与失败拦截。",
    "group": "接入业务应用",
    "href": "discovery.html",
    "terms": "Nacos Eureka Consul ZooKeeper etcd SOFARegistry 一、协议与注册中心支持矩阵 二、整体流程 三、模块与按需依赖 四、服务端配置 直连模式 注册中心模式 HTTP 与 OpenFeign 共用 HTTP 服务注册 五、RPC 客户端：普通 Spring 与 Boot 共用 六、OpenFeign 与原生 HTTP OpenFeign：平台目录模式 原生 HTTP 七、注册中心参数与原生限制 SOFARegistry Tars Registry 八、失败处理和运行边界 九、验证范围"
  },
  {
    "title": "Python / Go 注册发现",
    "summary": "语言客户端的目录、缓存与配置。",
    "group": "接入业务应用",
    "href": "cross-language-discovery.html",
    "terms": " 一、能力与目录约定 二、执行流程 三、平台服务端准备 四、Python 配置 五、Go 配置 六、其他 RPC 的兼容范围 七、验证记录与边界"
  },
  {
    "title": "客户端可靠性边界",
    "summary": "默认内存投递、可选文件补传和无客户端 Outbox。",
    "group": "接入业务应用",
    "href": "client-delivery.html",
    "terms": " 采集链路 已移除的历史入口 可选远程校验 平台服务端"
  },
  {
    "title": "文件缓冲与异步补传",
    "summary": "Java、Python、Go 断网暂存、重启恢复、配额和持久化边界。",
    "group": "接入业务应用",
    "href": "file-buffer.html",
    "terms": "文件 磁盘 配额 重试 持久 缓冲 一、解决什么问题 二、数据怎么流转 写入与切割 实时上报与整段删除 小批量发送与有界并发 重启与异常处理 旧目录升级 三、怎么开启 Java：普通 Spring、Spring MVC、Boot Python Go 参数对应 四、如何监控与排查 五、部署和可靠性边界 六、代码与验证入口 本地验证范围"
  },
  {
    "title": "结果、异常与看板",
    "summary": "查看证据和规则明细，标记处理并关联修复后的实例。",
    "group": "查询结果与排查",
    "href": "results.html",
    "terms": "DIFF FIXED 查询 一、当前可以使用的能力 二、数据和页面如何串起来 三、对账结果与异常处理 四、看板口径 五、接口与代码 六、查询边界与权限 七、扩展方案与 TODO 八、本地验证 数据保留与归档"
  },
  {
    "title": "事件协议与联调",
    "summary": "字段、回执、双边样例与完整验收顺序。",
    "group": "查询结果与排查",
    "href": "reporting-contract.html",
    "terms": "ACCEPTED DUPLICATE 一、字段契约 二、限额限次双边样例 三、通过选定通道提交 四、回执不等于比对结果 五、完整联调 六、投递和结果问题分别排查"
  },
  {
    "title": "常见问题",
    "summary": "没有数据、一直等待、缺边、规则错误与冲突怎么查。",
    "group": "查询结果与排查",
    "href": "faq.html",
    "terms": "WAIT MISSING UNCOMPARABLE 409 一、发布了配置，为什么结果列表还是空的 二、SDK 返回成功，为什么平台查不到 三、两侧明明都有数据，为什么一直 WAIT 或出现 MISSING 四、为什么出现 UNCOMPARABLE、ERROR 或 SKIP 五、重发后为什么返回 409 六、修改或下线了场景，SDK 会自动更新吗 七、AOP 没采集到，或担心影响业务执行 八、写操作如何避免把回滚结果当成功 九、规则校验需要业务方查库实现吗 十、结果看板和监控看板有什么区别 十一、如何关闭问题并确认修复 十二、该找谁、带哪些信息"
  },
  {
    "title": "部署与运行",
    "summary": "H2、IDEA、发行包、配置与运行验收。",
    "group": "部署与运维",
    "href": "deployment.html",
    "terms": "启动 JDK Maven 一、选择运行方式 二、H2 演示环境 三、IDEA 与本地 MySQL 四、发行包与按需能力 五、数据库与身份 六、运行验收 调度容量与存量数据库 数据保留与归档"
  },
  {
    "title": "本地 MySQL",
    "summary": "私有配置、数据库结构和启动方式。",
    "group": "部署与运维",
    "href": "local-mysql.html",
    "terms": " 一、准备数据库 二、保存私有配置 三、IDEA 启动 四、终端启动"
  },
  {
    "title": "协议入口与租户配置",
    "summary": "服务端开关、可信身份、独立库和 Topic 配置。",
    "group": "部署与运维",
    "href": "transports-tenancy.html",
    "terms": "多租户 限流 一、整体架构 二、OpenFeign 与原生 HTTP 原生 HTTP Spring Cloud 原生服务发现 Spring Boot 直连接入 OpenFeign 普通 Spring 接入 OpenFeign 三、六种 RPC 接入 模块与协议 普通 Spring 与 Boot 的共同用法 服务端打包与启用 四、租户如何确定 五、存储与执行隔离 六、RocketMQ 多租户流转 七、执行边界与扩展位置 八、验收与排查"
  },
  {
    "title": "运行监控与告警",
    "summary": "Prometheus/Grafana/Alertmanager 和 SkyWalking 的接入配置。",
    "group": "部署与运维",
    "href": "monitoring.html",
    "terms": " 一、能力与数据流 Prometheus 拉取时序 平台主动推送时序 当前采集内容 二、启用与组合 Spring Boot 平台配置 Maven 打包与 IDEA 普通 Spring / Spring MVC 主动推送到 Prometheus / Collector 通道选择、故障与存活检测 三、Prometheus、Grafana、Alertmanager 抓取配置 指标名称与统计口径 对账业务指标 计数流程与幂等口径 看板业务口径 看板配置 告警与通知 四、Apache SkyWalking Agent 与平台启动 OAP 聚合与告警 五、验证与边界"
  },
  {
    "title": "容量与隔离",
    "summary": "已有租户资源隔离以及分表、归档和压测约束。",
    "group": "部署与运维",
    "href": "capacity.html",
    "terms": " 一、当前可用能力 二、身份和资源不能混为一谈 三、如何规划流量隔离 四、从单表演进为分表 五、监控和后续建设"
  },
  {
    "title": "可靠性与能力边界",
    "summary": "幂等、重试、问题通知及后续建设优先级。",
    "group": "部署与运维",
    "href": "reliability.html",
    "terms": " 一、目标与实施顺序 二、数据、指标和通知链路 三、运行监控 四、幂等处理与消息可靠性 现有幂等边界 后续可靠消息验收 五、隔离和结果查询 六、问题通知与处理 七、验证边界"
  },
  {
    "title": "身份与审批待接入项",
    "summary": "SSO、访问授权和外部审批流程的明确边界。",
    "group": "部署与运维",
    "href": "identity-approval.html",
    "terms": " 本次约定 接入位置 后续发布流程 实现边界"
  },
  {
    "title": "失败任务与补投",
    "summary": "查看平台队列死信、按原任务安全补投并追溯操作。",
    "group": "部署与运维",
    "href": "work-operations.html",
    "terms": "DEAD durable_work 审计 重试 租约 一、解决什么问题 二、处理流程 三、重试配置 四、接口与幂等 五、数据库升级与部署 六、实现与验证"
  },
  {
    "title": "业务异常通知与处理",
    "summary": "场景订阅、窗口合并、Webhook投递、失败重试和处理状态。",
    "group": "部署与运维",
    "href": "business-notifications.html",
    "terms": "notification Webhook 通知 订阅 死信 合并 一、如何使用 二、核心数据流 三、发送、重试与幂等 四、部署配置与迁移 五、接口与通知正文 六、三张表及存储边界 七、监控与问题处理 八、代码入口与验证"
  },
  {
    "title": "调度与超时扩展",
    "summary": "索引批抢、固定分桶、有界并行、租约续期及存量迁移。",
    "group": "部署与运维",
    "href": "work-scheduling.html",
    "terms": "DEADLINE durable_work SKIP_LOCKED 续租 容量 清理 一、核心流程 二、从哪里查，如何领取 到期查询 一批三个 SQL 三、并发与租约 四、配置与分桶部署 五、存量迁移与清理 六、验收与容量边界"
  },
  {
    "title": "数据生命周期与限速补偿",
    "summary": "完成任务回收、批量归档、历史回读与RocketMQ低频超时补偿。",
    "group": "部署与运维",
    "href": "data-lifecycle.html",
    "terms": "归档 回收 保留 冷存储 补偿 DEAD 一、解决什么问题 二、哪些数据回收 按实例状态控制 按表处理 三、归档如何保证可查与不误删 四、RocketMQ异常时如何补偿 五、部署配置与迁移 六、监控和后续容量扩展"
  },
  {
    "title": "整体架构",
    "summary": "配置与数据两条链路、模块职责和专题设计入口。",
    "group": "架构与开发",
    "href": "architecture.html",
    "terms": " 核心交互与判断分支 一、职责划分 二、配置管理链路 三、运行数据链路 四、验证方式与执行扩展 五、存储与一致性 六、结果、分析与通知 七、部署与开发入口"
  },
  {
    "title": "比对执行与超时",
    "summary": "写入触发、事务外执行、幂等报告与到期检查。",
    "group": "架构与开发",
    "href": "execution.html",
    "terms": "deadline durable_work 一、写入时触发，事务外执行 二、两种截止时间 三、内部 RocketMQ 异步调度 普通消息与到期检查 四、排查入口 调度容量与存量数据库"
  },
  {
    "title": "模块能力",
    "summary": "各模块解决什么问题、在哪里引入和扩展。",
    "group": "架构与开发",
    "href": "modules.html",
    "terms": " 一、先看整体分工 数据处理流程 二、业务接入模块 SDK 与 Spring 的关系 三、客户端传输模块 四、平台核心模块 规则相关模块如何配合 五、服务端协议适配模块 六、前端与可选远程执行模块 七、示例、兼容测试与运行打包 八、实际接入时怎么选模块 九、租户隔离放在哪里 十、开发定位速查 十一、注册发现与直连扩展模块 十二、跨语言接入 Python / Go RPC 十三、监控模块"
  },
  {
    "title": "代码导航",
    "summary": "按职责定位源码实现。",
    "group": "架构与开发",
    "href": "packages.html",
    "terms": " 服务端 SDK 与 Spring 接入 规则、协议与存储 RocketMQ 启动与引用"
  },
  {
    "title": "存储设计",
    "summary": "各表的用途、写入时机、事务与数据流。",
    "group": "架构与开发",
    "href": "storage.html",
    "terms": " 一、整体架构 从配置到结果 30张表如何分类 二、每张表的作用 配置管理：页面保存的内容 已发布运行方案：真正执行的规则 采集与实例：实际执行的数据 调度与校验：谁来算、算出了什么 异常处理：哪些问题还需要处理 历史认定：当时为什么这样判定 可选远程执行：默认链路不写的4张表 三、配置保存与发布流程 四、采集、比对与超时流程 双侧如何关联 数据齐全后由平台执行 缺边和执行超时分别处理 五、结果、处理和历史之间的关系 三层状态分开理解 关系图：如何还原一次对账 六、限额限次一次请求写哪些表 七、查询、展示和容量边界 页面及接口读取哪里 存储与扩展约束 八、SQL注释与实现定位 业务通知存储补充 数据生命周期与补偿"
  },
  {
    "title": "数据库字段字典",
    "summary": "表和字段的语义、键与查询说明。",
    "group": "架构与开发",
    "href": "schema.html",
    "terms": "MyBatis SQL managed_scene（场景管理主表） managed_design（配置设计快照表） managed_capture（采集点配置表） managed_rule（设计规则配置表） managed_executor（设计执行器配置表） managed_history（场景操作历史表） scene_plan（已发布对账方案表） scene_plan_source（方案数据侧定义表） validation_rule（已发布规则定义表） scene_plan_rule（方案规则关联表） validation_executor（已发布执行器配置表） validation_case（对账实例主表） validation_evidence（采集结果证据表） evidence_inbox（上报事件去重表） durable_work（持久调度队列表） validation_task（规则执行任务表） validation_check_result（逐规则校验结果表） validation_finding（异常处理主表） validation_finding_history（异常处理历史表） validation_outcome（对账认定流水表） validation_outcome_evidence（认定证据关联表） validation_outcome_task（认定任务快照表） sdk_execution（可选远程执行任务表） sdk_execution_rule（可选远程任务规则表） sdk_execution_evidence（可选远程任务证据表） sdk_check_result（可选远程校验报告表） work_operation（平台任务人工补投审计表） notification_subscription（场景通知订阅配置） notification_delivery（冻结的窗口通知批次） notification_event（通知源事件幂等索引）"
  },
  {
    "title": "算子扩展",
    "summary": "服务端目录、中文元数据与平台 SPI。",
    "group": "架构与开发",
    "href": "operator-extension.html",
    "terms": " 中文名称统一由平台管理 自定义能力分两类 当前平台扩展示例 后续配置型算子的落地边界"
  },
  {
    "title": "Vue 开发",
    "summary": "Vue 3 + TypeScript 模块、构建与资源发布。",
    "group": "架构与开发",
    "href": "vue-development.html",
    "terms": " 入口与职责 已接通功能 代码目录 开发运行 构建和部署 编辑保护 验证范围"
  },
  {
    "title": "原版工作台开发",
    "summary": "ES modules 目录与边界。",
    "group": "架构与开发",
    "href": "console-development.html",
    "terms": " 模块职责 前端目录 调用关系 静态资源与部署 扩展功能 本地检查 并行 Vue 实现"
  },
  {
    "title": "文档维护",
    "summary": "目录、单一正文、生成与链接检查。",
    "group": "架构与开发",
    "href": "docs-maintenance.html",
    "terms": " 一、文档怎么组织 二、修改与新增 三、生成和检查 四、发布边界"
  },
  {
    "title": "历史验证记录",
    "summary": "各阶段测试的当时环境和边界，不是当前环境状态。",
    "group": "历史参考",
    "href": "verification-history.html",
    "terms": " 业务异常通知验证（2026-12-14） 平台失败任务运维验证（2026-12-14） 历史交付验证（2026-11-19） 已完成 未验证/未实现 复现 关系存储拆分验证 采集隔离与可配置投递 配置统一管理 前端模块拆分 Vue 并行工作台 本机 MySQL 联调（2026-11-19） 表注释与存储文档核验（2026-11-19） 职责分包验证"
  },
  {
    "title": "普通 Spring / Spring MVC",
    "summary": "模块依赖、配置、示例及生命周期。",
    "group": "采集组件",
    "href": "module-spring.html",
    "terms": "validation-spring 一、接入前准备 二、依赖与通道 三、Java 配置 四、XML 配置 五、业务采集点 六、关联、容量与配置变更 七、验收"
  },
  {
    "title": "CollectionSetup.java",
    "summary": "完整代码样例",
    "group": "代码示例",
    "href": "module-spring-example-collectionsetup.html",
    "terms": "CollectionSetup "
  },
  {
    "title": "Spring Boot starter",
    "summary": "模块依赖、配置、示例及生命周期。",
    "group": "采集组件",
    "href": "module-boot.html",
    "terms": "validation-spring-boot-starter 一、接入前准备 二、Maven 依赖 三、开启并加载平台配置 四、选择通道 五、业务方法与配置覆盖 六、启动检查与验收"
  },
  {
    "title": "业务消息 / CDC 数据源",
    "summary": "独立Spring消费组、原文映射、平台确认后ACK与部署。",
    "group": "采集组件",
    "href": "source-rocketmq.html",
    "terms": "Debezium SourceProcessor 一、模块职责 二、数据流与确认 三、配置与启动 四、源配置字段 五、限额限次消息示例 六、CDC 语义与边界 七、隔离、监控与排障"
  },
  {
    "title": "语言无关协议",
    "summary": "模块依赖、配置、示例及生命周期。",
    "group": "跨语言接入",
    "href": "contract.html",
    "terms": "validation-contract 一、下载与用途 二、身份、事件与归组 三、可移植关联键 四、失败与兼容边界"
  },
  {
    "title": "Python 采集与 HTTP / RPC",
    "summary": "模块依赖、配置、示例及生命周期。",
    "group": "跨语言接入",
    "href": "sdk-python.html",
    "terms": "validation-sdk-python 一、安装与前置配置 二、最小接入代码 三、两侧怎样关联 四、采集与投递的影响 五、关键语义与监控 六、扩展与本次范围 七、运行测试 八、RPC 可选安装与入口 九、注册发现 文件补传的批量与并发"
  },
  {
    "title": "Go 采集与 HTTP",
    "summary": "模块依赖、配置、示例及生命周期。",
    "group": "跨语言接入",
    "href": "sdk-go.html",
    "terms": "validation-sdk-go 一、安装与模块边界 二、平台配置与双方关联 三、最小接入 四、上下文关联与跨 goroutine 五、数据和精度约束 六、投递策略与故障处理 七、测试和支持范围 文件补传的批量与并发"
  },
  {
    "title": "Go gRPC / Thrift",
    "summary": "模块依赖、配置、示例及生命周期。",
    "group": "跨语言接入",
    "href": "sdk-go-rpc.html",
    "terms": "validation-transport-go-rpc 一、依赖与安装 二、选择通道并装配 SDK 三、协议与安全边界 四、平台准备与互通验收 五、代码入口 六、注册发现"
  },
  {
    "title": "原生 HTTP / 核心 SDK",
    "summary": "模块依赖、配置、示例及生命周期。",
    "group": "上报客户端",
    "href": "report-http.html",
    "terms": "validation-sdk 一、接入前准备 二、依赖选择 三、原生 HTTP 通道 四、框架装配 普通 Spring / Spring MVC Spring Boot 五、直接发送与采集入口 六、注册发现与降级 七、接口契约与回执 八、联调与验收 九、常见问题与运行边界 文件补传的批量与并发"
  },
  {
    "title": "HTTP 注册发现",
    "summary": "模块依赖、配置、示例及生命周期。",
    "group": "上报客户端",
    "href": "report-http-discovery.html",
    "terms": "validation-transport-http-discovery 一、接入前准备 二、依赖 三、Bean 与地址配置 四、平台发布 HTTP 实例 五、采集组件装配 普通 Spring / Spring MVC Spring Boot 六、刷新与故障 七、支持范围 八、联调与验收 九、常见问题与运行边界"
  },
  {
    "title": "HttpDiscoveryReportingConfiguration.java",
    "summary": "完整代码样例",
    "group": "代码示例",
    "href": "report-http-discovery-example-httpdiscoveryreportingconfiguration.html",
    "terms": "HttpDiscoveryReportingConfiguration "
  },
  {
    "title": "OpenFeign",
    "summary": "模块依赖、配置、示例及生命周期。",
    "group": "上报客户端",
    "href": "report-openfeign.html",
    "terms": "validation-transport-openfeign 一、接入前准备 二、Maven 依赖 三、地址模式与 Spring Cloud 原生接入 Boot：原生 Consul 示例 Boot：直连配置 四、普通 Spring 5 五、平台目录模式（PLATFORM_REGISTRY） 六、隔离与参数 七、平台与回执 八、联调与验收 九、常见问题与运行边界"
  },
  {
    "title": "RocketMQ",
    "summary": "模块依赖、配置、示例及生命周期。",
    "group": "上报客户端",
    "href": "report-rocketmq.html",
    "terms": "validation-transport-rocketmq 一、接入前准备 二、依赖与平台分配参数 三、Spring Bean 与 HTTP 降级 四、采集组件装配 普通 Spring / Spring MVC Spring Boot 五、发送、重试和确认 六、平台部署与租户隔离 七、上下文、监控与关闭 八、联调与验收 九、常见问题与运行边界"
  },
  {
    "title": "RPC 公共配置",
    "summary": "模块依赖、配置、示例及生命周期。",
    "group": "上报客户端",
    "href": "report-rpc.html",
    "terms": "validation-transport-rpc 一、接入前准备 二、依赖与协议选择 三、无 Spring / 旧 Spring 的直连方式 四、手动创建注册发现配置 五、契约、扩展与异常 六、联调"
  },
  {
    "title": "Dubbo",
    "summary": "模块依赖、配置、示例及生命周期。",
    "group": "上报客户端",
    "href": "report-dubbo.html",
    "terms": "validation-transport-dubbo 一、接入前准备 二、Maven 依赖 三、配置客户端 Bean 四、选择地址模式 DIRECT 直连 REGISTRY 注册发现 五、接入采集组件 普通 Spring / Spring MVC Spring Boot 六、平台服务端对应配置 七、协议特性与确认语义 八、联调与验收 九、常见问题与运行边界"
  },
  {
    "title": "DubboReportingConfiguration.java",
    "summary": "完整代码样例",
    "group": "代码示例",
    "href": "report-dubbo-example-dubboreportingconfiguration.html",
    "terms": "DubboReportingConfiguration "
  },
  {
    "title": "gRPC",
    "summary": "模块依赖、配置、示例及生命周期。",
    "group": "上报客户端",
    "href": "report-grpc.html",
    "terms": "validation-transport-grpc 一、接入前准备 二、Maven 依赖 三、配置客户端 Bean 四、选择地址模式 DIRECT 直连 REGISTRY 注册发现 五、接入采集组件 普通 Spring / Spring MVC Spring Boot 六、平台服务端对应配置 七、协议特性与确认语义 八、联调与验收 九、常见问题与运行边界"
  },
  {
    "title": "GrpcReportingConfiguration.java",
    "summary": "完整代码样例",
    "group": "代码示例",
    "href": "report-grpc-example-grpcreportingconfiguration.html",
    "terms": "GrpcReportingConfiguration "
  },
  {
    "title": "Thrift",
    "summary": "模块依赖、配置、示例及生命周期。",
    "group": "上报客户端",
    "href": "report-thrift.html",
    "terms": "validation-transport-thrift 一、接入前准备 二、Maven 依赖 三、配置客户端 Bean 四、选择地址模式 DIRECT 直连 REGISTRY 注册发现 五、接入采集组件 普通 Spring / Spring MVC Spring Boot 六、平台服务端对应配置 七、协议特性与确认语义 八、联调与验收 九、常见问题与运行边界"
  },
  {
    "title": "ThriftReportingConfiguration.java",
    "summary": "完整代码样例",
    "group": "代码示例",
    "href": "report-thrift-example-thriftreportingconfiguration.html",
    "terms": "ThriftReportingConfiguration "
  },
  {
    "title": "SOFARPC",
    "summary": "模块依赖、配置、示例及生命周期。",
    "group": "上报客户端",
    "href": "report-sofa.html",
    "terms": "validation-transport-sofa 一、接入前准备 二、Maven 依赖 三、配置客户端 Bean 四、选择地址模式 DIRECT 直连 REGISTRY 注册发现 SOFARegistry 原生模式 五、接入采集组件 普通 Spring / Spring MVC Spring Boot 六、平台服务端对应配置 七、协议特性与确认语义 八、联调与验收 九、常见问题与运行边界"
  },
  {
    "title": "SofaReportingConfiguration.java",
    "summary": "完整代码样例",
    "group": "代码示例",
    "href": "report-sofa-example-sofareportingconfiguration.html",
    "terms": "SofaReportingConfiguration "
  },
  {
    "title": "bRPC Java",
    "summary": "模块依赖、配置、示例及生命周期。",
    "group": "上报客户端",
    "href": "report-brpc.html",
    "terms": "validation-transport-brpc 一、接入前准备 二、Maven 依赖 三、配置客户端 Bean 四、选择地址模式 DIRECT 直连 REGISTRY 注册发现 五、接入采集组件 普通 Spring / Spring MVC Spring Boot 六、平台服务端对应配置 七、协议特性与确认语义 八、联调与验收 九、常见问题与运行边界"
  },
  {
    "title": "BrpcReportingConfiguration.java",
    "summary": "完整代码样例",
    "group": "代码示例",
    "href": "report-brpc-example-brpcreportingconfiguration.html",
    "terms": "BrpcReportingConfiguration "
  },
  {
    "title": "Tars",
    "summary": "模块依赖、配置、示例及生命周期。",
    "group": "上报客户端",
    "href": "report-tars.html",
    "terms": "validation-transport-tars 一、接入前准备 二、Maven 依赖 三、配置客户端 Bean 四、选择地址模式 DIRECT 直连 REGISTRY 注册发现 Tars Registry 原生模式 五、接入采集组件 普通 Spring / Spring MVC Spring Boot 六、平台服务端对应配置 七、协议特性与确认语义 八、联调与验收 九、常见问题与运行边界"
  },
  {
    "title": "TarsReportingConfiguration.java",
    "summary": "完整代码样例",
    "group": "代码示例",
    "href": "report-tars-example-tarsreportingconfiguration.html",
    "terms": "TarsReportingConfiguration "
  },
  {
    "title": "HTTP / OpenFeign 服务端",
    "summary": "模块依赖、配置、示例及生命周期。",
    "group": "平台服务端",
    "href": "server-http.html",
    "terms": "validation-server 一、准备平台基础配置 二、启动方式 三、接收契约 四、发布到注册中心 Spring Cloud 原生注册（SPRING_CLOUD） 平台目录注册（REGISTRY） 五、联调与排障 监控平台 对账业务监控 业务异常通知"
  },
  {
    "title": "RPC 公共入口",
    "summary": "模块依赖、配置、示例及生命周期。",
    "group": "平台服务端",
    "href": "server-rpc.html",
    "terms": "validation-transport-rpc-server 一、谁引入 二、配置认证身份 三、处理流程 四、Spring 装配 五、回执与验收"
  },
  {
    "title": "RocketMQ 消费与调度",
    "summary": "模块依赖、配置、示例及生命周期。",
    "group": "平台服务端",
    "href": "server-rocketmq.html",
    "terms": "validation-transport-rocketmq-server 一、准备 Broker 与平台 二、打包与启动 三、单租户配置 四、普通 Spring 平台 五、消费、调度与确认 六、多租户与生命周期 七、联调与监控"
  },
  {
    "title": "Dubbo 服务端",
    "summary": "模块依赖、配置、示例及生命周期。",
    "group": "平台服务端",
    "href": "server-dubbo.html",
    "terms": "validation-transport-dubbo-server 一、职责与前置条件 二、按需打包 三、启用直连监听 四、注册中心模式 五、关键配置与协议差异 六、联调步骤 七、故障定位与验证范围"
  },
  {
    "title": "gRPC 服务端",
    "summary": "模块依赖、配置、示例及生命周期。",
    "group": "平台服务端",
    "href": "server-grpc.html",
    "terms": "validation-transport-grpc-server 一、职责与前置条件 二、按需打包 三、启用直连监听 四、注册中心模式 五、关键配置与协议差异 六、联调步骤 七、故障定位与验证范围"
  },
  {
    "title": "Thrift 服务端",
    "summary": "模块依赖、配置、示例及生命周期。",
    "group": "平台服务端",
    "href": "server-thrift.html",
    "terms": "validation-transport-thrift-server 一、职责与前置条件 二、按需打包 三、启用直连监听 四、注册中心模式 五、关键配置与协议差异 六、联调步骤 七、故障定位与验证范围"
  },
  {
    "title": "SOFARPC 服务端",
    "summary": "模块依赖、配置、示例及生命周期。",
    "group": "平台服务端",
    "href": "server-sofa.html",
    "terms": "validation-transport-sofa-server 一、职责与前置条件 二、按需打包 三、启用直连监听 四、注册中心模式 SOFARegistry 原生模式 五、关键配置与协议差异 六、联调步骤 七、故障定位与验证范围"
  },
  {
    "title": "bRPC Java 服务端",
    "summary": "模块依赖、配置、示例及生命周期。",
    "group": "平台服务端",
    "href": "server-brpc.html",
    "terms": "validation-transport-brpc-server 一、职责与前置条件 二、按需打包 三、启用直连监听 四、注册中心模式 五、关键配置与协议差异 六、联调步骤 七、故障定位与验证范围"
  },
  {
    "title": "Tars 服务端",
    "summary": "模块依赖、配置、示例及生命周期。",
    "group": "平台服务端",
    "href": "server-tars.html",
    "terms": "validation-transport-tars-server 一、职责与前置条件 二、按需打包 三、启用直连监听 四、注册中心模式 Tars Registry 原生模式 五、关键配置与协议差异 六、联调步骤 七、故障定位与验证范围"
  },
  {
    "title": "发行打包与协议选择",
    "summary": "模块依赖、配置、示例及生命周期。",
    "group": "平台服务端",
    "href": "server-distribution.html",
    "terms": "validation-server-distribution 一、选择构建依赖 二、运行时配置 三、发布验收 监控平台"
  },
  {
    "title": "监控通用接口",
    "summary": "模块依赖、配置、示例及生命周期。",
    "group": "监控平台",
    "href": "monitoring-api.html",
    "terms": "validation-monitoring-api 接入与配置"
  },
  {
    "title": "Prometheus / Grafana / Alertmanager",
    "summary": "模块依赖、配置、示例及生命周期。",
    "group": "监控平台",
    "href": "monitoring-prometheus.html",
    "terms": "validation-monitoring-prometheus 接入与配置"
  },
  {
    "title": "OTLP 主动推送",
    "summary": "主动推送到 Prometheus 或 Collector，支持与拉取组合。",
    "group": "监控平台",
    "href": "monitoring-otlp.html",
    "terms": "OTLP 推送 validation-monitoring-otlp 启用 普通 Spring / Java 交互流程 指标与可靠性"
  },
  {
    "title": "Apache SkyWalking",
    "summary": "模块依赖、配置、示例及生命周期。",
    "group": "监控平台",
    "href": "monitoring-skywalking.html",
    "terms": "validation-monitoring-skywalking 接入与配置 独立 Agent 验收"
  },
  {
    "title": "计算算子模块",
    "summary": "算子 SPI 与工程说明。",
    "group": "开发与部署参考",
    "href": "module-operators.html",
    "terms": " 算子明细与复杂取值"
  },
  {
    "title": "原版工作台模块",
    "summary": "资源与前端校验。",
    "group": "开发与部署参考",
    "href": "module-console.html",
    "terms": " "
  },
  {
    "title": "Vue 工作台模块",
    "summary": "前端开发和构建。",
    "group": "开发与部署参考",
    "href": "module-console-vue.html",
    "terms": " 对账结果、异常分析与基础看板 平台任务运维 业务异常通知"
  },
  {
    "title": "监控部署物料",
    "summary": "看板与告警文件的部署位置。",
    "group": "开发与部署参考",
    "href": "monitoring-deployment.html",
    "terms": " "
  },
  {
    "title": "项目首页",
    "summary": "仓库入口和运行方法。",
    "group": "开发与部署参考",
    "href": "project-overview.html",
    "terms": " 一、使用路径 二、网页入口 三、本地启动 四、能力边界"
  },
  {
    "title": "HttpCollectionConfiguration.java",
    "summary": "完整代码样例",
    "group": "代码示例",
    "href": "example-httpcollectionconfiguration-java.html",
    "terms": "HttpCollectionConfiguration "
  },
  {
    "title": "RocketMqCollectionConfiguration.java",
    "summary": "完整代码样例",
    "group": "代码示例",
    "href": "example-rocketmqcollectionconfiguration-java.html",
    "terms": "RocketMqCollectionConfiguration "
  },
  {
    "title": "collection-http.xml",
    "summary": "完整代码样例",
    "group": "代码示例",
    "href": "example-collection-http-xml.html",
    "terms": "collection-http "
  },
  {
    "title": "evidence-baseline.json",
    "summary": "完整代码样例",
    "group": "代码示例",
    "href": "example-evidence-baseline-json.html",
    "terms": "evidence-baseline "
  },
  {
    "title": "evidence-candidate.json",
    "summary": "完整代码样例",
    "group": "代码示例",
    "href": "example-evidence-candidate-json.html",
    "terms": "evidence-candidate "
  },
  {
    "title": "plan.json",
    "summary": "完整代码样例",
    "group": "代码示例",
    "href": "example-plan-json.html",
    "terms": "plan "
  },
  {
    "title": "reconcile-baseline.json",
    "summary": "完整代码样例",
    "group": "代码示例",
    "href": "example-reconcile-baseline-json.html",
    "terms": "reconcile-baseline "
  },
  {
    "title": "reconcile-candidate.json",
    "summary": "完整代码样例",
    "group": "代码示例",
    "href": "example-reconcile-candidate-json.html",
    "terms": "reconcile-candidate "
  },
  {
    "title": "BusinessIngressExamples.java",
    "summary": "完整代码样例",
    "group": "代码示例",
    "href": "example-businessingressexamples-java.html",
    "terms": "BusinessIngressExamples "
  },
  {
    "title": "limit-single.json",
    "summary": "完整代码样例",
    "group": "代码示例",
    "href": "example-limit-single-json.html",
    "terms": "limit-single "
  },
  {
    "title": "limit_capture.py",
    "summary": "完整代码样例",
    "group": "代码示例",
    "href": "example-limit_capture-py.html",
    "terms": "limit_capture "
  },
  {
    "title": "reconcile.json",
    "summary": "完整代码样例",
    "group": "代码示例",
    "href": "example-reconcile-json.html",
    "terms": "reconcile "
  },
  {
    "title": "limit_go.go",
    "summary": "完整代码样例",
    "group": "代码示例",
    "href": "example-limit_go-go.html",
    "terms": "limit_go "
  },
  {
    "title": "limit_rpc.py",
    "summary": "完整代码样例",
    "group": "代码示例",
    "href": "example-limit_rpc-py.html",
    "terms": "limit_rpc "
  },
  {
    "title": "registry_rpc.py",
    "summary": "完整代码样例",
    "group": "代码示例",
    "href": "example-registry_rpc-py.html",
    "terms": "registry_rpc "
  },
  {
    "title": "registry_rpc_go.go",
    "summary": "完整代码样例",
    "group": "代码示例",
    "href": "example-registry_rpc_go-go.html",
    "terms": "registry_rpc_go "
  },
  {
    "title": "limit_rpc_go.go",
    "summary": "完整代码样例",
    "group": "代码示例",
    "href": "example-limit_rpc_go-go.html",
    "terms": "limit_rpc_go "
  },
  {
    "title": "reconcile-go.json",
    "summary": "完整代码样例",
    "group": "代码示例",
    "href": "example-reconcile-go-json.html",
    "terms": "reconcile-go "
  }
];
