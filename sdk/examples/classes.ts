import { damage, endZone, fx, heal, status, zone, type Skill } from "../src/index.ts";
import { emberblade } from "./emberblade-pack.ts";
import { writePack } from "./write-pack.ts";

// 同一把铁剑。烬刃右键突进再横斩，霜卫右键开阵，潜行右键引爆，换手键格挡。
// 两个被动分别需要 tickstage.skill.passive.emberblade:edge 和 tickstage.skill.passive.frostward:resolve。
const circle = "frostward:circle";
const bind = "frostward:bind";
const shield = "frostward:shield";
const frostward: Skill[] = [
  {
    id: circle, name: "凝霜阵", target: "self", cooldown: "6s",
    release: [zone({
      key: circle, at: "caster", shape: "cylinder", radius: 5, height: 4, limit: 8,
      duration: "4s", interval: "1s", fx: "tickstage:boundary",
      onEnter: [status(bind)], onPulse: [status(bind)],
      onExpire: [fx("tickstage:guard_ring"), damage(8, "magic")],
    })],
  },
  {
    id: "frostward:shatter", name: "碎霜", target: "self",
    release: [endZone(circle, true)],
  },
  {
    id: "frostward:guard", name: "冰壁", target: "self", cooldown: "5s",
    release: [status(shield), fx("tickstage:guard_ring")],
  },
  {
    id: "frostward:mend", name: "霜愈", target: "self", cooldown: "3s",
    release: [heal(2), fx("tickstage:guard_ring")],
  },
];

writePack("example:classes", {
  ...emberblade,
  skills: [
    ...emberblade.skills.map(skill => ({ ...skill, classes: ["emberblade"] })),
    ...frostward.map(skill => ({ ...skill, classes: ["frostward"] })),
  ],
  statuses: [
    ...emberblade.statuses,
    { id: bind, duration: "10t", controls: ["root"] },
    { id: shield, duration: "2s", controls: ["block_projectiles"] },
  ],
  bindings: [
    ...emberblade.bindings.map(binding => ({ ...binding, class: "emberblade" })),
    { class: "frostward", material: "IRON_SWORD", trigger: "right_click", skill: circle, cancel: true },
    { class: "frostward", material: "IRON_SWORD", trigger: "sneak_right_click", skill: "frostward:shatter", cancel: true },
    { class: "frostward", material: "IRON_SWORD", trigger: "swap_hand", skill: "frostward:guard", cancel: true },
  ],
  passives: [
    ...emberblade.passives,
    { id: "frostward:resolve", trigger: "damaged", skill: "frostward:mend" },
  ],
});
