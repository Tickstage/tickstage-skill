import assert from "node:assert/strict";
import { test } from "node:test";
import { comboStep, compilePack, damage, defineBindings, defineSkill } from "../src/index.ts";

const skill = { id: "fire", release: [damage(1)] };
const input = { trigger: "right_click", material: "IRON_SWORD" } as const;

test("unknown skill and binding fields fail even for untyped input", () => {
  const invalidSkill = { ...skill, classes: ["mage"] };
  const invalidBinding = { ...input, skill: skill.id, class: "mage" };
  assert.throws(() => defineSkill(invalidSkill), /Unknown skill field classes/);
  assert.throws(() => defineBindings([invalidBinding]), /Unknown binding field class/);
});

test("pack references resolve against the correct registry", () => {
  const skills = [skill];
  const combos = [{ id: "pair", steps: [comboStep("fire"), comboStep("other")] }];
  assert.throws(() => compilePack({ skills, combos }), /Unknown combo step skill other/);
  assert.throws(() => compilePack({ skills, bindings: [{ ...input, combo: "fire" }] }), /Unknown binding target fire/);
  assert.throws(() => compilePack({ skills, bindings: [{ ...input, skill: "other" }] }), /Unknown binding target other/);
});

test("binding uniqueness ignores item casing", () => {
  assert.throws(() => defineBindings([
    { ...input, skill: skill.id }, { ...input, material: "iron_sword", action: "release" },
  ]), /Duplicate binding/);
});
