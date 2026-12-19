import type { Passive, Resources, StatusDefinition } from "./types.ts";
import { checkDuration, identifier } from "./validation.ts";

export function defineStatus(definition: StatusDefinition): StatusDefinition {
  identifier(definition.id);
  checkDuration(definition.duration);
  const { maxStacks, controls, modifiers, pulse, onFull } = definition;
  if (maxStacks !== undefined && (!Number.isInteger(maxStacks) || maxStacks < 1 || maxStacks > 1024)) {
    throw new RangeError("Expected 1..1024 stacks");
  }
  if (definition.refresh !== undefined && !["reset", "extend", "keep"].includes(definition.refresh)) {
    throw new RangeError("Expected reset, extend or keep");
  }
  if (controls && (!controls.length || new Set(controls).size !== controls.length ||
      controls.some(control => !["root", "stun", "silence", "block_projectiles", "reflect_projectiles"].includes(control)))) {
    throw new RangeError("Expected distinct supported control names");
  }
  if (modifiers && (!modifiers.length || modifiers.length > 64)) {
    throw new RangeError("Expected 1..64 modifiers");
  }
  for (const { attribute, add, multiplier } of modifiers ?? []) {
    identifier(attribute);
    if (add === undefined && multiplier === undefined) throw new RangeError("Expected add or multiplier");
    if (add !== undefined && !Number.isFinite(add)) throw new RangeError("Expected a finite addition");
    if (multiplier !== undefined && (!Number.isFinite(multiplier) || multiplier < 0)) {
      throw new RangeError("Expected a finite non-negative multiplier");
    }
  }
  if (pulse) checkDuration(pulse.interval);
  for (const hit of [pulse?.damage, onFull?.damage]) {
    const amount = typeof hit === "object" ? hit.amount : hit;
    if (typeof amount === "string" && /\bparam\./.test(amount)) {
      throw new RangeError("Status damage cannot reference fragment parameters");
    }
    if (typeof amount === "string" && /\bvar\./.test(amount)) {
      throw new RangeError("Status damage cannot reference runtime variables");
    }
    if (typeof amount === "string" && /\bskill\.level\b/.test(amount)) {
      throw new RangeError("Status damage cannot reference skill.level");
    }
    if (typeof amount === "string" && /\b(?:caster|target)\.(?:stacks|resource)\s*\(/.test(amount)) {
      throw new RangeError("Status damage cannot read stacks or resource balances");
    }
    if (typeof hit === "object") {
      if (hit.type !== undefined) identifier(hit.type);
      if ("onDamage" in hit || "lifeSteal" in hit) throw new RangeError("Unsupported status damage options");
    }
  }
  return definition;
}

export function defineResources(resources: Resources): Resources {
  for (const [id, { name, max, initial = max, regenPerSecond = 0 }] of Object.entries(resources)) {
    identifier(id);
    if (name !== undefined && (typeof name !== "string" || name.length > 32 || /^\p{Z}*$/u.test(name) || /\p{Cc}/u.test(name))) {
      throw new RangeError("Expected a nonblank resource name of at most 32 UTF-16 units without controls for " + id);
    }
    if (!Number.isFinite(max) || max <= 0) throw new RangeError(`Expected positive finite max for ${id}`);
    if (!Number.isFinite(initial) || initial < 0 || initial > max) {
      throw new RangeError(`Expected initial in [0, max] for ${id}`);
    }
    if (!Number.isFinite(regenPerSecond) || regenPerSecond < 0) {
      throw new RangeError(`Expected non-negative finite regenPerSecond for ${id}`);
    }
  }
  return resources;
}

/** The Java compiler resolves skill references and excludes charged and single-ally skills. */
export function definePassives(passives: readonly Passive[]): readonly Passive[] {
  if (passives.length > 64) throw new RangeError("Expected at most 64 passives");
  const seen = new Set<string>();
  for (const { id, trigger, skill } of passives) {
    identifier(id);
    identifier(skill);
    if (trigger !== "melee_hit" && trigger !== "damaged") throw new RangeError("Expected melee_hit or damaged");
    if (seen.has(id)) throw new RangeError("Duplicate passive id " + id);
    seen.add(id);
  }
  return passives;
}
