// 将一次 Studio 导出的符晶、霜灯打成配套的 Paper 示例和独立回放。
import { createHash } from "node:crypto";
import { lstat, mkdir, mkdtemp, readFile, rm, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { dirname, join, resolve } from "node:path";
import { compilePack, type SkillPack } from "../src/index.ts";
import { previewHtml } from "../src/preview.ts";
import { prismCombo, prismInputs, prismSteps } from "./studio-blades.ts";
import { frostLantern, runeCrystal } from "./skills.ts";

const [output, studio] = process.argv.slice(2);
if (!output?.trim() || !studio?.trim() || process.argv.length !== 4)
  throw new Error("用法 npm run example:studio -- <新目录> <Studio导出目录>");

const root = resolve(output);
const pack: SkillPack = {
  skills: [runeCrystal, frostLantern, ...prismSteps],
  combos: [prismCombo],
  bindings: [
    { trigger: "right_click", material: "IRON_SWORD", combo: prismCombo.id, cancel: true },
    { trigger: "right_click", material: "AMETHYST_SHARD", skill: runeCrystal.id, cancel: true },
    { trigger: "sneak_right_click", material: "AMETHYST_SHARD", skill: frostLantern.id, cancel: true },
  ],
  passives: [],
};

const directory = resolve(studio);
async function asset(file: string, maxMiB: number) {
  const path = join(directory, file);
  const info = await lstat(path);
  if (!info.isFile() || info.size > maxMiB * 1024 * 1024) throw new Error("导出文件无效或过大 " + file);
  return readFile(path);
}

// Pin the exact bytes used for all previews and the final pack before creating any output.
const archive = await asset("resourcepack.zip", 32);
const sha1 = createHash("sha1").update(archive).digest("hex");
const template = await readFile(new URL("./studio-config.yml", import.meta.url), "utf8").catch(error => {
  if (error.code !== "ENOENT") throw error;
  return readFile(new URL("../../paper/src/main/resources/config.yml", import.meta.url), "utf8");
});
const config = template.replace(/^  sha1: ""$/m, '  sha1: "' + sha1 + '"');
if (template === config) throw new Error("未找到默认资源包校验项");
const files = new Map<string, string | Buffer>(Object.entries(compilePack(pack)));
files.set("config.yml", config);
const previews = new Map<string, string>();
const staging = await mkdtemp(join(tmpdir(), "tickstage-studio-"));
try {
  const resourcePack = join(staging, "resourcepack.zip");
  await writeFile(resourcePack, archive);
  const effects = join(staging, "effects");
  await mkdir(effects);
  const pairs = [["rune_crystal", runeCrystal], ["frost_lantern", frostLantern]] as const;
  for (const [id] of pairs) {
    const path = "effects/" + id + ".fxp.json";
    const data = await asset(path, 16);
    await writeFile(join(staging, path), data);
    files.set(path, data);
  }
  for (const [id, skill] of pairs) {
    const html = await previewHtml(pack, {
      skill: skill.id, effects, resourcePack, packSha1: sha1, distance: 7, targets: 4, caster: { attack: 10 },
    });
    previews.set(id + ".html", html);
  }
  previews.set("prism_sequence.html", await previewHtml(pack, {
    combo: prismCombo.id, press: prismInputs, effects, resourcePack, packSha1: sha1,
    distance: 9, targets: 1, ticks: 170,
  }));
} finally {
  await rm(staging, { recursive: true, force: true });
}

await mkdir(root);
const plugin = join(root, "plugins", "TickstageSkill");
for (const [path, content] of files) {
  const file = join(plugin, path);
  await mkdir(dirname(file), { recursive: true });
  await writeFile(file, content, { flag: "wx" });
}
await writeFile(join(root, "resourcepack.zip"), archive, { flag: "wx" });
await mkdir(join(root, "preview"));
for (const [name, content] of previews) await writeFile(join(root, "preview", name), content, { flag: "wx" });
console.log(root);
