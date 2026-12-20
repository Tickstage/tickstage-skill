import { test } from "node:test";
import assert from "node:assert/strict";
import { add, at, fx, objectGroup, set, timeline, zone } from "../src/index.ts";
import { prismCombo, prismSteps } from "../examples/studio-blades.ts";

test("ordinary timelines follow group commands without changing admission order", () => {
  const group = objectGroup({ id: "demo:shards", verbs: { attack: "seek" } });
  const skill = group.command("attack", {
    id: "strike",
    before: [set("var.cast.x", 2)],
    after: [timeline(
      at("0t", fx("lantern", "caster")),
      at("5t", fx("rune", "target")),
      at("5t", fx("lantern", "origin")),
    ), add("var.owner.strikes", 1)],
  });
  assert.deepEqual(skill.release, [
    { set: { key: "var.cast.x", value: 2 } },
    { command: { group: group.group, verb: "attack" } },
    { timeline: [
      { at: "0t", effects: [{ fx: { id: "lantern", at: "caster" } }] },
      { at: "5t", effects: [{ fx: { id: "rune", at: "target" } }] },
      { at: "5t", effects: [{ fx: { id: "lantern", at: "origin" } }] },
    ] },
    { add: { key: "var.owner.strikes", value: 1 } },
  ]);
  assert.deepEqual(prismCombo.steps.map(s => s.skill), prismSteps.map(s => s.id));
});

test("one-shot particle IDs cannot masquerade as persistent zone visuals", () => {
  for (const name of ["aegis", "bloom", "solar", "thunder", "vortex", "wind"]) {
    const effect = "tickstage:" + name;
    assert.doesNotThrow(() => fx(effect));
    assert.throws(() => zone({ fx: effect, radius: 1, duration: "1s", interval: "1t",
      onPulse: [fx("lightning_arc")] }), /Studio/);
  }
});
