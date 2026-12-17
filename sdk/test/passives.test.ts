import assert from "node:assert/strict";
import { test } from "node:test";
import { definePassives, serializePassives } from "../src/index.ts";

const thorns = { id: "armor:thorns", trigger: "damaged", skill: "ember_mark" } as const;

test("passives preserve declaration order and allow repeated triggers", () => {
  assert.deepEqual(JSON.parse(serializePassives([])), []);
  const passives = definePassives([
    thorns,
    { id: "blade", trigger: "melee_hit", skill: "sword:arc" },
    { id: "shield", trigger: "damaged", skill: "ward" },
  ]);
  assert.deepEqual(JSON.parse(serializePassives(passives)), passives);
});

test("passive ids must be unique across triggers and the list is bounded", () => {
  const full = Array.from({ length: 64 }, (_, i) => ({ ...thorns, id: "hit" + i }));
  assert.equal(definePassives(full).length, 64);
  assert.throws(() => serializePassives([...full, thorns]), /64/);
  assert.throws(() => definePassives([thorns, { ...thorns, trigger: "melee_hit" }]), /Duplicate passive/);
  assert.throws(() => definePassives([{ ...thorns, skill: "bad name" }]));
  assert.throws(() => serializePassives([{ ...thorns, id: "Bad" }]));
  // @ts-expect-error unknown triggers must fail at compile time and in plain JavaScript
  assert.throws(() => definePassives([{ ...thorns, trigger: "hit" }]), /melee_hit/);
});
