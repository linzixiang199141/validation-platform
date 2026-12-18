# validation-console-vue

Vue 3 + TypeScript 工作台，保留并独立于原 `validation-console`。同一服务入口为 `/studio-vue/`，开发入口为 `http://127.0.0.1:5174/studio-vue/`。

```bash
npm ci
npm run dev
npm test
npm run build
npm run check:assets
```

默认代理后端 `http://127.0.0.1:9080`，可用 `VALIDATION_API_TARGET` 修改。Node 22.12+。先执行前端构建，再在根目录执行 Maven 构建即可共同部署；已构建资源随源码提交，纯 Maven 环境不需要 Node。

完整功能、目录、协议和部署说明见 [Vue 工作台](../docs/Vue工作台.md)。


## 对账结果、异常分析与基础看板

Vue 控制台 `/studio-vue` 已增加三个结果入口，连接现有平台事实表，支持实例列表与详情、逐规则实际/预期值、异常处理闭环和有界结果统计。完整口径、架构、接口、查询边界及扩展 TODO 见 [对账结果与异常分析](../docs/对账结果与异常分析.md)。

## 平台任务运维

“平台运维 → 失败任务与补投”支持三类平台队列查询、失败详情、原任务补投和审计分页，需要当前租户管理员身份。功能目录为 `src/features/operations`，开发代理已包含 `/operations`。数据库升级与操作边界见 [失败任务与补投](../docs/失败任务与补投.md)。

## 业务异常通知

新增场景通知订阅、窗口合并投递、事件详情及死信审计补投入口。部署开关默认关闭，已有平台库先执行通知增量迁移；接入配置、架构图和功能边界见 [业务异常通知与处理](../docs/业务异常通知.md)。普通采集SDK没有新增消息表。
