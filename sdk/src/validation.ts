import type { Duration, SkillPack } from "./types.ts";

export function identifier(value: string) {
  if (typeof value !== "string" || value.length > 96 || !/^[a-z][a-z0-9_.-]*(?::[a-z][a-z0-9_.-]*)?$/.test(value)) {
    throw new RangeError("Invalid identifier");
  }
}

export function checkDuration(duration: Duration, maxTicks = 72000) {
  if (duration.length > 64 || !/^(?:[0-9]+t|[0-9]+(?:[.][0-9]+)?[sm])$/.test(duration)) {
    throw new RangeError("Expected a duration such as 15t, 0.5s or 1m");
  }
  // Match the compiler's exact decimal conversion, including fractional minutes.
  const [whole, fraction = ""] = duration.slice(0, -1).split(".");
  const scale = duration.endsWith("m") ? 1200n : duration.endsWith("s") ? 20n : 1n;
  const numerator = BigInt(whole + fraction) * scale;
  const denominator = 10n ** BigInt(fraction.length);
  if (numerator % denominator !== 0n || numerator < denominator || numerator > BigInt(maxTicks) * denominator) {
    throw new RangeError(`Expected 1..${maxTicks} whole ticks`);
  }
}

// Only skills declare classes. Shared steps leave the current intersection unchanged.
export function checkPackClasses(pack: SkillPack) {
  const skills = new Map<string, ReadonlySet<string> | undefined>();
  const known = new Set<string>();
  for (const skill of pack.skills) {
    skills.set(skill.id, skill.classes && new Set(skill.classes));
    for (const id of skill.classes ?? []) known.add(id);
  }
  const combos = new Map<string, ReadonlySet<string> | undefined>();
  for (const combo of pack.combos ?? []) {
    let allowed: Set<string> | undefined;
    for (const step of combo.steps) {
      if (!skills.has(step.skill)) throw new RangeError("Unknown combo step skill " + step.skill);
      const classes = skills.get(step.skill);
      if (!classes) continue;
      if (!allowed) allowed = new Set(classes);
      else for (const id of allowed) if (!classes.has(id)) allowed.delete(id);
      if (!allowed.size) throw new RangeError("No common class for combo " + combo.id);
    }
    combos.set(combo.id, allowed);
  }
  for (const binding of pack.bindings ?? []) {
    const id = binding.class;
    if (id !== undefined && !known.has(id)) throw new RangeError("Unknown binding class " + id);
    if (binding.action !== undefined) continue;
    const source = binding.skill !== undefined ? skills : combos;
    const target = binding.skill ?? binding.combo;
    if (!source.has(target)) throw new RangeError("Unknown binding target " + target);
    const allowed = source.get(target);
    if (id !== undefined && allowed && !allowed.has(id)) throw new RangeError("Class " + id + " cannot use " + target);
  }
}
