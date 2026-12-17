import assert from "node:assert/strict";
import { test } from "node:test";
import { frostCircle } from "../examples/skills.ts";
import { area, damage, fx, heal, serialize, zone, type ZoneShape } from "../src/index.ts";

test("frost circle previews its point and creates a timed cylinder there", () => {
  assert.deepEqual(JSON.parse(serialize(frostCircle)), {
    id: "frost_circle", name: "霜冻法阵", target: { type: "point", range: 16 },
    cast: { duration: "6t", fx: { id: "tickstage:guard_ring", at: "point" } },
    cooldown: "6s", cost: { mana: 15 },
    release: [
      { fx: { id: "lightning_arc", at: "point" } },
      { zone: {
        key: "frost_circle", at: "point", fx: "tickstage:boundary", shape: "cylinder", radius: 3, height: 4, limit: 8,
        duration: "3s", interval: "1s", onEnter: [{ status: "frost_bind" }],
        onPulse: [{ damage: { amount: "2 + caster.attack * 0.5", type: "magic" } }],
      } },
    ],
  });
});

test("point selectors preserve shape and anchor without treating the point as an actor", () => {
  const shapes: ZoneShape[] = [
    { radius: 4 }, { shape: "sphere", radius: 3 },
    { shape: "cylinder", radius: 2, height: 4 }, { shape: "box", width: 3, height: 2, depth: 5 },
  ];
  for (const shape of shapes) {
    const release = [
      fx("lightning_arc", "point"),
      area({ ...shape, at: "point", effects: [damage(2)] }),
      zone({ ...shape, at: "point", target: "party", duration: "2s", interval: "1s", onPulse: [heal(1, "target")] }),
    ];
    const skill = { id: "field", target: "point", release } as const;
    assert.deepEqual(JSON.parse(serialize(skill)), skill);
  }
  for (const range of [NaN, Infinity, 0, 65]) {
    assert.throws(() => serialize({ ...frostCircle, target: { type: "point", range } }), /target range/);
  }
});

test("a point cannot anchor directional shapes, even in literal actions", () => {
  for (const shape of [
    { shape: "sector", radius: 3, angle: 90, height: 2 },
    { shape: "cone", length: 3, radius: 2 }, { shape: "capsule", length: 3, radius: 2 },
  ] as const) {
    const spec = { ...shape, at: "point", effects: [damage(1)] } as const;
    // @ts-expect-error point areas require a sphere, cylinder or box
    assert.throws(() => area(spec), /sphere, cylinder or box/);
    // @ts-expect-error raw actions are validated during serialization
    assert.throws(() => serialize({ ...frostCircle, release: [{ area: spec }] }), /sphere, cylinder or box/);
  }
});

function invalidTypes() {
  // @ts-expect-error a location cannot receive healing
  heal(4, "point");
}
