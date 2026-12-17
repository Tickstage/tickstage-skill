import assert from "node:assert/strict";
import { test } from "node:test";
import { compilePack } from "../src/index.ts";
import {
  previewHtml, previewSkill, type Mesh, type Pose, type PreviewOptions, type SkillPreview,
} from "../src/preview.ts";
import { emberblade } from "../examples/emberblade-pack.ts";
import { frostLantern, runeCrystal } from "../examples/skills.ts";

test("the Node entry rejects ambiguous schedules and lossy arguments before launching Java", async () => {
  const base = { skill: "emberblade:flare" };
  // @ts-expect-error the two actions are mutually exclusive for one replay
  await assert.rejects(previewSkill(emberblade, { ...base, release: 0, interrupt: 2 }), /release or interrupt/);
  for (const invalid of [
    { seed: Number.MAX_SAFE_INTEGER + 1 }, { ticks: 0.5 }, { distance: NaN },
    { caster: { attack: Infinity } }, { resources: { "emberblade:heat": NaN } },
  ]) {
    await assert.rejects(previewHtml(emberblade, { ...base, ...invalid }), /Invalid preview/);
  }
  await assert.rejects(previewSkill(emberblade, { skill: "--pack" }), /identifier/);
  await assert.rejects(previewHtml({ skills: [] }, base), /at least one skill/);
});

test("combo previews require only positive strictly increasing follow-up ticks", async () => {
  const combo = "emberblade:assault";
  for (const press of [[], [0], [-1], [1.5], [5, 5], [6, 5], [NaN], [Infinity], [Number.MAX_SAFE_INTEGER + 1]]) {
    await assert.rejects(previewSkill(emberblade, { combo, press }), /press ticks/);
  }
  // @ts-expect-error the first press is implicit but subsequent press ticks are required
  await assert.rejects(previewSkill(emberblade, { combo }), /press ticks/);
  // @ts-expect-error the single-skill and combo selectors cannot be combined
  await assert.rejects(previewHtml(emberblade, { combo, press: [8], skill: "emberblade:rush" }), /skill or combo/);
  // @ts-expect-error a single skill never accepts combo inputs
  await assert.rejects(previewHtml(emberblade, { skill: "emberblade:rush", press: [8] }), /press ticks/);
  await assert.rejects(previewHtml(emberblade, { combo: "Bad", press: [8] }), /identifier/);
});

test("the Studio example attaches its imported playback to the full zone", () => {
  const pack = compilePack({ skills: [runeCrystal] });
  const skill = JSON.parse(pack["skills/rune_crystal_strike.yml"]);
  const field = skill.release.find((action: { zone?: unknown }) => action.zone).zone;
  assert.equal(field.fx, "rune_crystal");
  assert.ok(field.onEnter.length && field.onPulse.length && field.onExpire.length);
});

test("the fixed lantern spans its full 80-tick Studio animation with four healing pulses", () => {
  const pack = compilePack({ skills: [frostLantern] });
  const skill = JSON.parse(pack["skills/frost_lantern_ward.yml"]);
  assert.equal(skill.target.type, "point");
  const { zone } = skill.release[0];
  assert.equal(zone.fx, "frost_lantern");
  assert.equal(zone.at, "point");
  assert.equal(zone.duration, "84t");
  assert.equal(zone.interval, "1s");
  assert.ok(zone.onPulse[0].damage.lifeSteal > 0);
});

function previewTypes(trace: SkillPreview) {
  const options: PreviewOptions = { skill: frostLantern.id, resourcePack: "resourcepack.zip", packSha1: "0".repeat(40) };
  const actorYaw: number | undefined = trace.frames[0].actors[0].yaw;
  const eventYaw: number | undefined = trace.events[0].yaw;
  if (!trace.scene) return;
  const { assets, frames } = trace.scene;
  const pose: Pose = frames[0][0];
  const mesh: Mesh = assets.models[pose.model][0];
  const texture: string = assets.textures[mesh.texture];
  const quaternion: [number, number, number, number] = pose.rotation;
  const position: [number, number, number] = pose.position;
  const data: number[] = mesh.vertices;
  // @ts-expect-error rotations need all four quaternion components
  pose.rotation = [0, 1, 0];
  // @ts-expect-error the resource pack is a filesystem path
  options.resourcePack = 42;
}

function invalidTypes() {
  // @ts-expect-error each invocation selects one skill or combo
  const missing: PreviewOptions = { ticks: 5 };
  // @ts-expect-error use numeric balances
  previewSkill(emberblade, { skill: "emberblade:flare", resources: { "emberblade:heat": "100" } });
}
