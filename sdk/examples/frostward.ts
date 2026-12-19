import { damage, endZone, fx, heal, status, zone, type Skill } from "../src/index.ts";
import { writePack } from "./write-pack.ts";

// 铁剑右键开阵，潜行右键引爆，换手键格挡。受伤触发霜愈需 tickstage.skill.passive.frostward:resolve。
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

writePack("example:frostward", {
  skills: frostward,
  statuses: [
    { id: bind, duration: "10t", controls: ["root"] },
    { id: shield, duration: "2s", controls: ["block_projectiles"] },
  ],
  bindings: [
    { material: "IRON_SWORD", trigger: "right_click", skill: circle, cancel: true },
    { material: "IRON_SWORD", trigger: "sneak_right_click", skill: "frostward:shatter", cancel: true },
    { material: "IRON_SWORD", trigger: "swap_hand", skill: "frostward:guard", cancel: true },
  ],
  passives: [
    { id: "frostward:resolve", trigger: "damaged", skill: "frostward:mend" },
  ],
});
