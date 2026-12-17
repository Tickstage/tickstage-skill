import type { Combo, ComboStep, Duration, InputBinding } from "./types.ts";

function identifier(value: string) {
  if (typeof value !== "string" || value.length > 96 || !/^[a-z][a-z0-9_.-]*(?::[a-z][a-z0-9_.-]*)?$/.test(value)) {
    throw new RangeError("Invalid skill or combo identifier");
  }
}

function checkWindow(window: Duration) {
  if (window.length > 64 || !/^(?:[0-9]+t|[0-9]+(?:[.][0-9]+)?[sm])$/.test(window)) {
    throw new RangeError("Expected a duration such as 15t, 0.5s or 1m");
  }
  // Match the compiler's exact decimal conversion, including fractional minutes.
  const [whole, fraction = ""] = window.slice(0, -1).split(".");
  const scale = window.endsWith("m") ? 1200n : window.endsWith("s") ? 20n : 1n;
  const numerator = BigInt(whole + fraction) * scale;
  const denominator = 10n ** BigInt(fraction.length);
  if (numerator % denominator !== 0n || numerator < denominator || numerator > 1200n * denominator) {
    throw new RangeError("Expected a combo window of 1..1200 whole ticks");
  }
}

export function comboStep(skill: string, window?: Duration): ComboStep {
  identifier(skill);
  if (window === undefined) return { skill };
  checkWindow(window);
  return { skill, window };
}

export function defineCombo(combo: Combo): Combo {
  identifier(combo.id);
  if (combo.steps.length < 2 || combo.steps.length > 16) throw new RangeError("Expected 2..16 combo steps");
  for (const step of combo.steps) {
    identifier(step.skill);
    if (step.window !== undefined) checkWindow(step.window);
  }
  return combo;
}

export function defineBindings(bindings: readonly InputBinding[]): readonly InputBinding[] {
  if (bindings.length > 256) throw new RangeError("Expected at most 256 input bindings");
  const seen = new Set<string>();
  for (const binding of bindings) {
    if (("skill" in binding) === ("combo" in binding)) throw new RangeError("Expected exactly one of skill or combo");
    identifier(binding.skill ?? binding.combo);
    const key = binding.trigger + " " + binding.material.toUpperCase();
    if (seen.has(key)) throw new RangeError("Duplicate binding " + key);
    seen.add(key);
  }
  return bindings;
}
