import { mkdirSync, writeFileSync } from "node:fs";
import { join } from "node:path";
import { serialize } from "../src/index.ts";
import { chainLightning, frostCircle, galeStep, healingCircle, healingTouch, spreadShot, swordRain, windSlash } from "./skills.ts";

const directory = process.argv[2] ?? "dist/examples";
mkdirSync(directory, { recursive: true });
for (const skill of [chainLightning, swordRain(), healingCircle, healingTouch, spreadShot, windSlash, galeStep, frostCircle]) {
  const file = join(directory, skill.id + ".yml");
  writeFileSync(file, serialize(skill));
  console.log(file);
}
