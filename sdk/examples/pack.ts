import { mkdirSync, writeFileSync } from "node:fs";
import { dirname, join, resolve } from "node:path";
import {
  at, comboStep, compare, compilePack, damage, fx, status, timeline, use, when,
} from "../src/index.ts";

const output = process.argv[2];
if (!output?.trim() || process.argv.length !== 3) throw new Error("用法 npm run example:pack -- <新目录>");

const files = compilePack({
  resources: { mana: { max: 100, initial: 100, regenPerSecond: 5 } },
  statuses: [{ id: "storm:mark", duration: "3s", pulse: { interval: "1s", damage: { amount: 1, type: "magic" } } }],
  fragments: [{ id: "storm:impact", effects: [fx("lightning_arc"), damage("2 + caster.attack", "magic")] }],
  skills: [
    {
      id: "storm:spark", name: "引雷", cost: { mana: 5 }, cooldown: "1s", recovery: { duration: "6t" },
      release: [use("storm:impact"), status("storm:mark")],
    },
    {
      id: "storm:burst", name: "雷鸣", cost: { mana: 10 }, cooldown: "2s", marks: { strike: "3t" },
      release: [timeline(at("strike", use("storm:impact"), when(compare("target.health", "<", 10), [damage(3)])))],
    },
  ],
  combos: [{ id: "storm:pair", steps: [comboStep("storm:spark", "1.5s"), comboStep("storm:burst")] }],
  passives: [{ id: "storm:counter", trigger: "damaged", skill: "storm:spark" }],
  bindings: [{ trigger: "right_click", material: "BLAZE_ROD", combo: "storm:pair", cancel: true, buffer: "4t" }],
});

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
