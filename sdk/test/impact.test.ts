import assert from "node:assert/strict";
import { test } from "node:test";
import { area, call, compare, damage, defineSkill, projectile, serialize, stacks, zone } from "../src/index.ts";

test("impact selectors round-trip through local fragments and keep the collision point", () => {
  const atHit = { at: "point", target: "mob_players", radius: 4, sort: "lowestHealth", where: compare(stacks("ember"), ">=", 1), limit: 2 } as const;
  const splash = area({ ...atHit, effects: [damage(3)] });
  const field = zone({ ...atHit, duration: "20t", interval: "4t", onExpire: [damage(5)] });
  const skill = defineSkill({
    id: "volley", target: { type: "mob_player", range: 20 },
    fragments: { shatter: [splash, field] },
    release: [
      projectile({ target: "mob_players", speed: 20, range: 20, onHit: [call("shatter")] }),
      projectile({ target: "mob_players", speed: 20, range: 20, onHit: [splash, field] }),
    ],
  });
  assert.deepEqual(JSON.parse(serialize(skill)), skill);
});

test("invalid selector and non-impact anchors are rejected before serialization", () => {
  const plain = { at: "point", radius: 3, effects: [damage(4)] } as const;
  assert.throws(() => area({ ...plain, sort: "random" as never }), /sort/);
  assert.throws(() => area({ ...plain, where: "" as never }), /where/);
  assert.throws(() => projectile({ speed: 20, range: 8, onHit: [{ area: { ...plain, at: "caster" as never } }] }), /point/);
});
