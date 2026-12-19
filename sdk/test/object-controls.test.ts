import assert from "node:assert/strict";
import { test } from "node:test";
import {
  objectAdd, objectSet, objectWhen, call, compare, damage, extension, fx, heal, knockback, mechanismCatalog, objectGroup, pull,
  removeStatus, resource, serialize, spawn, status, use, when, type Immediate, type ObjectKeyframe,
  type ObjectSpawn,
} from "../src/index.ts";

const base: ObjectSpawn = {
  group: "test:probe", initial: "orbit", count: 1, lifetime: "5s", verbs: { fire: "seek" },
  motion: { radius: 2, height: 1, spin: 5, speed: 0.8, range: 24, collision: .2, damage: 3, stagger: 2 },
};
const start = { tick: 0, local: [0, 1, 0] } as const;
const end = { tick: 20, local: [0, 1, 2], easing: "easeInOut", c1: [-1, 1, 0], c2: [1, 1, 0] } as const;
const condition = compare("var.cast.power", ">", 0);

test("objectGroup binds a snapshot of paths and confirmed-damage actions", () => {
  const path: ObjectKeyframe[] = [start, end];
  const onDamage: Immediate[] = [when(condition, [heal(1)], [fx("lightning_arc")])];
  const group = objectGroup({ id: "test:probe", verbs: { fire: "seek" }, motion: { path }, onDamage });
  path.pop();
  onDamage.length = 0;
  const action = JSON.parse(serialize(group.summon({ id: "spawn" }))).release[0].spawn;
  assert.deepEqual(action.motion.path, [start, end]);
  assert.deepEqual(action.onDamage, [when(condition, [heal(1)], [fx("lightning_arc")])]);
  assert.equal(mechanismCatalog.actions.spawn.fields["motion.path"].max, 64);
  assert.equal(mechanismCatalog.actions.spawn.fields.onDamage.max, 8);
});

test("paths require ordered frames, paired absolute control points and finite bounded offsets", () => {
  function build(path: unknown) {
    return spawn({ ...base, motion: { ...base.motion!, path: path as ObjectKeyframe[] } });
  }
  assert.doesNotThrow(() => build([start, { ...end, tick: 72000, local: [-12, 0, 12] }]));
  assert.doesNotThrow(() => build(Array.from({ length: 64 }, (_, tick) => ({ ...start, tick }))));
  for (const invalid of [
    null, [], [start], Array.from({ length: 65 }, (_, tick) => ({ ...start, tick })),
    [end, start], [start, start], [start, end, { ...end, tick: 19 }],
    [{ ...start, tick: 1 }, end], [{ ...start, easing: "easeIn" }, end],
    [{ ...end, tick: 0 }, end], [start, { ...end, c2: undefined }],
    [start, { ...start, tick: 5, c1: [0, 1, 2] }], [start, { ...end, c2: [1, 2, Infinity] }],
    [start, { ...end, c1: [4, -13, 1] }], [start, { ...end, tick: 0.2 }],
    [start, { ...end, tick: 72001 }], [start, { ...end, extra: 0 }],
    [start, { ...end, easing: "fast" }], [start, { ...end, local: [1, 2] }],
    [start, { ...end, local: [1, NaN, 2] }], [start, { ...end, local: [1, "2", 2] }],
  ]) assert.throws(() => build(invalid));
});

test("confirmed-damage callbacks enforce all branches, four levels and sixteen nodes", () => {
  const check = (onDamage: readonly Immediate[]) => spawn({ ...base, onDamage });
  const ok = [
    heal("var.owner.bonus + 1"), fx("lightning_arc"), status("slow"), removeStatus("slow"),
    resource({ id: "mana", add: 1 }), extension({ id: "test:mark", args: { value: "skill.level" } }),
  ];
  assert.doesNotThrow(() => check(ok));
  const list = (count: number) => Array.from({ length: count }, () => heal(1));
  assert.doesNotThrow(() => check(list(8)));
  assert.throws(() => check(list(9)));
  assert.doesNotThrow(() => check([when(condition, list(8), list(7))]));
  assert.throws(() => check([when(condition, list(8), list(8))]), /16/);
  let nested = heal(1);
  for (let i = 0; i < 4; i++) nested = when(condition, [nested]);
  assert.doesNotThrow(() => check([nested]));
  assert.throws(() => check([when(condition, [nested])]), /4/);
});

test("object callbacks reject recursive and unsupported effects in typed helpers and raw skills", () => {
  const { motion, ...logical } = base;
  assert.throws(() => spawn({ ...logical, onDamage: [heal(1)] }));
  assert.throws(() => spawn({ ...base, motion: { ...motion!, damage: 0 }, onDamage: [heal(1)] }));
  assert.throws(() => spawn({ ...base, onDamage: [] }));
  for (const effect of [
    damage(1), knockback(2), pull(1), call("bad"), use("bad"), fx("lightning_arc", "point"),
    heal("var.object.Bad"), heal("param.missing"), { projectile: {} }, { spawn: base },
    { delay: "1t" }, { command: { group: "test:probe", verb: "fire" } },
    { heal: { amount: 1, onDamage: [heal(2)] } }, { fx: "lightning_arc", damage: 1 },
  ]) {
    const invalid = { ...base, onDamage: [when(condition, [heal(2)], [effect as Immediate])] };
    assert.throws(() => spawn(invalid));
    assert.throws(() => serialize({ id: "test", release: [{ spawn: invalid }] }));
  }
});

test("confirmed impacts may count and reset hits inside a branch, isolated from skill variables", () => {
  const hits = "var.object.hits";
  const branch = objectWhen(compare(hits, ">=", 2), [heal(hits), objectSet(hits, 0)]);
  const callback = [objectAdd(hits, 1), branch];
  const skill = { id: "probe", release: [spawn({ ...base, onDamage: callback })] };
  assert.deepEqual(JSON.parse(serialize(skill)).release[0].spawn.onDamage, callback);
  assert.throws(() => objectAdd("var.object.Bad", 1));
  assert.throws(() => objectAdd(hits, "param.missing"));
  assert.throws(() => serialize({ id: "bad", release: [heal(hits)] }), /spawn.onDamage/);
  assert.throws(() => serialize({ id: "bad", release: [when(compare(hits, ">", 0), [heal(1)])] }));
  for (const key of ["var.owner.hits", "var.cast.x", "var.object.", "var.object.x.y"]) {
    const bad = { set: { key, value: 1 } } as unknown as Immediate;
    assert.throws(() => spawn({ ...base, onDamage: [objectWhen(condition, [bad])] }));
  }
});
