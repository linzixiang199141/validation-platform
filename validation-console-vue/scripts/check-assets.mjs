import { readdir, readFile } from "node:fs/promises";
import { resolve, relative } from "node:path";
import { createHash } from "node:crypto";
/** 检查提交的 Maven 静态资源是否与源码匹配，防止只改 Vue 而部署旧页面。 */
const root = resolve(import.meta.dirname, "..");
const output = resolve(root, "src/main/resources/vue-console-assets");
const expected = JSON.parse(
  await readFile(resolve(output, "source-digests.json"), "utf8"),
);
async function files(dir) {
  const out = [];
  for (const e of await readdir(dir, { withFileTypes: true })) {
    const p = resolve(dir, e.name);
    if (e.isDirectory()) out.push(...(await files(p)));
    else out.push(p);
  }
  return out.sort();
}
const sources = (await files(resolve(root, "src")))
  .filter((p) => !p.startsWith(resolve(root, "src/main") + "/"))
  .map((p) => relative(root, p));
sources.push(
  ...[
    "package.json",
    "package-lock.json",
    "vite.config.ts",
    "tsconfig.json",
    "index.html",
    "scripts/package-assets.mjs",
  ],
);
if (
  JSON.stringify(sources.sort()) !==
  JSON.stringify(Object.keys(expected).sort())
)
  throw Error("源码文件清单变化，请执行 npm run build");
for (const name of sources) {
  const hash = createHash("sha256")
    .update(await readFile(resolve(root, name)))
    .digest("hex");
  if (hash !== expected[name])
    throw Error(name + " 已修改，请执行 npm run build");
}
const manifest = (await readFile(resolve(output, "public-assets.txt"), "utf8"))
  .trim()
  .split("\n");
const actual = (await files(output))
  .map((p) => relative(output, p))
  .filter((p) => !["public-assets.txt", "source-digests.json"].includes(p));
if (JSON.stringify([...manifest].sort()) !== JSON.stringify(actual.sort()))
  throw Error("静态资源清单不一致");
for (const name of manifest)
  if (!/^[A-Za-z0-9_/-]+\.(html|js|css)$/.test(name) || name.includes(".."))
    throw Error("非法静态资源 " + name);
console.log("源码摘要与 " + manifest.length + " 个公开静态资源一致。");
