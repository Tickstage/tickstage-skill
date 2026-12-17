import assert from "node:assert/strict";
import { test } from "node:test";
import {
  area, at, chain, compare, compilePack, createExtensionFactory, damage, defineFragment, defineSkill, extension, projectile,
  repeat, serialize, serializeFragment, timeline, when, zone, type Extension, type Immediate,
} from "../src/index.ts";

const id = "demo:mark";

test("extension keeps signed formulas and literal options distinct in exported skills and fragments", () => {
  const spec = {
    id, args: { power: "caster.attack * skill.level", delta: -2, bonus: "-(target.stacks(demo:ice) + caster.resource(mana))" },
    options: { element: "frost", flag: "true", label: " 雪 " },
  } as const;
  const mark = extension(spec);
  const simple = extension({ id });
  assert.deepEqual(simple, { extension: { id } });
  const files = compilePack({
    skills: [{ id: "mark", release: [mark, simple] }],
    fragments: [{ id: "marked", effects: [{ extension: spec }] }],
  });
  assert.deepEqual(JSON.parse(files["skills/mark.yml"]).release, [{ extension: spec }, simple]);
  assert.deepEqual(JSON.parse(files["fragments/marked.yml"]).effects, [mark]);
});

test("extension namespaces and argument and option keys are checked together", () => {
  const args = Object.fromEntries(Array.from({ length: 15 }, (_, i) => ["arg" + i, i]));
  extension({ id, args, options: { "ice-tier.1": "雪" } });
  for (const spec of [
    null, {}, { id: "mark" }, { id: "Demo:mark" }, { id: "demo:mod:mark" }, { id, option: {} },
    { id, args: [] }, { id, options: null }, { id, args: new Map() }, { id, options: undefined },
    { id, args: { "demo:arg": 1 } }, { id, options: { "demo:key": "text" } },
    { id, args: { "1": 1 } }, { id, options: { "not valid": "text" } },
    { id, args, options: { arg0: "duplicate" } }, { id, args, options: { one: "1", two: "2" } },
  ]) {
    assert.throws(() => extension(spec as unknown as Extension));
  }
});

test("extension validates formula syntax and limits options by UTF-16 units and ISO control codes", () => {
  for (const bad of ["", "caster.attack +", "run()", "skill.level > 1", "1".padEnd(257), Infinity, NaN, false, null]) {
    assert.throws(() => extension({ id, args: { amount: bad } } as Extension));
  }
  extension({ id, options: { name: "🌨".repeat(64) } });
  for (const bad of [0, null, "", "　 ", "🌨".repeat(64) + "1", "a\nb", "a\x00", "a\x7f", "a\x9f"]) {
    assert.throws(() => extension({ id, options: { name: bad } } as Extension), /extension option/);
  }
});

test("literal extensions cannot bypass validation inside nested effects or fragments", () => {
  const invalid: Immediate = { extension: { id, options: { element: " " } } };
  const effects = [invalid];
  for (const action of [
    invalid, damage(1, { onDamage: effects }), when(compare(1, "==", 1), [damage(1)], effects),
    timeline(at("1t", area({ radius: 3, effects }))),
    repeat(2, "1t", [projectile({ speed: 32, range: 8, onHit: effects })]),
    chain({ maxTargets: 2, radius: 4, interval: "1t", effects }),
    zone({ radius: 4, duration: "1s", interval: "2t", onExpire: effects }),
  ]) {
    assert.throws(() => serialize({ id: "bad", release: [action] }), /extension option/);
  }
  assert.throws(() => defineSkill({ id: "bad", fragments: { bad: effects }, release: [damage(1)] }), /extension option/);
  assert.throws(() => defineFragment({ id: "bad", effects }), /extension option/);
  assert.throws(() => serializeFragment({ id: "bad", effects }), /extension option/);
});

function invalidTypes() {
  // @ts-expect-error extension ids must be namespaced
  extension({ id: "mark" });
  // @ts-expect-error formulas cannot be booleans
  extension({ id, args: { power: true } });
  // @ts-expect-error options must be strings
  extension({ id, options: { power: 2 } });
}

test("snapshot builders compare names by group and copy signatures on creation", () => {
  const signature = { id, args: ["power", "offset"], options: ["element"] };
  const snapshot = { version: 1, actions: [signature] };
  const action = createExtensionFactory(snapshot);
  signature.args.pop();
  signature.options.length = 0;
  snapshot.actions.length = 0;
  const spec = { id, args: { offset: -2, power: "caster.attack * skill.level" }, options: { element: "frost" } } as const;
  assert.deepEqual(action(spec), extension(spec));
  assert.throws(() => action({ ...spec, id: "demo:other" }), /Unknown extension id/);
  assert.throws(() => action({ ...spec, args: { power: 2 } }), /args/);
  assert.throws(() => action({ ...spec, args: { power: 2, other: 1 } }), /args/);
  assert.throws(() => action({ ...spec, options: { element: "frost", extra: "ice" } }), /options/);
  assert.throws(() => action({ id, args: spec.args }), /options/);
  assert.throws(() => action({ id, args: { power: 1, element: 2 }, options: { offset: "frost" } }), /args/);
  assert.throws(() => action({ ...spec, options: { element: "" } }), /extension option/);
  assert.throws(() => action({ ...spec, args: { power: "1+", offset: 2 } }), SyntaxError);
});

test("empty snapshots and empty parameter groups are restrictive", () => {
  const empty = createExtensionFactory({ version: 1, actions: [] });
  assert.throws(() => empty({ id }), /Unknown extension id/);
  const parsed: unknown = JSON.parse('{"version":1,"actions":[{"id":"demo:mark","args":[],"options":[]}]}');
  const action = createExtensionFactory(parsed);
  assert.deepEqual(action({ id }), extension({ id }));
  assert.deepEqual(action({ id, args: {}, options: {} }), extension({ id, args: {}, options: {} }));
  assert.throws(() => action({ id, args: { power: 1 } }), /args/);
  assert.throws(() => action({ id, options: { element: "frost" } }), /options/);
});

test("the complete snapshot is validated eagerly, including unused signatures", () => {
  const signature = { id, args: ["power"], options: ["element"] };
  const valid = { version: 1, actions: [signature] };
  for (const bad of [null, [], {}, { ...valid, extra: 1 }, { ...valid, version: "1" }, { ...valid, version: 2 },
    { version: 1 }, { actions: [] }, { ...valid, actions: {} }]) {
    assert.throws(() => createExtensionFactory(bad));
  }
  const args = Array.from({ length: 16 }, (_, i) => "arg" + i);
  createExtensionFactory({ version: 1, actions: [{ id, args, options: [] }] });
  const second = { ...signature, id: "demo:next" };
  for (const bad of [
    null, [], {}, signature, { id: "demo:missing" }, { ...second, extra: 1 }, { ...second, id: "missing" },
    { ...second, id: "a:b:c" }, { ...second, id: 1 }, { ...second, args }, { ...second, args: {} },
    { ...second, args: [1] }, { ...second, options: "element" }, { ...second, options: ["not valid"] },
    { ...second, args: ["x:y"] }, { ...second, options: ["x:y"] }, { ...second, args: ["power", "power"] },
    { ...second, options: ["element", "element"] }, { ...second, args: ["element"] },
  ]) {
    assert.throws(() => createExtensionFactory({ version: 1, actions: [signature, bad] }));
  }
});
