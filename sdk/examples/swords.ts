import { add, command, defineSkill, set, spawn } from "../src/index.ts";

// A later cast commands the same owner's surviving objects, without keeping the first cast busy.
export const summonSwords = defineSkill({
  id: "summon_swords", target: "self",
  release: [
    set("var.cast.power", "skill.level * 2"),
    spawn({ group: "swords", count: 12, lifetime: "10s", initial: "hover", verbs: { recall: "return" } }),
    add("var.owner.summons", 1),
  ],
});

export const recallSwords = defineSkill({
  id: "recall_swords", target: "self",
  release: [command({ group: "swords", verb: "recall" })],
});
