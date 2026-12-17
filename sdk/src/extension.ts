import { operand } from "./condition.ts";
import type { Extension } from "./types.ts";
import { identifier } from "./validation.ts";

function mapping(value: unknown) {
  if (typeof value !== "object" || value === null ||
      (Object.getPrototypeOf(value) !== Object.prototype && Object.getPrototypeOf(value) !== null)) {
    throw new TypeError("Expected an extension mapping");
  }
}

export function checkExtension(spec: Extension) {
  mapping(spec);
  if (Object.keys(spec).some(key => key !== "id" && key !== "args" && key !== "options")) {
    throw new RangeError("Unknown extension field");
  }
  identifier(spec.id);
  if (!spec.id.includes(":")) throw new RangeError("Expected a namespaced extension id");
  if (Object.hasOwn(spec, "args")) mapping(spec.args);
  if (Object.hasOwn(spec, "options")) mapping(spec.options);
  const args = Object.entries(spec.args ?? {});
  const options = Object.entries(spec.options ?? {});
  if (args.length + options.length > 16) throw new RangeError("Expected at most 16 extension arguments and options");
  const names = new Set<string>();
  for (const [name] of [...args, ...options]) {
    identifier(name);
    if (name.includes(":")) throw new RangeError("Expected an unqualified extension key");
    if (names.has(name)) throw new RangeError("Duplicate extension key " + name);
    names.add(name);
  }
  for (const [, value] of args) {
    // Unlike a comparison, the original formula is exported without trimming.
    if (typeof value === "string" && value.length > 256) throw new RangeError("Formula exceeds 256 characters");
    operand(value);
  }
  for (const [, value] of options) {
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
