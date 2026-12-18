import { renderMermaidSVG } from "beautiful-mermaid";
/** 批量读取构建器提供的文档图源；仅构建时运行，不在浏览器加载依赖。 */
let input = "";
for await (const chunk of process.stdin) input += chunk;
const results = {};
for (const {name, code} of JSON.parse(input)) {
  try {
    results[name] = renderMermaidSVG(code, {
      bg: "#ffffff", fg: "#25334a", accent: "#245bd4", muted: "#4c5d75", line: "#8190a5",
      font: "PingFang SC, Microsoft YaHei, sans-serif",
    }).replace(/@import\s+url\([^;]+;/g, "").replace(/font-family: [^;]+;/g, 'font-family: "PingFang SC", "Microsoft YaHei", system-ui, sans-serif;');
  } catch (error) {
    throw new Error(`文档图 ${name} 渲染失败: ${error.message}`);
  }
}
process.stdout.write(JSON.stringify(results));
