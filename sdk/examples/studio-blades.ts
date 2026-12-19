import { comboStep, defineCombo, objectGroup } from "../src/index.ts";

// Each input creates an independent cast. A cue starts FXP playback at the specified anchor.
// No effect is attached directly to a sword, and a cue does not guarantee a projectile hit.
const blades = objectGroup({
  id: "prism:blades", count: 5, lifetime: "8s",
  motion: { radius: 2.1, height: 1.4, speed: 0.55, stagger: 9, range: 18, damage: 5 },
  verbs: { strike: "seek", gather: "return" },
});
const summon = blades.summon({
  id: "summon", name: "霜晶剑阵 · 起势", cast: { duration: "4t" },
  studio: [{ tick: 0, effect: "frost_lantern", anchor: "caster" }],
});
const strike = blades.command("strike", {
  id: "strike", name: "霜晶剑阵 · 追击",
  studio: [{ tick: 2, effect: "rune_crystal", anchor: "target" }],
});
const gather = blades.command("gather", {
  id: "gather", name: "霜晶剑阵 · 收势",
  studio: [{ tick: 0, effect: "frost_lantern", anchor: "caster" }],
});
export const prismSteps = [summon, strike, gather];
export const prismCombo = defineCombo({
  id: "prism:sequence", steps: prismSteps.map(step => comboStep(step.id, "50t")),
});
export const prismInputs = [24, 58] as const;
