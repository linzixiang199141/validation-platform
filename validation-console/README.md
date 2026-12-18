# validation-console

独立前端资源模块，负责场景管理、采集配置、规则编排、试算发布、历史记录和配置下载。服务端依赖此 JAR 后通过 `/studio` 提供页面，业务 SDK 不引入。

使用原生 ES modules，无第三方前端运行依赖，无 Node 打包要求。目录、依赖边界和扩展方式见 [前端模块设计](../docs/前端模块设计.md)。

在本模块目录执行：

```bash
npm run check
npm test
```

以上检查需要 Node 18+，无需 `npm install`。完整部署由仓库根目录 Maven 构建完成。
