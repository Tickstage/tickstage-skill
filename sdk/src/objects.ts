import { operand, type Formula } from "./condition.ts";
import { checkExtension } from "./extension.ts";
import { checkScope } from "./fragment.ts";
import type { Immediate, ObjectKeyframe, ObjectMotion, ObjectSpawn, ObjectCommand, VariableKey, VariableWrite } from "./types.ts";
import { checkDuration, identifier } from "./validation.ts";

export function mapping(value: unknown, keys?: string[]) {
  if (value == null || typeof value !== "object" || Array.isArray(value) ||
      (Object.getPrototypeOf(value) !== Object.prototype && Object.getPrototypeOf(value) !== null)) {
    throw new TypeError("Expected a mapping");
  }
  if (keys && Object.keys(value).some(key => !keys.includes(key))) throw new RangeError("Unknown field");
}

export const motionBounds: Record<keyof Omit<ObjectMotion, "path">, readonly [number, number]> = {
  radius: [0.1, 12], height: [-8, 8], spin: [-90, 90], speed: [0.05, 4],
  range: [1, 48], collision: [0, 1], damage: [0, 10000], stagger: [0, 20],
};

export const flightStates = ["orbit", "guard", "formation", "seek", "return"] as const;
export type FlightState = typeof flightStates[number];

function checkMotion(motion: ObjectMotion, initial: string, verbs: [string, string][]) {
  const keys = Object.keys(motionBounds) as (keyof typeof motionBounds)[];
  mapping(motion, [...keys, "path"]);
  if (Object.hasOwn(motion, "path")) checkPath(motion.path);
  for (const key of keys) {
    const [min, max] = motionBounds[key];
    const value = motion[key];
    if (!Object.hasOwn(motion, key) || !Number.isFinite(value) || value < min || value > max ||
        (key === "stagger" && !Number.isInteger(value))) {
      throw new RangeError("Invalid motion." + key);
    }
  }
  if (initial !== "orbit" && initial !== "guard") throw new RangeError("Moving objects must start in orbit or guard");
  for (const [, state] of verbs) {
    if (!flightStates.some(known => known === state))
      throw new RangeError("Unknown motion state " + state);
  }
}

export const pathEasings = ["linear", "easeIn", "easeOut", "easeInOut"] as const;

function offset(value: unknown) {
  if (!Array.isArray(value) || value.length !== 3) throw new TypeError("Expected a 3D motion.path offset");
  for (const coordinate of value)
    if (!Number.isFinite(coordinate) || Math.abs(coordinate) > 12)
      throw new RangeError("Expected motion.path coordinates in [-12,12]");
}

function checkPath(path: readonly ObjectKeyframe[] | undefined) {
  if (!Array.isArray(path) || path.length < 2 || path.length > 64)
    throw new RangeError("Expected 2..64 motion.path frames");
  let previous = -1;
  for (const frame of path) {
    mapping(frame, ["tick", "local", "easing", "c1", "c2"]);
    const { tick, local, easing = "linear" } = frame;
    if (!Number.isInteger(tick) || tick <= previous || tick > 72000)
      throw new RangeError("Expected strictly increasing motion.path ticks in [0,72000]");
    offset(local);
    if (!pathEasings.includes(easing)) throw new RangeError("Unknown motion.path easing");
    const controls = Object.hasOwn(frame, "c1");
    if (controls !== Object.hasOwn(frame, "c2")) throw new TypeError("Expected both motion.path controls");
    if (previous === -1 && (tick !== 0 || easing !== "linear" || controls))
      throw new RangeError("First motion.path frame must be linear at tick 0 without controls");
    if (controls) {
      offset(frame.c1);
      offset(frame.c2);
    }
    previous = tick;
  }
}

export const impactKeys = ["if", "fx", "status", "removeStatus", "resource", "heal", "extension"] as const;

/** The callback runs detached from the casting stack. Count both branches, even if mutually exclusive. */
function checkImpact(effects: readonly Immediate[], depth = 0): number {
  const limit = depth === 0 ? 8 : 16;
  if (!Array.isArray(effects) || effects.length < 1 || effects.length > limit)
    throw new RangeError("Expected 1.." + limit + " spawn.onDamage effects");
  let total = effects.length;
  for (const action of effects as readonly Immediate[]) {
    mapping(action);
    if ("if" in action) {
      if (depth >= 4) throw new RangeError("spawn.onDamage supports at most 4 nested conditions");
      mapping(action, ["if", "then", "else"]);
      if (typeof action.if !== "string" || !action.if.trim() || action.if.length > 512 || /\bvar\.object\./.test(action.if))
        throw new RangeError("Invalid spawn.onDamage condition");
      checkScope(action.if);
      total += checkImpact(action.then, depth + 1);
      if (action.else !== undefined) total += checkImpact(action.else, depth + 1);
      if (total > 16) throw new RangeError("Expanded spawn.onDamage exceeds 16 actions");
      continue;
    }
    const fields = Object.keys(action);
    if (fields.length !== 1 || !impactKeys.some(key => key === fields[0]))
      throw new TypeError("Unsupported spawn.onDamage action: " + fields.join(","));
    if ("extension" in action) {
      checkExtension(action.extension);
      for (const arg of Object.values(action.extension.args ?? {})) checkScope(arg);
    } else if ("fx" in action) {
      const fx = action.fx;
      const id = typeof fx === "string" ? fx : fx.id;
      identifier(id);
      if (typeof fx !== "string") {
        mapping(fx, ["id", "at"]);
        if (fx.at !== undefined && !["caster", "target", "origin"].includes(fx.at))
          throw new RangeError("Invalid spawn.onDamage FX anchor");
      }
      if (id === "tickstage:boundary") throw new RangeError("Boundary FX requires a zone");
    } else if ("heal" in action) {
      const heal = action.heal;
      if (typeof heal === "object") mapping(heal, ["amount", "target"]);
      const amount = typeof heal === "object" ? heal.amount : heal;
      operand(amount);
      checkScope(amount);
    } else if ("resource" in action) {
      mapping(action.resource, ["id", "target", "add", "consume"]);
      identifier(action.resource.id);
      const { add, consume } = action.resource;
      const amount = add ?? consume;
      if ((add === undefined) === (consume === undefined) || !Number.isFinite(amount) || !(amount! > 0))
        throw new RangeError("Expected one positive resource change");
    } else if ("status" in action || "removeStatus" in action) {
      const value = "status" in action ? action.status : action.removeStatus;
      if (typeof value !== "string") mapping(value, "status" in action ? ["id", "target", "stacks"] : ["id", "target"]);
      identifier(typeof value === "string" ? value : value.id);
    }
  }
  return total;
}

export function spawn(spec: ObjectSpawn) {
  mapping(spec, ["group", "lifetime", "initial", "verbs", "count", "motion", "onDamage"]);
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
  if (spec.motion !== undefined) checkMotion(spec.motion, spec.initial, verbs);
  if (Object.hasOwn(spec, "onDamage")) {
    if (!spec.motion || spec.motion.damage <= 0) throw new RangeError("spawn.onDamage requires positive motion.damage");
    checkImpact(spec.onDamage!);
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
