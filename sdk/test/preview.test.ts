import assert from "node:assert/strict";
import { test } from "node:test";
import { compilePack } from "../src/index.ts";
import { previewHtml, previewSkill, type PreviewOptions } from "../src/preview.ts";
import { emberblade } from "../examples/emberblade-pack.ts";
import { runeCrystal } from "../examples/skills.ts";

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

test("the Studio example attaches its imported playback to the full zone", () => {
  const pack = compilePack({ skills: [runeCrystal] });
  const skill = JSON.parse(pack["skills/rune_crystal_strike.yml"]);
  const field = skill.release.find((action: { zone?: unknown }) => action.zone).zone;
  assert.equal(field.fx, "rune_crystal");
  assert.ok(field.onEnter.length && field.onPulse.length && field.onExpire.length);
});

function invalidTypes() {
  // @ts-expect-error each invocation selects one skill
  const missing: PreviewOptions = { ticks: 5 };
  // @ts-expect-error use numeric balances
  previewSkill(emberblade, { skill: "emberblade:flare", resources: { "emberblade:heat": "100" } });
}
