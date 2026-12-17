import assert from "node:assert/strict";
import { spawnSync } from "node:child_process";
import { mkdtempSync, readFileSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { test } from "node:test";
import { fileURLToPath } from "node:url";
import {
  comboStep, compilePack, damage, defineBindings, defineSkill, serialize, serializeBindings,
  type InputBinding, type Skill,
} from "../src/index.ts";

const shared = { id: "shared", release: [damage(1)] } as const;
const fire = { ...shared, id: "fire", classes: ["mage", "guild:knight"] } as const;
const ice = { ...shared, id: "ice", classes: ["mage", "archer"] } as const;
const skills = [shared, fire, ice];
const combo = { id: "pair", steps: [comboStep("shared"), comboStep("fire"), comboStep("ice")] };
const key = { trigger: "right_click", material: "IRON_SWORD" } as const;

test("shared skills omit classes, restrictions require unique valid identifiers", () => {
  assert.deepEqual(JSON.parse(serialize(shared)), shared);
  assert.deepEqual(JSON.parse(serialize(fire)), fire);
  for (const classes of [null, undefined, "mage", [], ["mage", "mage"], [1], [""], ["Mage"], ["a:b:c"]]) {
    const invalid = { ...shared, classes } as Skill;
    assert.throws(() => defineSkill(invalid), RangeError);
    assert.throws(() => serialize(invalid), RangeError);
  }
});

test("one shared input and distinct class overrides coexist across binding kinds", () => {
  const bindings = [
    { ...key, skill: "shared" },
    { ...key, class: "mage", combo: "pair" },
    { ...key, class: "guild:knight", skill: "fire" },
    { ...key, class: "archer", action: "interrupt" },
  ] as const;
  assert.deepEqual(JSON.parse(compilePack({ skills, combos: [combo], bindings })["bindings.yml"]), bindings);
  assert.throws(() => defineBindings([...bindings,
    { ...key, material: "iron_sword", class: "mage", skill: "shared" }]), /Duplicate binding/);
  for (const id of ["", "Mage", "guild:", 2, null, undefined]) {
    assert.throws(() => serializeBindings([{ ...key, class: id, skill: "shared" } as InputBinding]), /identifier/);
  }
});

test("explicit bindings require a declared class and access to every restricted step", () => {
  const check = (binding: InputBinding) => compilePack({ skills, combos: [combo], bindings: [binding] });
  assert.doesNotThrow(() => check({ ...key, class: "archer", skill: "shared" }));
  assert.doesNotThrow(() => check({ ...key, skill: "fire" }));
  assert.doesNotThrow(() => check({ ...key, combo: "pair" }));
  assert.throws(() => check({ ...key, class: "unknown", skill: "shared" }), /Unknown binding class/);
  assert.throws(() => check({ ...key, class: "unknown", action: "release" }), /Unknown binding class/);
  assert.throws(() => check({ ...key, class: "archer", skill: "fire" }), /cannot use fire/);
  assert.throws(() => check({ ...key, class: "mage", skill: "missing" }), /Unknown binding target/);
  assert.throws(() => check({ ...key, class: "mage", combo: "missing" }), /Unknown binding target/);
  for (const id of ["archer", "guild:knight"]) {
    assert.throws(() => check({ ...key, class: id, combo: "pair" }), /cannot use pair/);
  }
  const sharedCombo = { id: "shared", steps: [comboStep("shared"), comboStep("shared")] };
  assert.doesNotThrow(() => compilePack({
    skills, combos: [sharedCombo], bindings: [{ ...key, class: "mage", combo: "shared" }],
  }));
});

test("even unbound combos need an intersection across all steps, not just adjacent pairs", () => {
  const last = { ...shared, id: "last", classes: ["guild:knight", "archer"] };
  const steps = [...combo.steps, comboStep("last")];
  assert.throws(() => compilePack({
    skills: [...skills, last], combos: [{ ...combo, steps }],
  }), /No common class for combo pair/);
  assert.throws(() => compilePack({ skills: [shared], combos: [combo] }), /Unknown combo step skill fire/);
});

test("classes example routes the same sword to two independent kits and passives", t => {
  const base = mkdtempSync(join(tmpdir(), "class-pack-"));
  t.after(() => rmSync(base, { recursive: true, force: true }));
  const root = join(base, "classes");
  const script = fileURLToPath(new URL("../examples/classes.ts", import.meta.url));
  const run = spawnSync(process.execPath, [script, root], { encoding: "utf8" });
  assert.equal(run.status, 0, run.stderr);
  const read = (file: string) => JSON.parse(readFileSync(join(root, file + ".yml"), "utf8"));
  const inputs: InputBinding[] = read("bindings");
  const sword = inputs.filter(b => b.material === key.material && b.trigger === key.trigger);
  assert.deepEqual(sword.map(b => [b.class, b.skill ?? b.combo]), [
    ["emberblade", "emberblade:assault"], ["frostward", "frostward:circle"],
  ]);
  assert.equal(read("skills/frostward~circle").release[0].zone.fx, "tickstage:boundary");
  assert.deepEqual(read("skills/frostward~shatter").release[0].endZone, { key: "frostward:circle", expire: true });
  const passives = read("passives");
  assert.equal(passives.length, 2);
  for (const passive of passives) {
    const skill = read("skills/" + passive.skill.replace(":", "~"));
    assert.deepEqual(skill.classes, [passive.id.split(":")[0]]);
  }
});
