import { operand, param, type Formula } from "./condition.ts";
import type { Fragment, FragmentArgs, FragmentParams, FragmentRef, LocalFragment, Skill } from "./types.ts";
import { identifier } from "./validation.ts";

type RequiredKeys<P> = { [K in keyof P]: P[K] extends "required" ? K : never }[keyof P];
type Values<P> = { [K in RequiredKeys<P>]: Formula } & { [K in Exclude<keyof P, RequiredKeys<P>>]?: Formula };
type ArgumentsFor<F extends Fragment> = F extends { params: infer P }
  ? RequiredKeys<P> extends never ? [args?: Values<P>] : [args: Values<P>]
  : "params" extends keyof F ? [args?: FragmentArgs] : [];

export interface Scope {
  params?: FragmentParams | undefined;
  locals?: Skill["fragments"];
  shared?: ReadonlyMap<string, Fragment> | undefined;
}

function mapping(value: unknown): asserts value is Record<string, unknown> {
  if (typeof value !== "object" || value === null ||
      (Object.getPrototypeOf(value) !== Object.prototype && Object.getPrototypeOf(value) !== null)) {
    throw new TypeError("Expected a fragment mapping");
  }
}

// Static lookup IDs such as caster.resource(param.mana) are literals, never arguments.
export function checkScope(value: Formula, params?: FragmentParams, object = false) {
  if (typeof value === "string" && !object && value.includes("var.object.")) {
    const arithmetic = value.replace(/(?:caster|target)\.(?:stacks|resource)\s*\([^()]*\)/g, "");
    if (/\bvar\.object\./.test(arithmetic)) throw new RangeError("Object variables require spawn.onDamage");
  }
  if (typeof value !== "string" || !value.includes("param.")) return;
  for (const match of value.matchAll(/(?:caster|target)\.(?:stacks|resource)\s*\([^()]*\)|\bparam\.([\w.]*)/g)) {
    const name = match[1];
    if (name === undefined) continue;
    param(name);
    if (!params || !Object.hasOwn(params, name)) throw new RangeError("Unbound fragment parameter " + name);
  }
}

function checkValues(values: FragmentArgs, defaults: boolean) {
  mapping(values);
  const entries = Object.entries(values);
  if (entries.length < 1 || entries.length > 16) throw new RangeError("Expected 1..16 fragment parameters or arguments");
  for (const [name, value] of entries) {
    param(name);
    if (defaults && value === "required") continue;
    if (typeof value === "string" && value.length > 256) throw new RangeError("Formula exceeds 256 characters");
    operand(value);
    if (defaults) checkScope(value);
  }
}

export function localDefinition(value: LocalFragment): Omit<Fragment, "id"> {
  if ("effects" in value) return value;
  if (!Array.isArray(value)) throw new TypeError("Expected a local action list or { params, effects }");
  return { effects: value };
}

export function checkDefinition(definition: Omit<Fragment, "id">, local = false) {
  mapping(definition);
  if (Object.keys(definition).some(key => key !== "params" && key !== "effects" && (local || key !== "id"))) {
    throw new RangeError("Unknown fragment field");
  }
  if (local || Object.hasOwn(definition, "params")) checkValues(definition.params!, true);
  if (!Array.isArray(definition.effects) || definition.effects.length < 1 || definition.effects.length > 64) {
    throw new RangeError("Expected 1..64 fragment actions");
  }
}

function checkSignature(id: string, params: FragmentParams = {}, args: FragmentArgs = {}) {
  for (const key of Object.keys(args)) {
    if (!Object.hasOwn(params, key)) throw new RangeError("Unknown argument " + key + " for " + id);
  }
  for (const [key, value] of Object.entries(params)) {
    if (value === "required" && !Object.hasOwn(args, key)) throw new RangeError("Missing argument " + key + " for " + id);
  }
}

export function checkReference(ref: FragmentRef, local: boolean, scope: Scope) {
  if (typeof ref !== "string") {
    mapping(ref);
    if (Object.keys(ref).some(key => key !== "id" && key !== "args")) throw new RangeError("Unknown reference field");
    if (Object.hasOwn(ref, "args")) {
      checkValues(ref.args!, false);
      for (const value of Object.values(ref.args!)) checkScope(value, scope.params);
    }
  }
  const { id, args } = typeof ref === "string" ? { id: ref } : ref;
  identifier(id);
  if (local) {
    if (!scope.locals || !Object.hasOwn(scope.locals, id)) throw new RangeError("Unknown local fragment " + id);
    const definition = scope.locals[id];
    checkSignature(id, "effects" in definition ? definition.params : undefined, args);
  } else {
    // A separately distributed library may supply the definition at link time.
    const definition = scope.shared?.get(id);
    if (definition) checkSignature(id, definition.params, args);
  }
}

function reference(id: string, args?: FragmentArgs): FragmentRef {
  identifier(id);
  if (args === undefined) return id;
  checkValues(args, false);
  return { id, args };
}

/** Inline a skill-local fragment. Formulas in args use the caller's parameters. */
export function call(id: string): { call: string };
export function call(id: string, args: FragmentArgs): { call: { id: string; args: FragmentArgs } };
export function call(id: string, args?: FragmentArgs) {
  return { call: reference(id, args) };
}

/** Pass a defineFragment result instead of an ID for compile-time argument checking. */
export function use(id: string): { use: string };
export function use(id: string, args: FragmentArgs): { use: { id: string; args: FragmentArgs } };
export function use<const F extends Fragment>(fragment: F, ...args: ArgumentsFor<NoInfer<F>>): { use: FragmentRef };
export function use(fragment: string | Fragment, args?: FragmentArgs) {
  if (typeof fragment === "string") return { use: reference(fragment, args) };
  const ref = reference(fragment.id, args);
  checkSignature(fragment.id, fragment.params, args);
  return { use: ref };
}
