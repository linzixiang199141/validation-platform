import { readdir, readFile, writeFile, mkdir, rm, cp } from "node:fs/promises";
import { resolve, relative } from "node:path";
import { createHash } from "node:crypto";
/** 将 Vite 产物同步为 Maven 资源，并生成精确公开路径及源码摘要。 */
const root = resolve(import.meta.dirname, "..");
const output = resolve(root, "src/main/resources/vue-console-assets");
await rm(output, { recursive: true, force: true });
await mkdir(output, { recursive: true });
await cp(resolve(root, "dist"), output, { recursive: true });
async function files(dir) {
  const result = [];
  for (const item of await readdir(dir, { withFileTypes: true })) {
    const p = resolve(dir, item.name);
    if (item.isDirectory()) result.push(...(await files(p)));
    else result.push(p);
  }
  return result.sort();
}
const assets = (await files(output)).map((p) => relative(output, p));
await writeFile(resolve(output, "public-assets.txt"), assets.join("\n") + "\n");
const sources = [...(await files(resolve(root, "src")))].filter(
  (p) => !p.startsWith(resolve(root, "src/main") + "/"),
);
sources.push(
  ...[
    "package.json",
    "package-lock.json",
    "vite.config.ts",
    "tsconfig.json",
    "index.html",
    "scripts/package-assets.mjs",
  ].map((p) => resolve(root, p)),
);
const hashes = {};
for (const p of sources.sort())
  hashes[relative(root, p)] = createHash("sha256")
    .update(await readFile(p))
    .digest("hex");
await writeFile(
  resolve(output, "source-digests.json"),
  JSON.stringify(hashes, null, 2) + "\n",
);
console.log(
  "已打包 " + assets.length + " 个 Vue 资源；静态清单不公开源码摘要。",
);
