import assert from "node:assert/strict";
import { test } from "node:test";
import {
  add, command, compilePack, mechanismCatalog, objectGroup, serialize, set, spawn,
  type ObjectSpawn,
} from "../src/index.ts";
import { summonSwords } from "../examples/swords.ts";

const formation = { columns: 6, spacing: 1.28, rowHeight: 1.25, height: 1.15, forward: 1, arc: 1, duration: 13 };

const group = objectGroup({
  id: "demo:orbs", verbs: { launch: "seek", arm: "guard", back: "return" },
  motion: { speed: 1, range: 11 }, count: 4, lifetime: "8s",
});

test("objectGroup binds one stable namespace, infers target and protects activation order", () => {
  const summon = group.summon({ id: "summon", before: [set("var.cast.x", 1)], after: [add("var.owner.n", 1)] });
  const launch = group.command("launch", { id: "fire" });
  const arm = group.command("arm", { id: "watch" });
  const back = group.command("back", { id: "return" });
  const pack = compilePack({ skills: [summon, launch, arm, back] });
  assert.equal(Object.keys(pack).length, 4);
  const file = JSON.parse(pack["skills/demo~summon.yml"]);
  assert.equal(file.cooldown, "8s");
  assert.equal(file.release[1].spawn.motion.speed, 1);
  assert.equal(file.release[1].spawn.motion.collision, 0.2);
  assert.equal(file.release[1].spawn.group, "demo:orbs");
  assert.deepEqual(file.release.map(Object.keys), [["set"], ["spawn"], ["add"]]);
  assert.deepEqual(launch.target, { type: "enemy", range: 11 });
  assert.deepEqual(launch.release, [{ command: { group: group.group, verb: "launch" } }]);
  assert.equal(arm.target, "self");
  assert.equal(back.target, "self");
  assert.equal(group.summon({ id: "reuse", cooldown: "3t" }).cooldown, "3t");
  assert.equal(summonSwords.cooldown, "10s");
});

test("commands and order are checked by TypeScript and at runtime", () => {
  // @ts-expect-error unknown verb is not in this group's command set
  assert.throws(() => group.command("fire", { id: "bad" }), /Unknown group command/);
  // @ts-expect-error no command before a spawn
  assert.throws(() => group.summon({ id: "bad", before: [command({ group: group.group, verb: "arm" })] }), /Only set/);
  // @ts-expect-error two commands cannot be combined
  assert.throws(() => group.command("arm", { id: "bad", after: [command({ group: group.group, verb: "back" })] }), /Only one/);
  // @ts-expect-error groups require a namespace
  assert.throws(() => objectGroup({ id: "orbs", verbs: {} }), /namespace/);
  // @ts-expect-error untyped data must not silently turn a missing mapping into an empty one
  assert.throws(() => objectGroup({ id: "demo:orbs" }), /mapping/);
  // @ts-expect-error unknown option typo must not silently use defaults
  assert.throws(() => objectGroup({ id: "demo:orbs", verbs: {}, counnt: 3 }), /Unknown field/);
  assert.throws(() => group.summon({ id: "different:skill" }), /unqualified/);
  assert.throws(() => objectGroup({ id: "demo:orbs", verbs: {}, motion: { speed: 0 } }), /speed/);
  assert.throws(() => objectGroup({ id: "demo:orbs", verbs: {}, count: 65 }), /count/);
});

test("group captures options, including guard mode and command mapping", () => {
  const verbs: { fire: "seek" | "formation" } = { fire: "seek" };
  const motion = { range: 16, formation: { ...formation }, turn: 24, acceleration: 0.14, aimTicks: 6, tip: 0.62 };
  const stable = objectGroup({ id: "kit:probes", initial: "guard", verbs, motion });
  verbs.fire = "formation";
  motion.range = 2;
  motion.formation.columns = 1;
  assert.deepEqual(stable.command("fire", { id: "shoot" }).target, { type: "enemy", range: 16 });
  const skill = JSON.parse(serialize(stable.summon({ id: "guard" })));
  assert.deepEqual(skill.release[0].spawn.motion.formation, formation);
  assert.equal(skill.release[0].spawn.motion.tip, 0.62);
  assert.equal(skill.release[0].spawn.initial, "guard");
  assert.equal(skill.release[0].spawn.verbs.fire, "seek");
});

test("formation is optional but must be complete and controls reject invalid inputs", () => {
  const options = { id: "kit:probes", verbs: {} } as const;
  for (const key of Object.keys(formation)) {
    const incomplete = Object.fromEntries(Object.entries(formation).filter(([name]) => name !== key));
    // @ts-expect-error partial layout from untyped input
    assert.throws(() => objectGroup({ ...options, motion: { formation: incomplete } }), new RegExp(key));
  }
  for (const motion of [{ formation: { ...formation, columns: 1.2 } }, { formation: { ...formation, duration: 2.5 } },
    { aimTicks: 0.5 }, { acceleration: NaN }, { turn: Infinity }, { tip: -Infinity }])
    assert.throws(() => objectGroup({ ...options, motion }), /motion[.]/);
  // @ts-expect-error unknown layout fields are not silently ignored
  assert.throws(() => objectGroup({ ...options, motion: { formation: { ...formation, depth: 2 } } }), /Unknown field/);
});

test("catalog data round trips as JSON and every example is valid SDK input", () => {
  assert.deepEqual(JSON.parse(JSON.stringify(mechanismCatalog)), mechanismCatalog);
  for (const [key, action] of Object.entries(mechanismCatalog.actions)) {
    assert.ok(Object.hasOwn(action.example, key), key);
    assert.ok(Object.keys(action.fields).length, key);
    assert.ok(action.restrictions.length, key);
    assert.doesNotThrow(() => serialize({
      id: "demo", fragments: { strike: [{ damage: 2 }] }, release: [action.example],
    }), key);
  }
  const entry = mechanismCatalog.actions.spawn;
  const sample = (entry.example as { spawn: ObjectSpawn }).spawn;
  for (const [path, field] of Object.entries(entry.fields)) {
    if (!path.startsWith("motion.") || field.type !== "number" && field.type !== "integer" || path.includes("[")) continue;
    const key = path.slice(7);
    const check = (value: number) => {
      const patch = key.startsWith("formation.") ? { formation: { ...formation, [key.slice(10)]: value } } : { [key]: value };
      return spawn({ ...sample, motion: { ...sample.motion!, ...patch } });
    };
    assert.doesNotThrow(() => check(field.min!));
    assert.doesNotThrow(() => check(field.max!));
    assert.throws(() => check(field.min! - 1));
    assert.throws(() => check(field.max! + 1));
  }
});

test("staged formations and lock policies survive export and reject invalid transitions", () => {
  const layout = { ...formation, columns: 4, duration: 10 };
  const setup = { id: "qa:objects" as const, verbs: { aim: "seek" as const }, maxTargets: 3, retarget: true,
    motion: { formation, stages: [{ tick: 13, formation: layout }, { tick: 23, formation }] } };
  const skill = objectGroup(setup).summon({ id: "deploy" });
  const data = JSON.parse(serialize(skill)).release[0].spawn;
  assert.equal(data.maxTargets, 3);
  assert.equal(data.retarget, true);
  assert.deepEqual(data.motion.stages, setup.motion.stages);
  for (const maxTargets of [0, 9, 1.5]) assert.throws(() => objectGroup({ ...setup, maxTargets }));
  assert.throws(() => objectGroup({ ...setup, retarget: 1 as unknown as boolean }));
  for (const stages of [[], [{ tick: 12, formation }], [{ tick: 13, formation: layout }, { tick: 22, formation }],
      Array.from({ length: 9 }, (_, i) => ({ tick: i * 20 + 20, formation }))])
    assert.throws(() => objectGroup({ ...setup, motion: { formation, stages } }));
  assert.throws(() => objectGroup({ ...setup, motion: { stages: setup.motion.stages } }));
});
