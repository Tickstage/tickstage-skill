import assert from "node:assert/strict";
import { test } from "node:test";
import { summonSwords, recallSwords } from "../examples/swords.ts";
import {
  add, command, compare, compilePack, damage, defineFragment, defineSkill, serialize, set, spawn,
  type ObjectSpawn, type VariableKey,
} from "../src/index.ts";

const spec: ObjectSpawn = { group: "swords", count: 12, lifetime: "10s", initial: "hover", verbs: { recall: "return" } };

test("twelve swords compile to two portable YAML documents", () => {
  const files = compilePack({ skills: [summonSwords, recallSwords] });
  assert.deepEqual(JSON.parse(files["skills/summon_swords.yml"]).release, [
    { set: { key: "var.cast.power", value: "skill.level * 2" } },
    { spawn: spec }, { add: { key: "var.owner.summons", value: 1 } },
  ]);
  assert.deepEqual(JSON.parse(files["skills/recall_swords.yml"]).release, [
    { command: { group: "swords", verb: "recall" } },
  ]);
});

test("object helpers and raw release actions apply the same limits", () => {
  for (const invalid of [
    { count: 0 }, { count: 1.5 }, { count: 65 }, { group: "bad id" }, { lifetime: "0t" },
    { initial: "" }, { verbs: { "Bad": "ok" } }, { verbs: { recall: "Bad" } }, { extra: 2 },
    { verbs: Object.fromEntries(Array.from({ length: 33 }, (_, i) => ["verb" + i, "hover"])) },
  ]) {
    const bad = { ...spec, ...invalid } as ObjectSpawn;
    assert.throws(() => spawn(bad));
    assert.throws(() => serialize({ id: "bad", release: [{ spawn: bad }] }));
  }
  assert.doesNotThrow(() => spawn({ ...spec, verbs: {}, count: 64 }));
  assert.throws(() => command({ group: "swords", verb: "bad id" }));
});

test("object control must be first after variable writes and cannot nest or repeat", () => {
  const recall = command({ group: "swords", verb: "recall" });
  for (const release of [[damage(1), recall], [spawn(spec), recall], [recall, recall]]) {
    assert.throws(() => defineSkill({ id: "bad", release }), /one spawn or command/);
  }
  for (const action of [spawn(spec), recall, set("var.cast.x", 1), add("var.owner.x", 1)]) {
    assert.throws(() => defineFragment({ id: "bad", effects: [action] }), /top-level/);
  }
});

test("runtime variables are scoped, named and checked as formulas", () => {
  assert.equal(compare("var.cast.power + var.owner.bonus", ">", 0), "var.cast.power + var.owner.bonus > 0");
  assert.deepEqual(add("var.owner.counter", "var.cast.x + 1"), { add: { key: "var.owner.counter", value: "var.cast.x + 1" } });
  for (const key of ["var.global.x", "var.object.x", "var.cast.X", "var.owner.", "var.cast." + "a".repeat(33)]) {
    assert.throws(() => set(key as VariableKey, 1), /variable/);
    assert.throws(() => compare(key, "==", 1));
  }
  assert.throws(() => set("var.cast.x", "param.unbound"));
  assert.throws(() => add("var.cast.x", "1 +"));
});
