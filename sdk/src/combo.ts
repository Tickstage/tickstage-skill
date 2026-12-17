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
    const choices = ["skill", "combo", "action"].filter(key => Object.hasOwn(binding, key));
    if (choices.length !== 1) throw new RangeError("Expected exactly one of skill, combo or action");
    if (choices[0] === "action") {
      if (binding.action !== "release" && binding.action !== "interrupt") {
        throw new RangeError("Expected binding action release or interrupt");
      }
    } else {
      const id = choices[0] === "skill" ? binding.skill : binding.combo;
      if (typeof id !== "string") throw new RangeError("Expected a binding identifier");
      identifier(id);
    }
    if (Object.hasOwn(binding, "buffer")) {
      if (choices[0] === "action") throw new RangeError("Buffer requires a skill or combo binding");
      if (binding.cancel !== true) throw new RangeError("Buffer requires cancel: true");
      if (typeof binding.buffer !== "string") throw new RangeError("Expected a buffer duration");
      checkDuration(binding.buffer, 10);
    }
    if (Object.hasOwn(binding, "class")) identifier(binding.class!);
    const key = [binding.trigger, binding.material.toUpperCase(), binding.class].join(" ");
    if (seen.has(key)) throw new RangeError("Duplicate binding " + key);
    seen.add(key);
  }
  return bindings;
}
