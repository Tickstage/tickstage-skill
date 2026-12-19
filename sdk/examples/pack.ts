import { writePack } from "./write-pack.ts";
import {
  at, comboStep, compare, damage, defineFragment, fx, status, timeline, use, when,
} from "../src/index.ts";

const impact = defineFragment({
  id: "storm:impact", params: { base: 2 },
  effects: [fx("lightning_arc"), damage("param.base + caster.attack", "magic")],
});

writePack("example:pack", {
  resources: { "storm:mana": { max: 100, initial: 100, regenPerSecond: 5 } },
  statuses: [{ id: "storm:mark", duration: "3s", pulse: { interval: "1s", damage: { amount: 1, type: "magic" } } }],
  fragments: [impact],
  skills: [
    {
      id: "storm:spark", name: "引雷", cost: { "storm:mana": 5 }, cooldown: "1s", recovery: { duration: "6t" },
      release: [use(impact), status("storm:mark")],
    },
    {
      id: "storm:burst", name: "雷鸣", cost: { "storm:mana": 10 }, cooldown: "2s", marks: { strike: "3t" },
      release: [timeline(at("strike", use(impact, { base: "3 * skill.level" }), when(compare("target.health", "<", 10), [damage(3)])))],
    },
  ],
  combos: [{ id: "storm:pair", steps: [comboStep("storm:spark", "1.5s"), comboStep("storm:burst")] }],
  passives: [{ id: "storm:counter", trigger: "damaged", skill: "storm:spark" }],
  bindings: [{ trigger: "right_click", material: "BLAZE_ROD", combo: "storm:pair", cancel: true, buffer: "4t" }],
});
