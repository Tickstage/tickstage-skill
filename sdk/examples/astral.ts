import { fx, motionPath, objectGroup } from "../src/index.ts";

// One local orbit copied at eight headings by the engine. The crown opens low,
// climbs to a suspended halo, then spirals back into the next cycle.
const path = motionPath([0, .75, 1.65],
  { ticks: 14, to: [3.8, 1.25, 0], curve: [[1.45, .1, 2.6], [3.8, .4, 2.4]], easing: "easeOut" },
  { ticks: 16, to: [0, 3.2, -2.55], curve: [[3.8, 2.8, -2.1], [1.45, 3.2, -2.55]] },
  { hold: 5 },
  { ticks: 16, to: [-3.2, 1.65, 0], curve: [[-1.7, 3.2, -2.55], [-3.2, 2.85, -1.65]], easing: "easeIn" },
  { ticks: 21, loop: true, curve: [[-3.2, .55, 2.65], [-1.4, .75, 1.65]] },
);

const halo = objectGroup({
  id: "astral:halo", count: 8, lifetime: "12s", maxTargets: 3, retarget: true,
  verbs: { burst: "seek", recall: "return", watch: "guard" },
  motion: { path, speed: 1, collision: .17, range: 28, stagger: 3, aimTicks: 6,
    acceleration: .20, turn: 32, damage: 5 },
  onDamage: [fx("tickstage:guard_ring", "target")],
});

export const astralSkills = [
  halo.summon({ id: "rise", name: "星冠 · 晶簇升华", after: [fx("tickstage:guard_ring", "caster")] }),
  halo.command("burst", { id: "burst", name: "星冠 · 流火迸发" }),
  halo.command("recall", { id: "recall", name: "星冠 · 星潮回溯" }),
  halo.command("watch", { id: "watch", name: "星冠 · 自动警戒" }),
];
