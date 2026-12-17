import { createHash } from "node:crypto";
import { createReadStream } from "node:fs";
import { access, writeFile } from "node:fs/promises";
import { join, resolve } from "node:path";
import { previewHtml } from "../src/preview.ts";
import { emberblade } from "./emberblade-pack.ts";
import { runeCrystal } from "./skills.ts";

const [output, studio] = process.argv.slice(2);
if (!output?.trim() || process.argv.length > 4 || studio?.trim() === "") {
  throw new Error("用法 npm run example:preview -- <新HTML路径> [Studio导出的目录]");
}

async function crystalReplay(directory: string) {
  const effects = join(directory, "effects");
  await access(join(effects, "rune_crystal.fxp.json"));
  // 校验播放文件与本次 Studio 导出的资源包是否配套。
  const hash = createHash("sha1");
  for await (const chunk of createReadStream(join(directory, "resourcepack.zip"))) hash.update(chunk);
  return previewHtml({ skills: [runeCrystal] }, {
    skill: runeCrystal.id, effects, packSha1: hash.digest("hex"), ticks: 120,
    distance: 7, targets: 4, caster: { attack: 10 },
  });
}

// 不提供 Studio 导出时，直接预览烬刃连招第二段回锋。
const html = studio ? await crystalReplay(studio) : await previewHtml(emberblade, {
  skill: "emberblade:cleave", ticks: 120, distance: 2, targets: 4, caster: { attack: 6 },
});
await writeFile(output, html, { flag: "wx" });
console.log(resolve(output));
