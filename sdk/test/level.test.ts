import assert from "node:assert/strict";
import { test } from "node:test";
import { compare, damage, defineSkill, defineStatus, heal, serialize, serializeStatus, when } from "../src/index.ts";

test("skill level is optional and both definition and serialization enforce its integer bounds", () => {
  const skill = { id: "spark", release: [damage("skill.level")] };
  assert.deepEqual(JSON.parse(serialize(defineSkill(skill))), skill);
  for (const maxLevel of [1, 1000]) {
    assert.equal(JSON.parse(serialize(defineSkill({ ...skill, maxLevel }))).maxLevel, maxLevel);
  }
  for (const maxLevel of [0, -1, 1.5, 1001, Infinity, NaN]) {
    assert.throws(() => defineSkill({ ...skill, maxLevel }), /maxLevel/);
    assert.throws(() => serialize({ ...skill, maxLevel }), /maxLevel/);
  }
  // @ts-expect-error maximum levels must be numeric, including for plain JavaScript callers
  assert.throws(() => defineSkill({ ...skill, maxLevel: "3" }), /maxLevel/);
});

test("only the exact skill.level token is valid in arithmetic comparisons", () => {
  const condition = compare("caster.attack * (skill.level - 1)", ">=", "target.armor + skill.level");
  const skill = defineSkill({
    id: "strike", maxLevel: 5,
    release: [when(condition, [damage("skill.level * 2")], [heal("skill.level")])],
  });
  assert.equal(condition, "caster.attack * (skill.level - 1) >= target.armor + skill.level");
  assert.deepEqual(JSON.parse(serialize(skill)), skill);
  for (const invalid of ["skill", "skill.Level", "skill.level2", "skill.level()", "skill.level.x", "skill .level"]) {
    assert.throws(() => compare(invalid, "==", 1));
  }
});

test("periodic and full-stack status damage have no skill level", () => {
  const status = { id: "burn", duration: "2s" } as const;
  assert.throws(() => defineStatus({ ...status, onFull: { damage: "skill.level" } }), /skill\.level/);
  assert.throws(() => serializeStatus({
    ...status, pulse: { interval: "10t", damage: { amount: "2 * skill.level", type: "magic" } },
  }), /skill\.level/);
  assert.doesNotThrow(() => defineStatus({ ...status, onFull: { damage: "caster.level + target.skill_level" } }));
});
