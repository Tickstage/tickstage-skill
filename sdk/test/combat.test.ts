import assert from "node:assert/strict";
import { test } from "node:test";
import { damage, defineSkill, projectile, serialize } from "../src/index.ts";

test("keyed shot retains the launcher, collision and presentation options", () => {
  const shot = projectile({ locator: "hand", flightFx: "barrel", carry: true,
    arcHeight: 2.8, speed: 16, range: 32, impactBlocks: true, target: "mob_players",
    onHit: [{ fx: { id: "blast", at: "point" } }] });
  const skill = defineSkill({ id: "keg", cast: { animation: "throw" }, target: "point", release: [shot] });
  assert.deepEqual(JSON.parse(serialize(skill)), skill);
  assert.throws(() => defineSkill({ ...skill, cast: { animation: "throw", duration: "20t" } }));
  assert.throws(() => defineSkill({ ...skill, cast: { animation: "throw", fx: { id: "ring", at: "point", locator: "left" } } }));
  assert.throws(() => defineSkill({ ...skill, target: "aim" }));
  assert.throws(() => projectile({ ...shot.projectile, onHit: [damage(5)] }));
  assert.throws(() => projectile({ ...shot.projectile, pierce: 1 }));
});
