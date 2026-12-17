import {
  and, area, at, chain, compare, damage, dash, defineSkill, delay, fx, heal, knockback, projectile, repeat,
  sequence, status, timeline, when, zone,
} from "../src/index.ts";
import type { Skill } from "../src/index.ts";

export const chainLightning = defineSkill({
  id: "chain_lightning",
  name: "连锁闪电",
  target: { range: 20 },
  cooldown: "4s",
  cast: { duration: "6t", interruptible: true },
  release: [
    chain({
      maxTargets: 4, radius: 6, interval: "3t",
      effects: [fx("lightning_arc"), damage("5 + caster.attack * 0.5", "magic")],
    }),
  ],
});

export function swordRain(waves = 3): Skill {
  if (!Number.isInteger(waves) || waves < 1 || waves > 8) throw new RangeError("Expected 1..8 waves");
  const heavy = and(compare("caster.attack", ">", 3), compare("target.health", "<=", 12));
  const volleys = Array.from({ length: waves }, (_, i) =>
    repeat(3, "2t", [
      projectile({
        speed: 24 + 4 * i, range: 32, lifetime: "2s", turnRate: 6, radius: 0.2,
        onHit: [when(heavy, [damage(3 + i)], [damage(1 + i)])],
      }),
    ]),
  );
  return defineSkill({
    id: "sword_rain", name: "剑雨", target: { range: 24 }, cooldown: "6s",
    cost: { mana: 20 }, marks: { hit: "5t" },
    release: sequence(
      timeline(at("hit", area({ radius: 3, limit: 5, effects: [damage("caster.attack * 0.5")] }))),
      volleys,
    ),
  });
}

export const healingCircle = defineSkill({
  id: "healing_circle", name: "回春阵", target: "self", cooldown: "8s",
  release: [
    area({ at: "caster", target: "allies", radius: 5, effects: [heal(4, "target")] }),
    zone({
      at: "caster", target: "party", radius: 5, duration: "4s", interval: "1s",
      onEnter: [fx("tickstage:guard_ring", "target")],
      onPulse: [when(compare("target.health", "<", "target.max_health"), [heal(2, "target")])],
    }),
  ],
});

/** Aim at another teammate. Each heal explicitly targets that player. */
export const healingTouch = defineSkill({
  id: "healing_touch", name: "愈合之触", target: { type: "ally", range: 16 },
  cost: { mana: 10 }, cooldown: "5s", cast: { duration: "10t" },
  release: [heal(4, "target"), delay("1s"), repeat(2, "1s", [heal(2, "target")])],
});

export const spreadShot = defineSkill({
  id: "spread_shot", name: "散射箭", target: "aim",
  cost: { mana: 12 }, cooldown: "2s", cast: { duration: "4t" },
  release: [-12, 0, 12].map(yaw => projectile({
    yaw, speed: 32, range: 24, radius: 0.15,
    onHit: [damage("3 + caster.attack * 0.5", "physical")],
  })),
});

/** Sweep from the caster along the current view without locking on to an entity. */
export const windSlash = defineSkill({
  id: "wind_slash", name: "风刃斩", target: "aim",
  cooldown: "2s", recovery: { duration: "5t" },
  release: [
    area({
      shape: "sector", at: "caster", radius: 5, height: 4, angle: 100, limit: 6,
      effects: [fx("lightning_arc"), damage("2 + caster.attack * 1.5")],
    }),
  ],
});

export const galeStep = defineSkill({
  id: "gale_step", name: "疾风步", target: "aim",
  cooldown: "4s", cost: { mana: 8 }, recovery: { duration: "6t" },
  release: [dash({ distance: 5, duration: "4t", easing: "easeOut" })],
});

/** Preview the selected point during cast, then bind enemies entering the field. */
export const frostCircle = defineSkill({
  id: "frost_circle", name: "霜冻法阵", target: { type: "point", range: 16 },
  cast: { duration: "6t", fx: { id: "tickstage:guard_ring", at: "point" } },
  cooldown: "6s", cost: { mana: 15 },
  release: [
    fx("lightning_arc", "point"),
    zone({
      key: "frost_circle", at: "point", fx: "tickstage:boundary", shape: "cylinder", radius: 3, height: 4, limit: 8,
      duration: "3s", interval: "1s",
      onEnter: [status("frost_bind")],
      onPulse: [damage("2 + caster.attack * 0.5", "magic")],
    }),
  ],
});

// 符晶破阵。突进接近主目标，让 Studio 的符晶随目标持续五秒，最后一击震退周围敌人。
export const runeCrystal = defineSkill({
  id: "rune_crystal_strike", name: "符晶破阵", target: { range: 16 }, cooldown: "8s",
  cast: { duration: "10t", fx: "tickstage:guard_ring" },
  release: [
    dash({ distance: 5, duration: "6t", easing: "easeOut" }),
    zone({
      // 五次脉冲在第 90 刻结束，为第 100 刻的引爆留出原版受伤间隔。
      shape: "cylinder", radius: 4, height: 4, at: "target", duration: "5s", interval: "18t",
      fx: "rune_crystal", onEnter: [fx("lightning_arc"), damage(3, "magic")],
      onPulse: [damage("2 + caster.attack * 0.4", "magic")],
      onExpire: [damage(8, "magic"), knockback({ distance: 3, duration: "6t", easing: "easeOut" })],
    }),
  ],
});

// 提灯照雪。定点放下霜灯，四秒内每秒汲取周围敌人的生命，灯灭时击退留在阵内的敌人。
export const frostLantern = defineSkill({
  id: "frost_lantern_ward", name: "提灯照雪", target: { type: "point", range: 16 }, cooldown: "7s",
  cast: { duration: "8t", fx: { id: "tickstage:guard_ring", at: "point" } },
  release: [
    zone({
      at: "point", shape: "cylinder", radius: 3, height: 4, limit: 6,
      fx: "frost_lantern", duration: "84t", interval: "1s",
      onEnter: [damage(3, "magic")],
      onPulse: [damage(4, { type: "magic", lifeSteal: 0.25 })],
      onExpire: [knockback({ distance: 2, duration: "6t", easing: "easeOut" })],
    }),
  ],
});
