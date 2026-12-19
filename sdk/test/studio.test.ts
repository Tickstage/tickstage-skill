import { test } from "node:test";
import assert from "node:assert/strict";
import { add, fx, objectGroup, set, studioTrack, zone } from "../src/index.ts";
import { prismCombo, prismSteps } from "../examples/studio-blades.ts";

test("Studio cues lower to regular fx actions without changing group admission order", () => {
  const group = objectGroup({ id: "demo:shards", verbs: { attack: "seek" } });
  const skill = group.command("attack", {
    id: "strike",
    before: [set("var.cast.x", 2)],
    studio: [
      { tick: 0, effect: "lantern", anchor: "caster" },
      { tick: 5, effect: "rune", anchor: "target" },
      { tick: 5, effect: "lantern", anchor: "origin" },
    ],
    after: [add("var.owner.strikes", 1)],
  });
  assert.ok(!Object.hasOwn(skill, "studio"));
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

test("Studio track refuses unsupported data instead of silently ignoring it", () => {
  const cue = { tick: 1, effect: "demo:lantern", anchor: "caster" } as const;
  assert.throws(() => studioTrack([]));
  assert.throws(() => studioTrack(Array(65).fill(cue)));
  for (const tick of [-1, 1.2, 72001, NaN]) assert.throws(() => studioTrack([{ ...cue, tick }]));
  for (const effect of ["bad key", "tickstage:boundary", "lightning_arc", "tickstage:guard_ring"])
    assert.throws(() => studioTrack([{ ...cue, effect }]));
  // @ts-expect-error particle instructions live in the Studio export
  assert.throws(() => studioTrack([{ ...cue, particle: "dust" }]));
  // @ts-expect-error object anchors have not been added to the engine
  assert.throws(() => studioTrack([{ ...cue, anchor: "object" }]));
});

test("one-shot particle IDs cannot masquerade as Studio assets or persistent zone visuals", () => {
  for (const name of ["aegis", "bloom", "solar", "thunder", "vortex", "wind"]) {
    const effect = "tickstage:" + name;
    assert.doesNotThrow(() => fx(effect));
    assert.throws(() => studioTrack([{ effect, tick: 0, anchor: "caster" }]), /Studio/);
    assert.throws(() => zone({ fx: effect, radius: 1, duration: "1s", interval: "1t",
      onPulse: [fx("lightning_arc")] }), /Studio/);
  }
});
