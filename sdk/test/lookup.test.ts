import assert from "node:assert/strict";
import { test } from "node:test";
import { balance, compare, damage, defineStatus, serialize, serializeStatus, stacks, when } from "../src/index.ts";

test("stack and resource helpers target the expected actor and preserve namespaces", () => {
  assert.equal(stacks("ember"), "target.stacks(ember)");
  assert.equal(stacks("fire:ember", "caster"), "caster.stacks(fire:ember)");
  assert.equal(balance("mana"), "caster.resource(mana)");
  assert.equal(balance("core:rage", "target"), "target.resource(core:rage)");
  const condition = compare("-(target.stacks(  fire:ember_2.x-y  ) - 3)", "<", balance("mana") + " / 2");
  const skill = { id: "burst", release: [when(condition, [damage("skill.level * " + stacks("ember"))])] };
  assert.equal(condition, "-(target.stacks(  fire:ember_2.x-y  ) - 3) < caster.resource(mana) / 2");
  assert.deepEqual(JSON.parse(serialize(skill)), skill);
  assert.doesNotThrow(() => compare("caster.stacks (\tember\n)", ">", "target.resource( rage )"));
  assert.doesNotThrow(() => compare("caster.stacks", "==", "target.resource"));
});

test("helpers and comparisons reject non-static arguments and unrecognized functions", () => {
  for (const id of ["", " ", "a b", "a::b", "a:b:c", "1a", "'fire'", '"fire"', "a,b", "a + b", "x()", "x".repeat(97)]) {
    assert.throws(() => stacks(id));
    assert.throws(() => balance(id));
    assert.throws(() => compare("target.stacks(" + id + ")", "==", 1));
    assert.throws(() => compare(1, "<", "caster.resource(" + id + ")"));
  }
  for (const invalid of ["caster.stacks(ember", "caster.stacks(ember))", "target.resource((mana))",
    "caster.resource(target.stacks(burn))", "caster.level(mana)", "other.resource(x)", "skill.stacks(x)",
    "stacks(x)", "target.stacks(x).foo", "target.stacks(x) || true"]) {
    assert.throws(() => compare(invalid, ">=", 1));
  }
  assert.throws(() => compare("-".repeat(24) + stacks("ember"), ">", 1), /nesting/);
  // @ts-expect-error origin is not an actor for formula lookups
  assert.throws(() => stacks("ember", "origin"));
  // @ts-expect-error callers must reference the target or caster
  assert.throws(() => balance("mana", "player"));
});

test("status damage rejects both lookups in shorthand and structured amounts", () => {
  const status = { id: "burn", duration: "2s" } as const;
  for (const expression of [stacks("ember"), stacks("ember", "caster"), balance("mana"), balance("rage", "target")]) {
    assert.throws(() => defineStatus({ ...status, onFull: { damage: expression } }), /Status damage/);
    assert.throws(() => serializeStatus({
      ...status, pulse: { interval: "1s", damage: { amount: "2 + " + expression } },
    }), /Status damage/);
  }
  assert.doesNotThrow(() => defineStatus({ ...status, onFull: { damage: "target.stacks + caster.resource" } }));
});
