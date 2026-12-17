import assert from "node:assert/strict";
import { test } from "node:test";
import { comboStep, defineBindings, defineCombo, serialize, serializeBindings } from "../src/index.ts";
import type { Duration, InputBinding } from "../src/index.ts";

test("combos preserve ordered skill references and omit the default window", () => {
  const combo = defineCombo({
    id: "sword:arc",
    steps: [comboStep("slash"), comboStep("storm:hit", "0.05s"), comboStep("slash", "1m")],
  });
  assert.deepEqual(JSON.parse(serialize(combo)), {
    id: "sword:arc",
    steps: [{ skill: "slash" }, { skill: "storm:hit", window: "0.05s" }, { skill: "slash", window: "1m" }],
  });
  assert.doesNotThrow(() => comboStep("slash", "0.35s"));
  assert.doesNotThrow(() => comboStep("slash", "1200t"));
});

test("step and duration bounds apply both to builders and to raw definitions", () => {
  const slash = comboStep("slash");
  assert.doesNotThrow(() => defineCombo({ id: "arc", steps: Array(16).fill(slash) }));
  for (const count of [0, 1, 17]) assert.throws(() => defineCombo({ id: "arc", steps: Array(count).fill(slash) }));
  for (const window of ["0t", "-1t", "1.1t", "0.01s", "1201t", "1.01m", "1.00000000000000001s"] as Duration[]) {
    assert.throws(() => comboStep("slash", window));
    assert.throws(() => serialize({ id: "arc", steps: [slash, { skill: "hit", window }] }));
  }
  assert.throws(() => comboStep("Invalid"));
  assert.throws(() => defineCombo({ id: "arc::x", steps: [slash, slash] }));
});

test("skill and combo bindings share one case-insensitive material key", () => {
  const a = { trigger: "right_click", material: "stick", combo: "sword:arc", cancel: true } as const;
  const b = { trigger: "swap_hand", material: "STICK", skill: "slash" } as const;
  assert.deepEqual(JSON.parse(serializeBindings([a, b])), [a, b]);
  assert.deepEqual(JSON.parse(serializeBindings([])), []);
  assert.throws(() => defineBindings([a, { ...b, trigger: a.trigger }]), /Duplicate binding/);
  assert.throws(() => serializeBindings([{ ...a, skill: "hit" } as unknown as InputBinding]), /exactly one/);
});

test("separate inputs start, release and interrupt the current cast", () => {
  const bindings = [
    { trigger: "right_click", material: "BOW", skill: "shot" },
    { trigger: "left_click", material: "BOW", action: "release", cancel: true },
    { trigger: "swap_hand", material: "BOW", action: "interrupt", cancel: false },
  ] as const;
  assert.deepEqual(JSON.parse(serializeBindings(bindings)), bindings);
  assert.throws(() => defineBindings([...bindings, { trigger: "right_click", material: "bow", action: "release" }]),
    /Duplicate binding/);
});

test("raw inputs must choose one binding kind and a supported control action", () => {
  const base = { trigger: "swap_hand", material: "BOW" } as const;
  for (const extra of [
    {}, { skill: "shot", action: "release" }, { combo: "arc", action: "interrupt" },
    { combo: "arc", skill: "shot", action: "release" }, { skill: undefined, action: "release" },
  ]) {
    assert.throws(() => defineBindings([{ ...base, ...extra } as unknown as InputBinding]), /exactly one/);
  }
  for (const action of ["cancel", "Release", "interrupt ", "", null, undefined, 1]) {
    assert.throws(() => serializeBindings([{ ...base, action } as InputBinding]), /release or interrupt/);
  }
});

test("buffered skill and combo bindings accept exact durations from one to ten ticks", () => {
  const bindings = [
    { trigger: "right_click", material: "BOW", skill: "shot", cancel: true, buffer: "1t" },
    { trigger: "left_click", material: "BOW", combo: "arc", cancel: true, buffer: "0.5s" },
    { trigger: "swap_hand", material: "BOW", combo: "arc", cancel: true, buffer: "0.005m" },
  ] as const;
  assert.deepEqual(JSON.parse(serializeBindings(bindings)), bindings);
});

test("raw buffer inputs require cancellation and a skill or combo", () => {
  const base = { trigger: "right_click", material: "BOW", buffer: "10t" } as const;
  for (const extra of [{ skill: "shot" }, { combo: "arc", cancel: false }, { skill: "shot", cancel: "true" }]) {
    assert.throws(() => serializeBindings([{ ...base, ...extra } as unknown as InputBinding]), /cancel: true/);
  }
  for (const action of ["interrupt", "release"]) {
    assert.throws(() => defineBindings([{ ...base, action, cancel: true } as unknown as InputBinding]), /skill or combo/);
  }
  for (const buffer of [undefined, null, 1, ["1t"], "0t", "11t", "0.51s", "0.001m", "-1t", "0.5t", "1e-1s"]) {
    assert.throws(() => serializeBindings([{ ...base, skill: "shot", cancel: true, buffer } as InputBinding]),
      /duration|whole ticks/);
  }
});

function invalidTypes() {
  const base = { trigger: "right_click", material: "BOW", buffer: "3t" } as const;
  // @ts-expect-error a buffer requires explicit cancellation
  defineBindings([{ ...base, skill: "shot" }]);
  // @ts-expect-error a buffered combo cannot preserve vanilla input
  defineBindings([{ ...base, combo: "arc", cancel: false }]);
  // @ts-expect-error control actions cannot be buffered
  defineBindings([{ ...base, action: "release", cancel: true }]);
  // @ts-expect-error buffer requires a time unit
  defineBindings([{ ...base, skill: "shot", cancel: true, buffer: 3 }]);
  // @ts-expect-error a control action cannot also start a skill
  defineBindings([{ trigger: "right_click", material: "BOW", skill: "shot", action: "release" }]);
  // @ts-expect-error a control action cannot advance a combo
  defineBindings([{ trigger: "left_click", material: "BOW", combo: "arc", action: "interrupt" }]);
  // @ts-expect-error only release and interrupt are supported
  defineBindings([{ trigger: "swap_hand", material: "BOW", action: "cancel" }]);
  // @ts-expect-error windows require a time unit
  comboStep("slash", 15);
  // @ts-expect-error a combo step must reference a skill
  defineCombo({ id: "arc", steps: [{ combo: "other" }, comboStep("slash")] });
  // @ts-expect-error skill and combo are mutually exclusive
  defineBindings([{ trigger: "right_click", material: "STICK", skill: "slash", combo: "arc" }]);
  // @ts-expect-error a binding must specify one reference
  defineBindings([{ trigger: "swap_hand", material: "STICK" }]);
}
