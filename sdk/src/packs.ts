import type { NamedSkillPack } from "./types.ts";
import { identifier, mapping } from "./validation.ts";

export function packId(value: string): string {
  if (typeof value !== "string" || !/^[a-z][a-z0-9_-]{0,31}$/.test(value))
    throw new RangeError("Invalid pack id or namespace " + value);
  return value;
}

function ids(names: readonly string[], label: string, min: number) {
  if (!Array.isArray(names) || names.length < min || names.length > 256)
    throw new RangeError("Invalid " + label + " list");
  const result = new Set<string>();
  for (const name of names) {
    if (result.has(packId(name))) throw new RangeError("Duplicate " + label + " " + name);
    result.add(name);
  }
  return result;
}

export function orderPacks(packs: readonly NamedSkillPack[]): NamedSkillPack[] {
  if (!Array.isArray(packs) || !packs.length || packs.length > 256) throw new RangeError("Expected 1..256 packs");
  const byId = new Map<string, NamedSkillPack>();
  const owners = new Map<string, string>();
  for (const pack of packs as readonly NamedSkillPack[]) {
    mapping(pack, ["id", "apiOnly", "namespaces", "depends", "displays", "skills", "statuses", "resources", "passives",
      "bindings", "fragments", "combos"]);
    const { id, namespaces = [id], depends = [], displays } = pack;
    if (pack.apiOnly !== undefined && typeof pack.apiOnly !== "boolean") throw new TypeError("Expected boolean apiOnly");
    if (pack.apiOnly && (pack.bindings?.length || pack.combos?.length || pack.passives?.length))
      throw new RangeError("API-only packs cannot define managed inputs");
    if (byId.has(packId(id))) throw new RangeError("Duplicate pack " + id);
    byId.set(id, pack);
    ids(depends, "dependency", 0);
    const owned = ids(namespaces, "namespace", 1);
    for (const name of owned) {
      if (owners.has(name)) throw new RangeError("Duplicate namespace " + name + " in " + owners.get(name) + " and " + id);
      owners.set(name, id);
    }
    const check = (key: string) => {
      identifier(key);
      const colon = key.indexOf(":");
      if (colon < 1 || !owned.has(key.slice(0, colon))) throw new RangeError("Outside namespaces of " + id + ": " + key);
    };
    for (const entries of [pack.skills, pack.statuses, pack.fragments, pack.combos, pack.passives])
      for (const entry of entries ?? []) check(entry.id);
    for (const key of Object.keys(pack.resources ?? {})) check(key);
    for (const skill of pack.skills) {
      for (const step of skill.release) {
        if ("spawn" in step) check(step.spawn.group);
        if ("command" in step) check(step.command.group);
        if ("zone" in step && step.zone.key !== undefined) check(step.zone.key);
        if ("endZone" in step) check(typeof step.endZone === "string" ? step.endZone : step.endZone.key);
      }
    }
    if (displays !== undefined) {
      mapping(displays, ["groups"]);
      if (!Array.isArray(displays.groups)) throw new TypeError("Expected displays.groups");
      const groups = new Set<string>();
      for (const entry of displays.groups) {
        mapping(entry);
        if (typeof entry.group !== "string") throw new TypeError("Expected display group");
        check(entry.group);
        if (groups.has(entry.group)) throw new RangeError("Duplicate display group " + entry.group);
        groups.add(entry.group);
      }
    }
  }
  const ordered: NamedSkillPack[] = [];
  const active = new Set<string>(), done = new Set<string>();
  function visit(id: string) {
    if (done.has(id)) return;
    const pack = byId.get(id);
    if (!pack) throw new RangeError("Missing dependency " + id);
    if (active.has(id)) throw new RangeError("Cyclic pack dependency at " + id);
    active.add(id);
    for (const dep of pack.depends ?? []) visit(dep);
    active.delete(id);
    done.add(id);
    ordered.push(pack);
  }
  for (const id of byId.keys()) visit(id);
  return ordered;
}
