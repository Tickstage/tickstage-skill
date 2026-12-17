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

function invalidTypes() {
  // @ts-expect-error windows require a time unit
  comboStep("slash", 15);
  // @ts-expect-error a combo step must reference a skill
  defineCombo({ id: "arc", steps: [{ combo: "other" }, comboStep("slash")] });
  // @ts-expect-error skill and combo are mutually exclusive
  defineBindings([{ trigger: "right_click", material: "STICK", skill: "slash", combo: "arc" }]);
  // @ts-expect-error a binding must specify one reference
  defineBindings([{ trigger: "swap_hand", material: "STICK" }]);
}
