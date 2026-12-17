import { operand } from "./condition.ts";
import type { Extension } from "./types.ts";
import { identifier } from "./validation.ts";

function mapping(value: unknown): asserts value is Record<string, unknown> {
  if (typeof value !== "object" || value === null ||
      (Object.getPrototypeOf(value) !== Object.prototype && Object.getPrototypeOf(value) !== null)) {
    throw new TypeError("Expected an extension mapping");
  }
}

function checkId(id: unknown): asserts id is string {
  if (typeof id !== "string" || !id.includes(":")) throw new RangeError("Expected a namespaced extension id");
  identifier(id);
}

function checkNames(args: readonly string[], options: readonly string[]) {
  if (args.length + options.length > 16) throw new RangeError("Expected at most 16 extension arguments and options");
  const names = new Set<string>();
  for (const name of [...args, ...options]) {
    identifier(name);
    if (name.includes(":")) throw new RangeError("Expected an unqualified extension key");
    if (names.has(name)) throw new RangeError("Duplicate extension key " + name);
    names.add(name);
  }
}

export function checkExtension(spec: Extension) {
  mapping(spec);
  if (Object.keys(spec).some(key => key !== "id" && key !== "args" && key !== "options")) {
    throw new RangeError("Unknown extension field");
  }
  checkId(spec.id);
  if (Object.hasOwn(spec, "args")) mapping(spec.args);
  if (Object.hasOwn(spec, "options")) mapping(spec.options);
  const { args = {}, options = {} } = spec;
  checkNames(Object.keys(args), Object.keys(options));
  for (const value of Object.values(args)) {
    // Unlike a comparison, the original formula is exported without trimming.
    if (typeof value === "string" && value.length > 256) throw new RangeError("Formula exceeds 256 characters");
    operand(value);
  }
  for (const value of Object.values(options)) {
    if (typeof value !== "string" || !value.trim() || value.length > 128 || /\p{Cc}/u.test(value)) {
      throw new RangeError("Expected a nonblank extension option of at most 128 characters without control characters");
    }
  }
}

/** Run a plugin action on the current recipient. Java validates target scope after expanding fragments. */
export function extension(spec: Extension) {
  checkExtension(spec);
  return { extension: spec };
}

function fields(value: unknown, keys: readonly string[]): asserts value is Record<string, unknown> {
  mapping(value);
  if (Object.keys(value).length !== keys.length || keys.some(key => !Object.hasOwn(value, key))) {
    throw new TypeError("Expected exactly these action snapshot fields: " + keys.join(", "));
  }
}

function match(id: string, group: string, expected: readonly string[], actual: object) {
  if (Object.keys(actual).length !== expected.length || expected.some(key => !Object.hasOwn(actual, key))) {
    throw new RangeError(`Expected ${id} ${group} [${expected.join(", ")}], received [${Object.keys(actual).join(", ")}]`);
  }
}

/** Read a version 1 action snapshot once and return an extension builder that enforces its signatures. */
export function createExtensionFactory(snapshot: unknown): typeof extension {
  fields(snapshot, ["version", "actions"]);
  if (snapshot.version !== 1 || !Array.isArray(snapshot.actions)) {
    throw new TypeError("Expected a version 1 snapshot with an actions array");
  }
  const signatures = new Map<string, { args: string[]; options: string[] }>();
  for (const action of snapshot.actions) {
    fields(action, ["id", "args", "options"]);
    const { id, args, options } = action;
    checkId(id);
    if (signatures.has(id)) throw new RangeError("Duplicate extension id " + id);
    if (!Array.isArray(args) || !Array.isArray(options)) throw new TypeError("Expected args and options arrays for " + id);
    checkNames(args, options);
    signatures.set(id, { args: [...args], options: [...options] });
  }
  return spec => {
    const action = extension(spec);
    const signature = signatures.get(spec.id);
    if (!signature) throw new RangeError("Unknown extension id " + spec.id);
    match(spec.id, "args", signature.args, spec.args ?? {});
    match(spec.id, "options", signature.options, spec.options ?? {});
    return action;
  };
}
