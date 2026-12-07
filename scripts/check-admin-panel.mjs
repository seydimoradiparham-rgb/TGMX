import { readFile } from "node:fs/promises";
import vm from "node:vm";

const html = await readFile(new URL("../apps/admin-panel/index.html", import.meta.url), "utf8");
const blocks = [...html.matchAll(/<script\\b[^>]*>([\\s\\S]*?)<\\/script>/gi)];
if (blocks.length === 0) throw new Error("Admin panel has no script block");
for (const [index, block] of blocks.entries()) new vm.Script(block[1], { filename: `admin-panel-inline-${index + 1}.js` });
console.log(`Validated ${blocks.length} admin panel script block(s).`);
