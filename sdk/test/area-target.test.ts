import assert from "node:assert/strict";
import { test } from "node:test";
import { healingCircle } from "../examples/skills.ts";
import { area, heal, serialize, zone } from "../src/index.ts";

const pulse = { radius: 4, duration: "4s", interval: "1s", onPulse: [heal(2, "target")] } as const;
const instant = { radius: 4, effects: [heal(3, "target")] } as const;

test("area and zone targeting is independent of the search center and preserves old defaults", () => {
  assert.deepEqual(area(instant), { area: instant });
  assert.deepEqual(zone(pulse), { zone: pulse });
  for (const at of ["caster", "target"] as const) {
    for (const target of ["enemies", "allies", "party"] as const) {
      assert.deepEqual(area({ ...instant, at, target }), { area: { ...instant, at, target } });
      assert.deepEqual(zone({ ...pulse, at, target }), { zone: { ...pulse, at, target } });
    }
  }
});

test("healing circle targets allies first and explicitly heals each party member on pulse", () => {
  assert.deepEqual(heal(4), { heal: 4 });
  const [burst, field] = JSON.parse(serialize(healingCircle)).release;
  assert.equal(burst.area.at, "caster");
  assert.equal(burst.area.target, "allies");
  assert.deepEqual(burst.area.effects, [{ heal: { amount: 4, target: "target" } }]);
  assert.equal(field.zone.target, "party");
  assert.deepEqual(field.zone.onPulse[0].then, [{ heal: { amount: 2, target: "target" } }]);
});

test("rejects unknown recipients and prevents swapping at with target", () => {
  // @ts-expect-error caster is a center, not a group
  assert.throws(() => area({ ...instant, target: "caster" }), /area target/);
  // @ts-expect-error target is a center, not a group
  assert.throws(() => zone({ ...pulse, target: "target" }), /area target/);
  // @ts-expect-error group names are lowercase
  assert.throws(() => area({ ...instant, target: "ALLIES" }), /area target/);
});

function invalidTypes() {
  // @ts-expect-error at requires an actor
  area({ ...instant, at: "party" });
  // @ts-expect-error a group cannot anchor a zone
  zone({ ...pulse, at: "allies" });
  // @ts-expect-error heal applies to a single actor
  heal(5, "party");
}
