import assert from "node:assert/strict";
import { test } from "node:test";
import { summonSwords, attackSwords, recallSwords, lineSwords, blackHole } from "../examples/swords.ts";
import {
  add, command, compare, compilePack, damage, defineFragment, defineSkill, defineStatus, serialize, set, spawn,
  type ObjectSpawn, type VariableKey,
} from "../src/index.ts";

const spec: ObjectSpawn = { group: "swords", count: 12, lifetime: "10s", initial: "hover", verbs: { recall: "return" } };

const motion = { radius: 2.4, height: 1.6, spin: 6, speed: 0.8, range: 32, collision: 0.22, damage: 4, stagger: 2 };
const moving = { ...spec, group: "blades:swords", initial: "orbit", verbs: { attack: "seek", recall: "return", line: "formation" }, motion };

test("twelve swords use a namespaced group with attack, recall and formation commands", () => {
  const files = compilePack({ skills: [summonSwords, attackSwords, recallSwords, lineSwords, blackHole] });
  const skill = (kind: string) => JSON.parse(files["skills/blades~" + kind + "_swords.yml"]);
  assert.deepEqual(skill("summon").release, [
    { set: { key: "var.cast.power", value: "skill.level * 2" } },
    { spawn: { ...moving, motion: { ...motion, speed: 0.88, collision: 0.08,
      formation: { columns: 6, spacing: 1.28, rowHeight: 1.25, height: 1.15, forward: 1, arc: 1, duration: 13 },
      aimTicks: 6, acceleration: 0.14, turn: 24, tip: 0.62 } } }, { add: { key: "var.owner.summons", value: 1 } },
  ]);
  for (const verb of ["attack", "recall", "line"]) {
    assert.deepEqual(skill(verb).release, [{ command: { group: moving.group, verb } }]);
  }
});

test("gravity pulls enemies in a caster-centered zone before the final hit", () => {
  const { zone } = JSON.parse(serialize(blackHole)).release[0];
  assert.equal(zone.at, "caster");
  assert.equal(zone.target, "enemies");
  assert.equal(zone.interval, zone.onPulse[0].pull.duration);
  assert.equal(zone.onPulse[0].pull.distance, 1);
  assert.equal(zone.onExpire[0].damage.amount, 6);
});

test("moving objects validate every required field, state, scalar bound and unit", () => {
  for (const key of Object.keys(motion) as (keyof typeof motion)[]) {
    for (const n of [undefined, NaN, Infinity, -Infinity, "1"]) {
      assert.throws(() => spawn({ ...moving, motion: { ...motion, [key]: n } }), /motion/);
    }
  }
  for (const bad of [
    { radius: 0 }, { radius: 12.1 }, { height: -9 }, { height: 9 }, { speed: 0 }, { speed: 5 },
    { spin: -91 }, { spin: 91 }, { range: 0 }, { range: 49 }, { collision: -1 }, { collision: 1.1 },
    { damage: -1 }, { damage: 10001 }, { stagger: 0.5 }, { stagger: -1 }, { stagger: 21 }, { extra: 1 },
  ]) assert.throws(() => spawn({ ...moving, motion: { ...motion, ...bad } }));
  assert.throws(() => spawn({ ...moving, initial: "seek" }), /orbit/);
  assert.throws(() => spawn({ ...moving, verbs: { move: "orbiting" } }), /state/);
  assert.doesNotThrow(() => spawn({ ...moving, verbs: { a: "orbit", b: "formation", ...moving.verbs },
    motion: { radius: 0.1, height: -8, spin: -90, speed: 0.05, range: 1, collision: 0, damage: 0, stagger: 0 } }));
});

test("detached status damage cannot read runtime variables", () => {
  for (const damage of ["var.cast.x", "2 * var.owner.bonus", "var.object.hits + 1"]) {
    const status = { id: "mark", duration: "5s" } as const;
    assert.throws(() => defineStatus({ ...status, pulse: { interval: "1s", damage } }), /variables/);
    assert.throws(() => defineStatus({ ...status, onFull: { damage: { amount: damage } } }), /variables/);
  }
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
  for (const key of ["var.global.x", "var.object.X", "var.cast.X", "var.owner.", "var.cast." + "a".repeat(33)]) {
    assert.throws(() => set(key as VariableKey, 1), /variable/);
    assert.throws(() => compare(key, "==", 1));
  }
  assert.throws(() => set("var.object.x" as VariableKey, 1));
  assert.throws(() => set("var.cast.x", "var.object.x"));
  assert.throws(() => set("var.cast.x", "param.unbound"));
  assert.throws(() => add("var.cast.x", "1 +"));
});
