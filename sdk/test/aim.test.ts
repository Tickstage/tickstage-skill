import assert from "node:assert/strict";
import { test } from "node:test";
import { galeStep, spreadShot, windSlash } from "../examples/skills.ts";
import { at, damage, defineFragment, defineSkill, projectile, repeat, serialize, timeline } from "../src/index.ts";

const shot = { speed: 32, range: 24, onHit: [damage(2)] };

test("spread shot emits three independent projectiles along the caster's aim", () => {
  const result = JSON.parse(serialize(spreadShot));
  assert.equal(result.target, "aim");
  assert.equal(result.id, "spread_shot");
  assert.deepEqual(result.cost, { mana: 12 });
  assert.equal(result.cooldown, "2s");
  assert.deepEqual(result.cast, { duration: "4t" });
  assert.deepEqual(result.release, [-12, 0, 12].map(yaw => ({
    projectile: {
      yaw, speed: 32, range: 24, radius: 0.15,
      onHit: [{ damage: { amount: "3 + caster.attack * 0.5", type: "physical" } }],
    },
  })));
  // @ts-expect-error
  assert.throws(() => defineSkill({ ...spreadShot, target: { type: "aim" } }), /skill target/);
});

test("wind slash needs no entity lock and emits a single caster-centered sector", () => {
  assert.deepEqual(JSON.parse(serialize(windSlash)), {
    id: "wind_slash", name: "风刃斩", target: "aim",
    cooldown: "2s", recovery: { duration: "5t" },
    release: [{ area: {
      shape: "sector", at: "caster", radius: 5, height: 4, angle: 100, limit: 6,
      effects: [{ fx: "lightning_arc" }, { damage: "2 + caster.attack * 1.5" }],
    } }],
  });
});

test("gale step serializes a standalone dash without an entity target", () => {
  assert.deepEqual(JSON.parse(serialize(galeStep)), {
    id: "gale_step", name: "疾风步", target: "aim",
    cooldown: "4s", cost: { mana: 8 }, recovery: { duration: "6t" },
    release: [{ dash: { distance: 5, duration: "4t", easing: "easeOut" } }],
  });
});

test("projectile offsets accept signed fractional degrees and preserve omission", () => {
  assert.deepEqual(projectile(shot), { projectile: shot });
  for (const yaw of [-180, -12.5, 0, 12.5, 180]) {
    for (const pitch of [-90, -0.5, 0, 0.5, 90]) {
      const spec = { ...shot, yaw, pitch };
      assert.deepEqual(projectile(spec), { projectile: spec });
    }
  }
});

test("offset validation also checks literal actions in groups and fragments", () => {
  for (const invalid of [NaN, Infinity, -Infinity, 180.01, -180.01]) {
    assert.throws(() => projectile({ ...shot, yaw: invalid }), /yaw/);
    const raw = { projectile: { ...shot, yaw: invalid } };
    for (const action of [raw, repeat(2, "1t", [raw]), timeline(at("1t", raw))]) {
      assert.throws(() => serialize({ ...spreadShot, release: [action] }), /yaw/);
    }
    assert.throws(() => defineSkill({ ...spreadShot, fragments: { burst: [raw] } }), /yaw/);
    assert.throws(() => defineFragment({ id: "burst", effects: [raw] }), /yaw/);
  }
  for (const invalid of [NaN, Infinity, -Infinity, 90.01, -90.01]) {
    assert.throws(() => projectile({ ...shot, pitch: invalid }), /pitch/);
  }
  // @ts-expect-error
  assert.throws(() => projectile({ ...shot, pitch: "15" }), /pitch/);
  // @ts-expect-error
  assert.throws(() => projectile({ ...shot, yaw: null }), /yaw/);
});

test("projectile sockets survive serialization and reject invalid names", () => {
  assert.equal(projectile({ ...shot, locator: "heart" }).projectile.locator, "heart");
  for (const locator of ["", "bad socket", "a".repeat(97)])
    assert.throws(() => projectile({ ...shot, locator }), /locator/);
});
