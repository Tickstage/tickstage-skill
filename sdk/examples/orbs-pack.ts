import { objectGroup, set } from "../src/index.ts";
import { writePack } from "./write-pack.ts";

const orbs = objectGroup({
  id: "demo:orbs", count: 4, lifetime: "8s", motion: { speed: 1, range: 18 },
  verbs: { attack: "seek", recall: "return", arm: "guard" },
});
const summon = orbs.summon({ id: "summon", before: [set("var.cast.rank", "skill.level")] });
const attack = orbs.command("attack", { id: "attack" });
const recall = orbs.command("recall", { id: "recall" });
const guard = orbs.command("arm", { id: "guard" });
writePack("example:orbs", {
  skills: [summon, attack, recall, guard],
  bindings: [
    { trigger: "right_click", material: "BLAZE_ROD", skill: summon.id, cancel: true },
    { trigger: "left_click", material: "BLAZE_ROD", skill: attack.id, cancel: true },
    { trigger: "sneak_right_click", material: "BLAZE_ROD", skill: recall.id, cancel: true },
    { trigger: "sneak_left_click", material: "BLAZE_ROD", skill: guard.id, cancel: true },
  ],
});
