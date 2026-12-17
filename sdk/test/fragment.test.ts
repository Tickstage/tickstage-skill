import assert from "node:assert/strict";
import { test } from "node:test";
import {
  area, at, call, chain, compare, damage, defineFragment, defineSkill, delay, fx, projectile, repeat, serialize,
  serializeFragment, timeline, use, when, zone,
} from "../src/index.ts";

test("shared fragments compose by id and remain distinct from local calls", () => {
  const spark = defineFragment({ id: "storm:spark", effects: [fx("lightning_arc"), damage("skill.level")] });
  const pair = defineFragment({ id: "pair", effects: [use(spark.id), delay("2t"), use(spark.id)] });
  const skill = defineSkill({ id: "storm", fragments: { pair: [damage(3)] }, release: [call("pair"), use("pair")] });
  assert.deepEqual(JSON.parse(serializeFragment(spark)), spark);
  assert.deepEqual(JSON.parse(serializeFragment(pair)), {
    id: "pair", effects: [{ use: "storm:spark" }, { delay: "2t" }, { use: "storm:spark" }],
  });
  assert.deepEqual(JSON.parse(serialize(skill)).release, [{ call: "pair" }, { use: "pair" }]);
});

test("shared references serialize in nested action lists without inline expansion", () => {
  const hit = use("hit");
  const fragment = defineFragment({
    id: "burst",
    effects: [
      timeline(at("2t", hit)),
      repeat(3, "2t", [hit]),
      projectile({ range: 8, speed: 12, onHit: [hit] }),
      zone({ radius: 4, duration: "5s", interval: "1s", onPulse: [hit] }),
      chain({ maxTargets: 3, radius: 4, interval: "1t", effects: [hit] }),
      area({ radius: 2, effects: [hit] }),
      damage(2, { onDamage: [hit] }),
      when(compare("skill.level", ">", 1), [hit]),
    ],
  });
  assert.deepEqual(JSON.parse(serializeFragment(fragment)), fragment);
});

test("definitions and references validate identifiers, lengths and serialization limits", () => {
  for (const id of ["", "bad name", "1abc", "storm::arc", "a".repeat(97)]) {
    assert.throws(() => use(id), /identifier/);
    assert.throws(() => defineFragment({ id, effects: [damage(1)] }), /identifier/);
  }
  const effects = Array.from({ length: 64 }, () => use("hit"));
  assert.equal(defineFragment({ id: "all", effects }).effects.length, 64);
  assert.throws(() => defineFragment({ id: "empty", effects: [] }), /1\.\.64/);
  assert.throws(() => serializeFragment({ id: "big", effects: [...effects, damage(1)] }), /1\.\.64/);
  assert.throws(() => serializeFragment({ id: "invalid", effects: [damage(Infinity)] }), /finite/);
});

function invalidTypes() {
  // @ts-expect-error a shared fragment declares effects instead of a skill release
  defineFragment({ id: "burst", release: [damage(1)] });
  // @ts-expect-error a reference requires a fragment id
  use(1);
}
