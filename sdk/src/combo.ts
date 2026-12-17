import { checkDuration, identifier } from "./validation.ts";
import type { Combo, ComboStep, Duration, InputBinding } from "./types.ts";

export function comboStep(skill: string, window?: Duration): ComboStep {
  identifier(skill);
  if (window === undefined) return { skill };
  checkDuration(window, 1200);
  return { skill, window };
}

export function defineCombo(combo: Combo): Combo {
  identifier(combo.id);
  if (combo.steps.length < 2 || combo.steps.length > 16) throw new RangeError("Expected 2..16 combo steps");
  for (const step of combo.steps) {
    identifier(step.skill);
    if (step.window !== undefined) checkDuration(step.window, 1200);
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
