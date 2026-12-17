import assert from "node:assert/strict";
import { test } from "node:test";
import {
  at, damage, defineFragment, defineSkill, endZone, repeat, serialize, serializeFragment, zone,
} from "../src/index.ts";

const key = "storm:field";
const spec = { radius: 4, duration: "6s", interval: "1s", onExpire: [damage(3)] } as const;

test("named zones preserve keys and only explicit expiration uses the structured form", () => {
  const skill = defineSkill({ id: "field", release: [zone({ ...spec, key }), endZone(key)] });
  assert.deepEqual(JSON.parse(serialize(skill)).release, [{ zone: { ...spec, key } }, { endZone: key }]);
  assert.deepEqual(endZone(key, false), { endZone: key });
  const fragment = defineFragment({ id: "detonate", effects: [endZone(key, true)] });
  assert.deepEqual(JSON.parse(serializeFragment(fragment)).effects, [{ endZone: { key, expire: true } }]);
  assert.deepEqual(zone(spec), { zone: spec });
});

test("zone keys use the same identifiers at creation and termination", () => {
  for (const invalid of ["", "bad name", "Bad", "a:b:c", "a".repeat(97)]) {
    assert.throws(() => zone({ ...spec, key: invalid }), /identifier/);
    assert.throws(() => endZone(invalid), /identifier/);
  }
  // @ts-expect-error JavaScript callers must also pass a boolean
  assert.throws(() => endZone(key, "false"), /boolean/);
});

function invalidTypes() {
  // @ts-expect-error timeline cues cannot end a zone
  at("1t", endZone(key));
  // @ts-expect-error repeated effects cannot end a zone
  repeat(2, "1s", [endZone(key, true)]);
  // @ts-expect-error on-hit effects must be immediate
  damage(5, { onDamage: [endZone(key)] });
  // @ts-expect-error zones cannot recursively end other zones on expiration
  zone({ ...spec, onExpire: [endZone(key)] });
}
