import { readFile, readdir } from "node:fs/promises";
import { fileURLToPath, pathToFileURL } from "node:url";
import path from "node:path";
import { execFileSync } from "node:child_process";
import assert from "node:assert/strict";

/** 无第三方依赖的模块检查：语法、导入路径、导出名称、循环依赖和静态清单。 */
const root = fileURLToPath(
  new URL("../src/main/resources/console-assets/", import.meta.url),
);
/** 按目录递归枚举源文件，结果排序便于稳定检查。 */
async function walk(directory) {
  const paths = [];
  for (const entry of await readdir(directory, { withFileTypes: true })) {
    const p = path.join(directory, entry.name);
    if (entry.isDirectory()) paths.push(...(await walk(p)));
    else paths.push(p);
  }
  return paths.sort();
}
const files = await walk(root);
const modules = files.filter((p) => p.endsWith(".js"));
const graph = new Map();
for (const file of modules) {
  execFileSync(process.execPath, ["--check", file], { stdio: "pipe" });
  const code = await readFile(file, "utf8");
  const references = [
    ...code.matchAll(/import\s+\{([^}]+)\}\s+from\s+["']([^"']+)["']/g),
  ];
  const dependencies = [];
  for (const [, names, reference] of references) {
    assert.ok(
      reference.startsWith("."),
      `模块只能使用显式相对导入: ${file}: ${reference}`,
    );
    const target = path.resolve(path.dirname(file), reference);
    assert.ok(modules.includes(target), `缺少模块: ${target}`);
    dependencies.push(target);
    const exports = await import(pathToFileURL(target));
    for (const name of names
      .split(",")
      .map((n) => n.trim())
      .filter(Boolean)) {
      assert.ok(name in exports, `模块 ${target} 未导出 ${name}`);
    }
  }
  if (file.includes(`${path.sep}features${path.sep}`)) {
    assert.ok(
      !/\bfetch\s*\(|["']\/designer\//.test(code),
      `功能模块须通过api层调用后端: ${file}`,
    );
  }
  graph.set(file, dependencies);
}
/** 从工作台和文档中心两个显式入口遍历所有模块，避免循环依赖和遗漏未接线模块。 */
function visit(file, stack = [], visited = new Set()) {
  assert.ok(
    !stack.includes(file),
    `循环依赖: ${[...stack, file].map((p) => path.relative(root, p)).join(" -> ")}`,
  );
  if (visited.has(file)) return visited;
  for (const dependency of graph.get(file))
    visit(dependency, [...stack, file], visited);
  visited.add(file);
  return visited;
}
const visited = visit(path.join(root, "src/main.js"));
visit(path.join(root, "docs/docs.js"), [], visited);
assert.equal(visited.size, modules.length, "存在未接入启动入口的模块");
const declared = (await readFile(path.join(root, "public-assets.txt"), "utf8"))
  .split(/\r?\n/)
  .map((s) => s.trim())
  .filter((s) => s && !s.startsWith("#"));
const actual = files
  .filter((p) => /\.(js|css|html|png|svg)$/.test(p))
  .map((p) => path.relative(root, p).split(path.sep).join("/"));
assert.equal(new Set(declared).size, declared.length, "静态清单有重复项");
assert.deepEqual([...declared].sort(), actual.sort(), "静态清单与文件不一致");
for (const file of files.filter((p) => p.endsWith(".css"))) {
  for (const [, reference] of (await readFile(file, "utf8")).matchAll(
    /@import\s+url\(["']([^"']+)["']\)/g,
  )) {
    assert.ok(
      files.includes(path.resolve(path.dirname(file), reference)),
      `CSS引用不存在: ${reference}`,
    );
  }
}
const html = await readFile(path.join(root, "index.html"), "utf8");
assert.equal(
  [...html.matchAll(/<script\b/g)].length,
  1,
  "页面必须只有一个模块启动入口",
);
assert.match(html, /<script\s+type="module"\s+src="\/studio\/src\/main.js"/);
console.log(
  `${modules.length} 个 ES 模块、${declared.length} 个静态资源检查通过；无循环依赖。`,
);
