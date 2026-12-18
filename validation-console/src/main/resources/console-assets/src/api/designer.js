import { post } from "../core/http.js";

/** 配置生成服务API。前端编辑AST，实际生成和规则执行均在平台后端。 */
const designerApi = {
  /** 获取实际可用的算子和执行方式目录。 */ catalog: () =>
    post("/designer/catalog", {}),
  /** 用完整草稿生成采集配置并执行样例。 */ preview: (design) =>
    post("/designer/preview", design),
};

export { designerApi };
