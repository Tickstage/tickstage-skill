import assert from "node:assert/strict";
import { test } from "node:test";
import { compilePacks, damage, type NamedSkillPack } from "../src/index.ts";

const base = { id: "base", skills: [], resources: { "base:mana": { max: 10 } } } satisfies NamedSkillPack;
const fire = { id: "fire", depends: ["base"], namespaces: ["ember"],
  skills: [{ id: "ember:spark", cost: { "base:mana": 1 }, release: [damage(2)] }],
  displays: { groups: [{ group: "ember:flare", item: "BLAZE_POWDER" }] },
} satisfies NamedSkillPack;

test("named packs generate isolated directories in dependency order with display metadata", () => {
  const files = compilePacks([fire, base]);
  assert.ok(Object.isFrozen(files));
  assert.deepEqual(Object.keys(files), [
    "packs/base/pack.yml", "packs/base/resources.yml",
    "packs/fire/pack.yml", "packs/fire/displays.yml", "packs/fire/skills/ember~spark.yml",
  ]);
  assert.deepEqual(JSON.parse(files["packs/base/pack.yml"]), { id: "base" });
  assert.deepEqual(JSON.parse(files["packs/fire/pack.yml"]), { id: "fire", namespaces: ["ember"], depends: ["base"] });
  assert.deepEqual(JSON.parse(files["packs/fire/displays.yml"]), fire.displays);
  assert.deepEqual(JSON.parse(files["packs/fire/skills/ember~spark.yml"]), fire.skills[0]);
});

test("reject invalid paths, duplicate namespaces and inconsistent dependency graphs", () => {
  for (const id of ["", "../escape", "bad.name", "Bad", "a".repeat(33), "a/b", "a:b"])
    assert.throws(() => compilePacks([{ id, skills: [] }]));
  assert.throws(() => compilePacks([base, base]), /Duplicate pack/);
  assert.throws(() => compilePacks([fire]), /Missing dependency/);
  assert.throws(() => compilePacks([fire, { ...base, depends: ["fire"] }]), /Cyclic/);
  assert.throws(() => compilePacks([base, { ...fire, depends: ["base", "base"] }]), /Duplicate/);
  assert.throws(() => compilePacks([base, { id: "other", namespaces: ["base"], skills: [] }]), /namespace/);
  assert.throws(() => compilePacks([{ id: "one", namespaces: [], skills: [] }]), /namespace/);
});

test("pack ownership covers definitions, object commands, named zones and displays", () => {
  const invalid: Partial<NamedSkillPack>[] = [
    { skills: [{ id: "spark", release: [damage(2)] }] },
    { skills: [{ id: "ember:spark", release: [{ command: { group: "base:bad", verb: "go" } }] }] },
    { skills: [{ id: "ember:spark", release: [{ endZone: "base:bad" }] }] },
    { resources: { "base:mana": { max: 1 } } },
    { displays: { groups: [{ group: "base:bad" }] } },
    { statuses: [{ id: "base:bad", duration: "10t" }] },
  ];
  for (const change of invalid) assert.throws(() => compilePacks([base, { ...fire, ...change }]), /namespaces/);
});
