# Vue 工作台

首次接入可使用 [四步向导与统一客户端](简化接入与平台演进.md)；已有消息订阅、CDC 和完整性补账的后续边界也在该文档说明。

新增 `validation-console-vue` 模块，与原 `validation-console` 并行保留。Vue 页面使用 Vue 3、TypeScript 和 Vite，采用单文件组件实现交互；不依赖原版页面脚本，也没有在 Vue 页面中嵌入旧工作台。

## 入口与职责

| 项目 | 原版 | Vue 版 |
|---|---|---|
| Maven 模块 | validation-console | validation-console-vue |
| 服务访问入口 | `/studio` | `/studio-vue/` |
| 页面实现 | 原生 JS ES modules | Vue SFC + TypeScript |
| 静态资源 | console-assets | vue-console-assets |
| 控制器 | ConsoleController | VueConsoleController |
| 后端接口 | `/designer/*` | 相同接口 |

两套页面读取和更新同一份平台配置。草稿、已发布产物和并发序号仍由服务端管理；从不同页面同时编辑也会通过 409 拒绝覆盖。业务 SDK、规则引擎和数据库结构没有因此调整。

## 已接通功能

- 场景列表：应用/场景/状态筛选、游标分页、跨页选择、打开、复制、暂停、恢复接收和下线。
- 采集编辑：样例文本与文件上传、字段路径提示、结果/依据预览、关联键映射、上下文模式、多数据侧、采样与同步/异步投递、队列满策略和线程池参数。
- 规则编辑：ValidationType、RuleMode、ExecutorType 分类，服务端算子目录，字段/断言/聚合/完整性，递归计算、ROOT/CURRENT、集合过滤/投影/展开、平台 Lua 和已部署扩展参数。
- 试算发布：默认与附加样例、预期结果、实际/期望值、关联快照和取值轨迹。发布前先保存并使用返回序号重新调用平台试算和发布。
- 配置管理：保存、导入/导出设计、历史查看和恢复、已发布规则与采集配置查看/复制/下载、多场景合并导出。

样例只为编辑提供初始数据，不会自动推断业务判定规则。内置算子来自服务端目录；平台仍是唯一业务规则执行方。复杂规则的高级 JSON 编辑入口保留，用于扩展参数。

## 代码目录

```text
validation-console-vue/
  package.json / package-lock.json   Node 依赖与锁定清单
  pom.xml                           静态资源 JAR，服务端直接依赖
  vite.config.ts                    独立开发服务和接口代理
  scripts/                          打包资源、检查源码摘要
  tests/                            状态/API 测试和 Vue 组件测试
  src/
    App.vue                         页面装配和导航
    types.ts                        与 Java 请求/响应对齐的协议类型
    api/platform.ts                 同源 HTTP、认证、超时和明确请求字段
    state/workbench.ts              状态与保存/试算/发布/历史操作
    domain/design.ts                设计初值、导入检查和表达式工厂
    templates/                      限额限次、嵌套集合样例
    components/                     JSON 编辑器、已发布产物面板
    features/
      management/                   场景列表
      scene/                        场景与执行器
      capture/                      样例与采集配置
      rules/                        规则编排、递归表达式、算子参数
      preview/                      试算报告与发布
      history/                      历史查看与恢复
    shared/                         JSON Pointer、下载、文案
    styles.css                      布局、组件与响应式样式
    main/resources/vue-console-assets/  随 Maven 打包的已构建资源
```

```mermaid
flowchart LR
  A[Vue 页面与组件] --> B[workbench 状态与操作]
  B --> C[类型化 API 客户端]
  C --> D[现有 DesignerController]
  D --> E[配置保存 / 规则生成 / 试算 / 发布]
  F[原 validation-console] --> D
  G[Vite 生产构建] --> H[Vue 静态资源 JAR]
  H --> I[VueConsoleController /studio-vue/]
```

状态使用应用实例内的 Vue 响应式对象，通过 provide/inject 注入组件，没有跨页面全局变量。组件按功能拆分；规则表达式由递归组件编辑。当前界面使用步骤导航，不依赖前端路由库，刷新后重新连接平台并打开已保存场景。

## 开发运行

Node 22.12+；本机验证使用 Node 24.9。先启动平台服务（下例端口 9080），然后在前端模块目录执行：

```bash
cd validation-console-vue
npm ci
npm run dev
```

打开 `http://127.0.0.1:5174/studio-vue/`。开发服务将 `/designer` 请求代理到 `http://127.0.0.1:9080`，使用已有管理员令牌连接。不同后端地址通过环境变量配置：

```bash
VALIDATION_API_TARGET=http://127.0.0.1:19085 npm run dev
```

令牌只保存在当前页面内存，不写入源码、配置下载、localStorage 或 sessionStorage。独立开发服务仅监听本机地址。

## 构建和部署

模块内执行：

```bash
npm ci
npm test
npm run build
npm run check:assets
```

`build` 先执行 `vue-tsc` 类型检查，再由 Vite 构建，最后将产物复制到 `src/main/resources/vue-console-assets` 并生成精确静态资源清单、源码摘要。同步的资源与锁文件一起纳入代码管理，保证只运行 Maven 的环境也可以部署 Vue 页面。

随后在仓库根目录执行：

```bash
mvn clean verify
```

重启平台服务后即可同时访问两个工作台。普通 Maven 构建不会自动运行 npm，也不会自动刷新已提交的前端产物；修改 Vue 后必须执行上述前端构建。`check:assets` 检查源码与产物摘要是否匹配，适合加入前端 CI。

静态资源由精确清单公开，不扩大 `/studio-vue/**` 整段匿名访问权限；源码摘要、源码和清单文件本身不公开。管理接口继续使用平台认证，保留 CSP 与 nosniff。

## 编辑保护

- 请求进行中禁用编辑和重复操作；失败保留用户草稿并显示错误。
- JSON 解析失败保留输入原文，切换步骤不丢失，保存/试算/发布被阻止；大整数要求使用字符串。
- 修改设计使旧试算失效；慢响应在草稿变化后不覆盖当前结果。
- 保存失败不继续发布；保存成功但发布失败时保留新序号，便于查询平台状态后重试。
- 已发布下载直接读取冻结产物，不使用未发布编辑代替；下载不等于 SDK 已应用。
- 服务端请求严格只提交协议字段，不将列表摘要中的数据库键或状态字段夹带进请求。

## 验证范围

Vue 类型检查、生产构建与自动化测试通过；Java 集成测试覆盖两套静态入口、脚本/CSS MIME、鉴权和未公开路径拒绝。

浏览器使用隔离 H2 示例服务，验证四步页面、限额限次四条规则与嵌套集合试算、保存发布、历史查看和恢复、暂停后的零采样配置读取、场景复制，以及非法 JSON 跨步骤保留和阻止提交。开发代理和服务端打包入口均已实际加载。

未引入新的数据分析或告警业务页面；相关后端能力仍按现有边界演进。未连接真实 MySQL、ROCKETMQ 或 HTTP，也没有执行用户现有数据库的迁移。
