import assert from "node:assert/strict";
import { spawnSync } from "node:child_process";
import { mkdtempSync, readFileSync, readdirSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join, win32 } from "node:path";
import { test } from "node:test";
import { fileURLToPath } from "node:url";
import {
  comboStep, compilePack, damage, serialize, serializeBindings, serializeFragment, serializePassives,
  serializeResources, serializeStatus, type SkillPack,
} from "../src/index.ts";

const skill = { id: "strike", release: [damage(1)] } as const;
const mark = { id: "mark", duration: "2s" } as const;
const hit = { id: "hit", effects: [damage(2)] } as const;
const combo = { id: "pair", steps: [comboStep(skill.id), comboStep(skill.id)] } as const;

test("a minimal pack needs a skill, emits no implicit files and cannot be modified", () => {
  assert.throws(() => compilePack({ skills: [] }), /at least one skill/);
  const files = compilePack({ skills: [skill], statuses: [], fragments: [], combos: [], resources: {} });
  assert.deepEqual(files, { "skills/strike.yml": serialize(skill) });
  assert.ok(Object.isFrozen(files));
  assert.throws(() => Object.assign(files, { "bindings.yml": "[]" }), TypeError);
  assert.equal(compilePack({ skills: [skill], bindings: [] })["bindings.yml"], "[]\n");
});

test("all definitions use existing serializers and preserve ordering inside documents", () => {
  const pack = {
    skills: [skill], statuses: [mark], fragments: [hit], combos: [combo],
    resources: { mana: { max: 100 } },
    passives: [{ id: "riposte", trigger: "damaged", skill: "strike" }],
    bindings: [{ trigger: "right_click", material: "STICK", combo: "pair" }],
  } as const satisfies SkillPack;
  assert.deepEqual(compilePack(pack), {
    "skills/strike.yml": serialize(skill),
    "statuses/mark.yml": serializeStatus(mark),
    "fragments/hit.yml": serializeFragment(hit),
    "combos/pair.yml": serialize(combo),
    "resources.yml": serializeResources(pack.resources),
    "passives.yml": serializePassives(pack.passives),
    "bindings.yml": serializeBindings(pack.bindings),
  });
  assert.throws(() => compilePack({ ...pack, resources: { mana: { max: -1 } } }));
  assert.throws(() => compilePack({ ...pack, skills: [{ ...skill, maxLevel: 1001 }] }));
});

test("paths preserve distinct ids across namespaces and Windows device names", () => {
  const ids = ["storm:arc", "storm_arc", "con", "prn", "aux", "nul.a", "com1", "lpt9.dat", "aux:storm", "con.txt:arc"];
  const files = compilePack({ skills: ids.map(id => ({ ...skill, id })) });
  assert.equal(Object.keys(files).length, ids.length);
  assert.equal(JSON.parse(files["skills/storm~arc.yml"]).id, "storm:arc");
  for (const [file, body] of Object.entries(files)) {
    assert.match(file, /^skills\/[a-z0-9_.~-]+\.yml$/);
    assert.equal(win32.isAbsolute(file), false);
    assert.doesNotMatch(win32.basename(file), /^(?:con|prn|aux|nul|com[1-9]|lpt[1-9])\./i);
    assert.ok(ids.includes(JSON.parse(body).id));
  }
});

test("rejects unsafe paths and duplicate ids within each directory", () => {
  for (const id of ["../bad", "x/../bad", "x\\bad", "x:../bad", "/root", "..", "a~b", "a:b:c", "x\n", "a\0b"]) {
    assert.throws(() => compilePack({ skills: [{ ...skill, id }] }), /identifier/);
  }
  for (const repeated of [{ skills: [skill, skill] }, { statuses: [mark, mark] },
    { fragments: [hit, hit] }, { combos: [combo, combo] }]) {
    assert.throws(() => compilePack({ skills: [skill], ...repeated }), /Duplicate id/);
  }
  assert.doesNotThrow(() => compilePack({ skills: [skill], fragments: [{ ...hit, id: skill.id }] }));
});

test("the example requires a new directory and refuses to overwrite a generated pack", t => {
  const base = mkdtempSync(join(tmpdir(), "skill-pack-"));
  t.after(() => rmSync(base, { recursive: true, force: true }));
  const script = fileURLToPath(new URL("../examples/pack.ts", import.meta.url));
  const run = (...args: string[]) => spawnSync(process.execPath, [script, ...args], { cwd: base, encoding: "utf8" });
  assert.notEqual(run().status, 0);
  assert.deepEqual(readdirSync(base), []);
  const destination = join(base, "new pack");
  const created = run(destination);
  assert.equal(created.status, 0, created.stderr);
  assert.deepEqual(readdirSync(destination).sort(), [
    "bindings.yml", "combos", "fragments", "passives.yml", "resources.yml", "skills", "statuses",
  ]);
  const file = join(destination, "resources.yml");
  writeFileSync(file, "keep");
  assert.notEqual(run(destination).status, 0);
  assert.equal(readFileSync(file, "utf8"), "keep");
});

function invalidTypes() {
  // @ts-expect-error at least the skills collection must be supplied
  compilePack({ statuses: [mark] });
  // @ts-expect-error result is read-only
  compilePack({ skills: [skill] })["skills/strike.yml"] = "replace";
}
