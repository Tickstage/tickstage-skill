import assert from "node:assert/strict";
import { test } from "node:test";
import { healingTouch } from "../examples/skills.ts";
import { defineSkill, heal, serialize } from "../src/index.ts";

const skill = { id: "touch", release: [heal(2, "target")] };

test("single targets preserve existing defaults and support explicit ally and enemy selectors", () => {
  assert.deepEqual(JSON.parse(serialize(skill)), skill);
  for (const target of ["self", {}, { range: 16 }, { type: "enemy" }, { type: "ally" },
    { type: "ally", range: 64 }, { type: "enemy", range: 0.5 }] as const) {
    assert.deepEqual(JSON.parse(serialize({ ...skill, target })).target, target);
  }
});

test("healing touch directs the initial and repeated heals to another teammate", () => {
  const result = JSON.parse(serialize(healingTouch));
  assert.deepEqual(result.target, { type: "ally", range: 16 });
  assert.deepEqual(result.release, [
    { heal: { amount: 4, target: "target" } },
    { delay: "1s" },
    { repeat: { count: 2, interval: "1s", effects: [{ heal: { amount: 2, target: "target" } }] } },
  ]);
});

test("runtime validation rejects malformed selectors and out-of-range distances", () => {
  for (const target of ["ally", "enemy", false, null, [], { type: "self" }, { type: "allies" },
    { type: "party" }, { type: null }, { typo: 2 }, { range: "5" }]) {
    // @ts-expect-error verify the checks applied to untyped JavaScript inputs
    assert.throws(() => defineSkill({ ...skill, target }), /skill target/);
  }
  for (const range of [NaN, Infinity, -1, 0, 64.1]) {
    assert.throws(() => serialize({ ...skill, target: { type: "ally", range } }), /target range/);
  }
});

function invalidTypes() {
  // @ts-expect-error allies is a group selector, not a single player
  defineSkill({ ...skill, target: { type: "allies" } });
  // @ts-expect-error ally requires the object form
  defineSkill({ ...skill, target: "ally" });
  // @ts-expect-error the effect recipient is named target
  heal(4, "ally");
}
