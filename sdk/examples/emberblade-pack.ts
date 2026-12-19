import {
  area, comboStep, compare, damage, dash, fx, heal, removeStatus, resource, stacks, status, use, when, type SkillPack,
} from "../src/index.ts";

const heat = "emberblade:heat";
const brand = "emberblade:brand";
const mantle = "emberblade:mantle";
const stoke = "emberblade:stoke";
const burst = "emberblade:burst";

export const emberblade = {
  resources: { [heat]: { name: "热量", max: 100, initial: 20, regenPerSecond: 0 } },
  statuses: [
    { id: brand, duration: "6s", maxStacks: 3, refresh: "reset" },
    { id: mantle, duration: "2s", controls: ["reflect_projectiles"], modifiers: [{ attribute: "attack", add: 2 }] },
  ],
  fragments: [
    {
      id: stoke,
      effects: [
        status(brand), resource({ id: heat, add: 10 }),
        when(compare(stacks(brand), "==", 3), [fx("tickstage:guard_ring")]),
      ],
    },
    {
      id: burst,
      effects: [
        fx("lightning_arc"),
        damage("4 + 3 * " + stacks(brand), { type: "magic", lifeSteal: 0.2, onDamage: [removeStatus(brand)] }),
      ],
    },
  ],
  skills: [
    {
      id: "emberblade:kindle", name: "余烬", target: { range: 6 }, cooldown: "6t",
      release: [use(stoke)],
    },
    {
      id: "emberblade:rush", name: "踏火", target: { range: 8 }, cooldown: "2s", recovery: { duration: "6t" },
      release: [dash({ distance: 6, duration: "4t", easing: "easeOut" })],
    },
    {
      id: "emberblade:cleave", name: "回锋", target: "self", cooldown: "12t", recovery: { duration: "8t" },
      release: [area({
        at: "caster", shape: "cylinder", radius: 4, height: 4, limit: 4,
        effects: [damage("2 + caster.attack * 0.5", { onDamage: [use(stoke)] })],
      })],
    },
    {
      id: "emberblade:rupture", name: "裂烬", target: { range: 5 }, cost: { [heat]: 20 },
      cooldown: "24t", recovery: { duration: "8t" }, release: [use(burst)],
    },
    {
      id: "emberblade:guard", name: "焰衣", target: "self", cost: { [heat]: 10 },
      cooldown: "5s", recovery: { duration: "4t" },
      release: [status(mantle), heal(3), fx("tickstage:guard_ring")],
    },
    {
      id: "emberblade:flare", name: "焚天", target: "aim", cost: { [heat]: 30 },
      cooldown: "4s", recovery: { duration: "10t" }, cast: { fx: "tickstage:guard_ring" },
      charge: { min: "6t", max: "24t", maxScale: 2 },
      release: [area({
        at: "caster", shape: "sector", radius: 6, height: 5, angle: 120, limit: 6, effects: [use(burst)],
      })],
    },
  ],
  passives: [{ id: "emberblade:edge", trigger: "melee_hit", skill: "emberblade:kindle" }],
  combos: [{
    id: "emberblade:assault", steps: [comboStep("emberblade:rush", "30t"), comboStep("emberblade:cleave")],
  }],
  bindings: [
    { material: "IRON_SWORD", trigger: "right_click", combo: "emberblade:assault", cancel: true, buffer: "4t" },
    { material: "IRON_SWORD", trigger: "sneak_right_click", skill: "emberblade:rupture", cancel: true, buffer: "3t" },
    { material: "IRON_SWORD", trigger: "swap_hand", skill: "emberblade:guard", cancel: true },
    { material: "BLAZE_ROD", trigger: "right_click", skill: "emberblade:flare", cancel: true },
    { material: "BLAZE_ROD", trigger: "left_click", action: "release", cancel: true },
    { material: "BLAZE_ROD", trigger: "sneak_right_click", action: "interrupt", cancel: true },
  ],
} satisfies SkillPack;
