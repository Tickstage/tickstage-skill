import { at, comboStep, defineCombo, fx, objectGroup, timeline } from "../src/index.ts";

const blades = objectGroup({
  id: "prism:blades", count: 5, lifetime: "8s",
  motion: { radius: 2.1, height: 1.4, speed: 0.55, stagger: 9, range: 18, damage: 5 },
  verbs: { strike: "seek", gather: "return" },
});
const summon = blades.summon({
  id: "summon", name: "霜晶剑阵 · 起势", cast: { duration: "4t" },
  after: [timeline(at("0t", fx("frost_lantern", "caster")))],
});
const strike = blades.command("strike", {
  id: "strike", name: "霜晶剑阵 · 追击",
  after: [timeline(at("2t", fx("rune_crystal", "target")))],
});
const gather = blades.command("gather", {
  id: "gather", name: "霜晶剑阵 · 收势",
  after: [timeline(at("0t", fx("frost_lantern", "caster")))],
});
export const prismSteps = [summon, strike, gather];
export const prismCombo = defineCombo({
  id: "prism:sequence", steps: prismSteps.map(step => comboStep(step.id, "50t")),
});
export const prismInputs = [24, 58] as const;
