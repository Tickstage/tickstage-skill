import type { Duration, SkillPack } from "./types.ts";

export const MAX_TICKS = 72000;
export const MAX_PATH_FRAMES = 64;
export const PATH_RADIUS = 12;

export function mapping(value: unknown, keys?: readonly string[]): asserts value is Record<string, unknown> {
  if (value === null || typeof value !== "object" || Array.isArray(value) ||
      (Object.getPrototypeOf(value) !== Object.prototype && Object.getPrototypeOf(value) !== null))
    throw new TypeError("Expected a mapping");
  if (keys) {
    const unknown = Object.keys(value).find(key => !keys.includes(key));
    if (unknown !== undefined) throw new RangeError("Unknown field " + unknown);
  }
}

export const volumes: readonly string[] = Object.freeze(["sphere", "cylinder", "box"]);
export const areaTargets = Object.freeze(["enemies", "allies", "party", "mob_players"] as const);
export const areaSorts = Object.freeze(["nearest", "farthest", "lowestHealth"] as const);

const oneShot = new Set([
  "lightning_arc", "tickstage:chime", "tickstage:guard_ring", "tickstage:vortex", "tickstage:aegis",
  "tickstage:solar", "tickstage:wind", "tickstage:thunder", "tickstage:bloom",
]);

export function checkFxId(id: string, scope: "action" | "zone") {
  identifier(id);
  const boundary = id === "tickstage:boundary";
  if (scope === "action" && boundary) throw new RangeError("tickstage:boundary is only allowed in zone.fx");
  if (scope === "zone" && oneShot.has(id)) throw new RangeError("Expected tickstage:boundary or a Studio effect for zone.fx");
}

export function identifier(value: string) {
  if (typeof value !== "string" || value.length > 96 || !/^[a-z][a-z0-9_.-]*(?::[a-z][a-z0-9_.-]*)?$/.test(value)) {
    throw new RangeError("Invalid identifier");
  }
}

export function checkDuration(duration: Duration, maxTicks = MAX_TICKS) {
  if (duration.length > 64 || !/^(?:[0-9]+t|[0-9]+(?:[.][0-9]+)?[sm])$/.test(duration)) {
    throw new RangeError("Expected a duration such as 15t, 0.5s or 1m");
  }
  const [whole, fraction = ""] = duration.slice(0, -1).split(".");
  const scale = duration.endsWith("m") ? 1200n : duration.endsWith("s") ? 20n : 1n;
  const numerator = BigInt(whole + fraction) * scale;
  const denominator = 10n ** BigInt(fraction.length);
  if (numerator % denominator !== 0n || numerator < denominator || numerator > BigInt(maxTicks) * denominator) {
    throw new RangeError(`Expected 1..${maxTicks} whole ticks`);
  }
}

export function checkPackReferences(pack: SkillPack) {
  const skills = new Set(pack.skills.map(skill => skill.id));
  const combos = new Set(pack.combos?.map(combo => combo.id));
  for (const combo of pack.combos ?? []) {
    for (const step of combo.steps) {
      if (!skills.has(step.skill)) throw new RangeError("Unknown combo step skill " + step.skill);
    }
  }
  for (const binding of pack.bindings ?? []) {
    if (binding.action !== undefined) continue;
    const source = binding.skill !== undefined ? skills : combos;
    const target = binding.skill ?? binding.combo;
    if (!source.has(target)) throw new RangeError("Unknown binding target " + target);
  }
}
