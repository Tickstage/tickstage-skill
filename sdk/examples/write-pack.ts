import { mkdirSync, writeFileSync } from "node:fs";
import { dirname, join, resolve } from "node:path";
import { compilePack, type SkillPack } from "../src/index.ts";

export function writePack(command: string, pack: SkillPack) {
  const output = process.argv[2];
  if (!output?.trim() || process.argv.length !== 3) throw new Error(`用法 npm run ${command} -- <新目录>`);
  const files = compilePack(pack);
  const root = resolve(output);
  mkdirSync(root);
  const created = new Set([root]);
  for (const [path, text] of Object.entries(files)) {
    const file = join(root, path);
    const directory = dirname(file);
    if (!created.has(directory)) {
      mkdirSync(directory);
      created.add(directory);
    }
    writeFileSync(file, text, { flag: "wx" });
  }
  console.log(root);
}
