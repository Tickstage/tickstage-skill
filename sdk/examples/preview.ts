import { createHash } from "node:crypto";
import { createReadStream } from "node:fs";
import { access, writeFile } from "node:fs/promises";
import { join, resolve } from "node:path";
import { previewHtml } from "../src/preview.ts";
import { emberblade } from "./emberblade-pack.ts";
import { frostLantern, runeCrystal } from "./skills.ts";

const [output, studio, effect = "rune_crystal"] = process.argv.slice(2);
if (!output?.trim() || process.argv.length > 5 || studio?.trim() === "" ||
    (effect !== "rune_crystal" && effect !== "frost_lantern")) {
  throw new Error("用法 npm run example:preview -- <新HTML路径> [Studio导出目录 [rune_crystal|frost_lantern]]");
}

async function studioReplay(directory: string) {
  const effects = join(directory, "effects");
  const resourcePack = join(directory, "resourcepack.zip");
  await access(join(effects, effect + ".fxp.json"));
  // 播放文件的 SHA-1 与传给预览器的同一份 Studio 资源包匹配。
  const hash = createHash("sha1");
  for await (const chunk of createReadStream(resourcePack)) hash.update(chunk);
  const skill = effect === "frost_lantern" ? frostLantern : runeCrystal;
  return previewHtml({ skills: [skill] }, {
    skill: skill.id, effects, resourcePack, packSha1: hash.digest("hex"), ticks: 120,
    distance: 7, targets: 4, caster: { attack: 10 },
  });
}

// 不提供 Studio 导出时，直接预览烬刃连招第二段回锋。
const html = studio ? await studioReplay(studio) : await previewHtml(emberblade, {
  skill: "emberblade:cleave", ticks: 120, distance: 2, targets: 4, caster: { attack: 6 },
});
await writeFile(output, html, { flag: "wx" });
console.log(resolve(output));
