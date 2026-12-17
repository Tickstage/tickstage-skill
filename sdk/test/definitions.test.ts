import assert from "node:assert/strict";
import { test } from "node:test";
import { defineResources, defineStatus, fx, serializeResources, serializeStatus } from "../src/index.ts";

const minimal = { id: "storm:freeze", duration: "1t" } as const;

test("status definitions preserve shorthand, controls and per-stack modifiers", () => {
  assert.deepEqual(JSON.parse(serializeStatus(minimal)), minimal);
  const complete = defineStatus({
    ...minimal, duration: "60m", maxStacks: 1024, refresh: "keep",
    controls: ["root", "stun", "silence", "block_projectiles", "reflect_projectiles"],
    modifiers: [{ attribute: "attack", add: -1 }, { attribute: "armor", multiplier: 0 }],
    pulse: { interval: "0.05s", damage: 1 },
    onFull: { damage: { type: "magic", amount: "caster.attack + 3" } },
  });
  assert.deepEqual(JSON.parse(serializeStatus(complete)), complete);
});

test("invalid status timings, controls, stacks and modifiers are rejected", () => {
  for (const maxStacks of [0, 1.5, 1025]) assert.throws(() => defineStatus({ ...minimal, maxStacks }));
  assert.throws(() => defineStatus({ ...minimal, duration: "72001t" }));
  assert.throws(() => defineStatus({ ...minimal, pulse: { interval: "0.01s", damage: 1 } }));
  assert.throws(() => serializeStatus({ ...minimal, controls: [] }));
  assert.throws(() => serializeStatus({ ...minimal, controls: ["root", "root"] }));
  assert.throws(() => defineStatus({ ...minimal, modifiers: [] }));
  assert.throws(() => defineStatus({ ...minimal, modifiers: Array(65).fill({ attribute: "armor", add: 1 }) }));
  assert.throws(() => defineStatus({ ...minimal, modifiers: [{ attribute: "armor", multiplier: -1 }] }));
  assert.throws(() => serializeStatus({ ...minimal, onFull: { damage: Infinity } }));
  const unsupported = { amount: 1, lifeSteal: 0.5 };
  assert.throws(() => serializeStatus({ ...minimal, onFull: { damage: unsupported } }));
});

test("resource pools support empty and default configurations and enforce balance bounds", () => {
  assert.deepEqual(JSON.parse(serializeResources({})), {});
  const resources = defineResources({ mana: { max: 100 }, "sword:rage": { max: 5, initial: 0, regenPerSecond: 0.25 } });
  assert.deepEqual(JSON.parse(serializeResources(resources)), resources);
  for (const max of [0, -1, NaN, Infinity]) assert.throws(() => defineResources({ mana: { max } }));
  for (const initial of [-1, NaN, 6]) assert.throws(() => serializeResources({ mana: { max: 5, initial } }));
  for (const regenPerSecond of [-1, Infinity]) assert.throws(() => defineResources({ mana: { max: 5, regenPerSecond } }));
  assert.throws(() => serializeResources({ mana: { max: 1e-10 } }));
  assert.throws(() => serializeResources({ "Bad Key": { max: 5 } }));
});

test("resource names preserve the identifier and count UTF-16 units", () => {
  for (const name of ["热量", "a".repeat(32), "🔥".repeat(16)]) {
    const pools = { "emberblade:heat": { max: 100, name } };
    assert.deepEqual(JSON.parse(serializeResources(pools)), pools);
  }
  for (const name of ["", " ", "\u3000", "\u00a0", "a\nb", "a\u007fb", "a\u0080b", "a".repeat(33), "🔥".repeat(16) + "a"]) {
    assert.throws(() => defineResources({ heat: { name, max: 100 } }), /resource name/);
  }
  for (const name of [false, 123, null, []]) {
    // @ts-expect-error untyped clients may still supply a non-string name
    assert.throws(() => serializeResources({ heat: { name, max: 100 } }), /resource name/);
  }
});

test("effect anchors are opt-in and the short form remains unchanged", () => {
  assert.deepEqual(fx("spark"), { fx: "spark" });
  for (const at of ["origin", "caster", "target"] as const) {
    assert.deepEqual(fx("spark", at), { fx: { id: "spark", at } });
  }
});

function invalidTypes() {
  // @ts-expect-error unknown anchor
  fx("spark", "world");
  // @ts-expect-error unknown control
  defineStatus({ ...minimal, controls: ["slow"] });
  // @ts-expect-error modifiers require an addition or multiplier
  defineStatus({ ...minimal, modifiers: [{ attribute: "attack" }] });
  // @ts-expect-error periodic damage cannot have follow-up actions
  defineStatus({ ...minimal, pulse: { interval: "1s", damage: { amount: 2, onDamage: [] } } });
  // @ts-expect-error every resource requires a maximum
  defineResources({ mana: { initial: 10 } });
}
