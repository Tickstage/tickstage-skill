import { operand, type Formula } from "./condition.ts";
import { checkScope } from "./fragment.ts";
import type { ObjectSpawn, ObjectCommand, VariableKey, VariableWrite } from "./types.ts";
import { checkDuration, identifier } from "./validation.ts";

function mapping(value: unknown, keys?: string[]) {
  if (value == null || typeof value !== "object" || Array.isArray(value) ||
      (Object.getPrototypeOf(value) !== Object.prototype && Object.getPrototypeOf(value) !== null)) {
    throw new TypeError("Expected a mapping");
  }
  if (keys && Object.keys(value).some(key => !keys.includes(key))) throw new RangeError("Unknown field");
}

export function spawn(spec: ObjectSpawn) {
  mapping(spec, ["group", "lifetime", "initial", "verbs", "count"]);
  identifier(spec.group);
  identifier(spec.initial);
  checkDuration(spec.lifetime);
  if (!Number.isInteger(spec.count) || spec.count < 1 || spec.count > 64) {
    throw new RangeError("Expected spawn count in [1,64]");
  }
  mapping(spec.verbs);
  const verbs = Object.entries(spec.verbs);
  if (verbs.length > 32) throw new RangeError("Expected at most 32 verbs");
  for (const [verb, state] of verbs) {
    identifier(verb);
    identifier(state);
  }
  return { spawn: spec };
}

export function command(spec: ObjectCommand) {
  mapping(spec, ["group", "verb"]);
  identifier(spec.group);
  identifier(spec.verb);
  return { command: spec };
}

export function checkWrite(write: VariableWrite) {
  mapping(write, ["key", "value"]);
  if (typeof write.key !== "string" || !/^var\.(?:cast|owner)\.[a-z][a-z0-9_]{0,31}$/.test(write.key))
    throw new RangeError("Invalid variable key");
  operand(write.value);
  checkScope(write.value);
  return write;
}

export function set(key: VariableKey, value: Formula) {
  return { set: checkWrite({ key, value }) };
}

export function add(key: VariableKey, value: Formula) {
  return { add: checkWrite({ key, value }) };
}
