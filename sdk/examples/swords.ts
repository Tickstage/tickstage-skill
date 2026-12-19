import { add, command, damage, defineSkill, pull, set, spawn, zone } from "../src/index.ts";

// Commands affect only the current caster's surviving swords.
const group = "blades:swords";

export const summonSwords = defineSkill({
  id: "blades:summon_swords", name: "十二剑 · 起势", target: "self", cooldown: "10s",
  release: [
    set("var.cast.power", "skill.level * 2"),
    spawn({
      group, count: 12, lifetime: "10s", initial: "orbit",
      verbs: { attack: "seek", recall: "return", line: "formation" },
      motion: {
        radius: 2.4, height: 1.6, spin: 6, speed: 0.88, range: 32, collision: 0.08, damage: 4, stagger: 2,
        formation: { columns: 6, spacing: 1.28, rowHeight: 1.25, height: 1.15, forward: 1, arc: 1, duration: 13 },
        aimTicks: 6, acceleration: 0.14, turn: 24, tip: 0.62,
      },
    }),
    add("var.owner.summons", 1),
  ],
});

export const attackSwords = defineSkill({
  id: "blades:attack_swords", name: "十二剑 · 追击", target: { type: "enemy", range: 32 },
  release: [command({ group, verb: "attack" })],
});

export const recallSwords = defineSkill({
  id: "blades:recall_swords", name: "十二剑 · 归阵", target: "self",
  release: [command({ group, verb: "recall" })],
});

export const lineSwords = defineSkill({
  id: "blades:line_swords", name: "十二剑 · 列阵", target: "self",
  release: [command({ group, verb: "line" })],
});

// Pull moves targets horizontally toward the caster. Keep the zone anchored to the same actor.
export const blackHole = defineSkill({
  id: "blades:black_hole", name: "引力黑洞", target: "self", cooldown: "5s",
  release: [zone({
    key: "blades:gravity", at: "caster", target: "enemies", shape: "cylinder",
    radius: 8, height: 5, limit: 16, sight: true, fx: "tickstage:boundary",
    duration: "3s", interval: "5t",
    onPulse: [pull({ distance: 1, duration: "5t", easing: "easeInOut" })],
    onExpire: [damage(6, "magic")],
  })],
});

// Sentinel objects perform the attack themselves, then return to guard until recalled.
export const sentinels = defineSkill({
  id: "blades:sentinels", name: "浮游炮 · 警戒", target: "self", cooldown: "10s",
  release: [spawn({
    group: "blades:sentinels", count: 3, lifetime: "10s", initial: "guard", verbs: { recall: "return" },
    motion: { radius: 1.8, height: 1.3, spin: 4, speed: 1, range: 16, collision: 0.2, damage: 3, stagger: 0 },
  })],
});

export const disarm = defineSkill({
  id: "blades:disarm", name: "浮游炮 · 解除警戒", target: "self",
  release: [command({ group: "blades:sentinels", verb: "recall" })],
});
