import { test } from "node:test";
import assert from "node:assert/strict";
import { compilePack, motionPath, type MotionSegment } from "../src/index.ts";
import { astralSkills } from "../examples/astral.ts";

test("motionPath converts durations and relative control points to current native frames", () => {
  const origin: [number, number, number] = [1, 2, 3];
  const delta: [number, number, number] = [1, 0, 2];
  const path = motionPath(origin,
    { ticks: 5, to: [3, 4, 2], easing: "easeOut" },
    { hold: 3 },
    { ticks: 4, by: delta, curve: [[1, 1, 1], [1, 0, 1]] },
    { ticks: 8, loop: true, curve: [[1, 0, 0], [2, 3, 4]], easing: "easeInOut" });
  origin[0] = delta[2] = 10;
  assert.deepEqual(path, [
    { tick: 0, local: [1, 2, 3] },
    { tick: 5, local: [3, 4, 2], easing: "easeOut" },
    { tick: 8, local: [3, 4, 2] },
    { tick: 12, local: [4, 4, 4], easing: "linear", c1: [4, 5, 3], c2: [4, 4, 3] },
    { tick: 20, local: [1, 2, 3], c1: [1, 0, 0], c2: [2, 3, 4], easing: "easeInOut" },
  ]);
});

test("motionPath bounds tick arithmetic, local translations and path size before export", () => {
  const build = (...segments: unknown[]) => motionPath([12, 0, 0], ...segments as MotionSegment[]);
  const hold = { hold: 1 };
  assert.equal(build(...Array(63).fill(hold)).length, 64);
  assert.equal(build({ hold: 72000 })[1].tick, 72000);
  assert.throws(() => build());
  assert.throws(() => build(...Array(64).fill(hold)));
  assert.throws(() => build({ hold: 72000 }, hold));
  assert.throws(() => build({ loop: true, ticks: 3 }, hold));
  for (const bad of [
    { hold: 1.5 }, { hold: 0 }, { hold: 2, ticks: 4 }, { loop: false, ticks: 1 },
    { ticks: 1, to: [0, 2, 1], by: [1, 2, 3] }, { ticks: 1, to: [0, 0, NaN] },
    { ticks: 1, by: [1, 0, 0] }, { ticks: 1, to: [0, 0, 1], easing: "bad" },
    { ticks: 1, to: [0, 0, 1], curve: [[1, 1, 1]] },
    { ticks: 1, by: [0, 0, 1], curve: [[1, 0, 0], [0, 1, 1]] },
  ]) assert.throws(() => build(bad));
});

test("the astral example exports a closed 72-tick orbit and three independent commands", () => {
  const files = compilePack({ skills: astralSkills });
  const get = (name: string) => JSON.parse(files["skills/astral~" + name + ".yml"]);
  const summon = get("rise").release[0].spawn;
  assert.equal(summon.count, 8);
  assert.equal(summon.maxTargets, 3);
  const frames = summon.motion.path;
  assert.deepEqual(frames.map((f: { tick: number }) => f.tick), [0, 14, 30, 35, 51, 72]);
  assert.deepEqual(frames[0].local, frames.at(-1).local);
  for (const verb of ["burst", "recall", "watch"])
    assert.deepEqual(get(verb).release[0].command, { group: "astral:halo", verb });
  assert.deepEqual(get("burst").target, { type: "enemy", range: 28 });
});
