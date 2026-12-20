import assert from "node:assert/strict";
import { test } from "node:test";
import { area, at, compare, damage, defineSkill, projectile, repeat, serialize, telegraph, timeline, when, zone } from "../src/index.ts";

test("atomic PvE shapes and explicit projectile modes survive nesting", () => {
  const shape = { at: "caster", shape: "sector", radius: 12, height: 4, angle: 90 } as const;
  const wing = area({ ...shape, target: "mob_players", effects: [damage(3)] });
  const skill = defineSkill({
    id: "wing", target: "aim", release: [
      timeline(at("0t", telegraph(shape)), at("8t", wing)),
      repeat(2, "3t", [wing]),
      projectile({ target: "mob_players", range: 12, speed: 10, onHit: [damage(2)] }),
    ],
  });
  assert.deepEqual(JSON.parse(serialize(skill)), skill);
  assert.throws(() => telegraph({ ...shape, angle: 361 }));
  const riposte = defineSkill({ id: "riposte", target: { type: "mob_player", range: 12 }, release: [damage(5)] });
  assert.deepEqual(JSON.parse(serialize(riposte)), riposte);
});

test("resolve selection and count are explicit and bounded", () => {
  const config = { at: "point", target: "mob_players", radius: 3, duration: "80t", interval: "2t", limit: 8 } as const;
  const onResolve = {
    min: 2, members: [when(compare("zone.count", ">=", 2), [damage("36 / zone.count")])],
    otherwise: { at: "point", target: "mob_players", radius: 16, effects: [damage(45)] },
  } as const;
  const value = zone({ ...config, onResolve });
  assert.deepEqual(JSON.parse(serialize({ id: "circle", target: "point", release: [value] })).release, [value]);
  for (const min of [0, 1.5, 9]) assert.throws(() => zone({ ...config, onResolve: { ...onResolve, min } }));
  assert.throws(() => zone({ ...config, onResolve: { ...onResolve, otherwise: { ...onResolve.otherwise, target: "enemies" } } }));
});
