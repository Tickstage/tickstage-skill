import { test } from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { compilePacks } from "../src/index.ts";
import { eclipse } from "../examples/eclipse.ts";

test("eclipse distribution matches its standalone API-only SDK pack", () => {
  const files = compilePacks([eclipse]);
  assert.equal(Object.keys(files).length, 13);
  for (const [path, body] of Object.entries(files)) {
    const file = new URL("../../examples/" + path.slice("packs/".length), import.meta.url);
    assert.equal(readFileSync(file, "utf8"), body);
  }
  assert.throws(() => compilePacks([{ ...eclipse, bindings: [
    { trigger: "right_click", material: "STICK", skill: "eclipse:moon_well" },
  ] }]), /API-only/);
});
