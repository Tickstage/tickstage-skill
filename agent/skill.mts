import { damage, defineSkill, type SkillPack } from "./sdk/index.js";

const bolt = defineSkill({
  id: "demo:bolt",
  target: { type: "enemy", range: 12 },
  cooldown: "10t",
  release: [damage(6)],
});

export default {
  skills: [bolt],
  bindings: [{ trigger: "right_click", material: "STICK", skill: bolt.id, cancel: true }],
} satisfies SkillPack;
