import assert from "node:assert/strict";
import { test } from "node:test";
import {
  and, area, at, call, compare, damage, dash, defineSkill, delay, fx, heal, knockback, not, or, projectile, pull,
  removeStatus, repeat, resource, sequence, serialize, status, timeline, when, zone,
} from "../src/index.ts";
import { chainLightning, swordRain } from "../examples/skills.ts";

test("examples produce deterministic YAML-compatible JSON and reusable groups", () => {
  assert.deepEqual(JSON.parse(serialize(chainLightning)), chainLightning);
  assert.equal(serialize(swordRain()), serialize(swordRain(3)));
  const actions = swordRain(2).release;
  assert.equal(actions.length, 3);
  assert.deepEqual(actions[0], timeline(at("hit", area({ radius: 3, limit: 5, effects: [damage("caster.attack * 0.5")] }))));
  assert.deepEqual(actions.slice(1).map(a => "repeat" in a && a.repeat.count), [3, 3]);
  assert.notDeepEqual(actions[1], actions[2]);
  assert.throws(() => swordRain(0));
});

test("immediate action builders retain nested effects and targeting", () => {
  const hit = damage("caster.attack", { lifeSteal: 0.2, onDamage: [heal(1), fx("spark")] });
  const effects = [status({ id: "ember", stacks: 2 }), hit, removeStatus("ember")];
  const skill = defineSkill({
    id: "burn",
    release: sequence(effects, delay("2t"), resource({ id: "mana", consume: 4 }), heal(2, "target")),
  });
  assert.deepEqual(JSON.parse(serialize(skill)).release, [
    { status: { id: "ember", stacks: 2 } },
    { damage: { amount: "caster.attack", lifeSteal: 0.2, onDamage: [{ heal: 1 }, { fx: "spark" }] } },
    { removeStatus: "ember" }, { delay: "2t" }, { resource: { id: "mana", consume: 4 } },
    { heal: { amount: 2, target: "target" } },
  ]);
  assert.equal(effects.length, 3);
  assert.throws(() => damage(1, { lifeSteal: 1.1 }));
});

test("comparisons preserve grouping and cannot accept executable expressions", () => {
  const a = compare("caster.attack * (2 + 3)", ">=", "-target.health");
  const b = compare("target.health", "!=", 0);
  assert.equal(or(a, not(b)), "(caster.attack * (2 + 3) >= -target.health) || (!(target.health != 0))");
  assert.deepEqual(when(and(a, b), [damage(2)], [damage(1)]),
    { if: and(a, b), then: [{ damage: 2 }], else: [{ damage: 1 }] });
  for (const input of ["", "1 || true", "0 > 1", "caster.a()", "1e3", "a", "()", "(1", "2 +", "1 2", NaN, Infinity])
    assert.throws(() => compare(input, "==", 2));
  assert.throws(() => compare("1".repeat(256), "==", "1".repeat(256)));
  assert.throws(() => when(a, []));
  assert.throws(() => {
    let deep = a;
    for (let i = 0; i < 13; i++) deep = not(deep);
  });
});

test("serialization rejects silent JSON coercions and oversized files", () => {
  for (const value of [NaN, Infinity, 1e-10]) {
    assert.throws(() => serialize({ id: "bad", release: [damage(value)] }));
  }
  assert.throws(() => serialize({ id: "bad", release: [] }));
  assert.throws(() => serialize({ id: "bad", release: [damage("1".repeat(65_536))] }));
});

test("fragment calls serialize by name in release and nested effects", () => {
  const skill = defineSkill({
    id: "storm",
    fragments: { burst: [damage(5), fx("lightning_arc")] },
    release: [call("burst"), repeat(2, "1t", [call("burst")])],
  });
  const output = JSON.parse(serialize(skill));
  assert.deepEqual(output.fragments.burst, [{ damage: 5 }, { fx: "lightning_arc" }]);
  assert.deepEqual(output.release[0], { call: "burst" });
  assert.deepEqual(output.release[1].repeat.effects, [{ call: "burst" }]);
});

test("zone accepts independent event groups and rejects empty groups", () => {
  const spec = { radius: 4, duration: "6s", interval: "1s", onPulse: [damage(1)] } as const;
  assert.deepEqual(zone(spec), { zone: spec });
  assert.throws(() => zone({ ...spec, onExit: [] }));
});

test("charge and recovery remain separate from cast duration and cooldown", () => {
  const skill = defineSkill({
    id: "power_shot", cast: { duration: "2t" }, cooldown: "5s",
    charge: { min: "0.1s", max: "2s", maxScale: 2.5 },
    recovery: { duration: "6t" }, release: [damage(8)],
  });
  assert.deepEqual(JSON.parse(serialize(skill)), skill);
  assert.throws(() => serialize({ ...skill, charge: { max: "1s", maxScale: NaN } }));
});

test("motion helpers preserve short and structured forms and check distances", () => {
  const move = { distance: 5, duration: "4t", easing: "easeInOut" } as const;
  const skill = defineSkill({
    id: "move",
    release: [dash(3), timeline(at("4t", dash(move))), repeat(2, "1t", [pull(1)]), area({ radius: 4, effects: [knockback(move)] })],
  });
  const { release } = JSON.parse(serialize(skill));
  assert.deepEqual(release[0], { dash: 3 });
  assert.deepEqual(release[1].timeline[0].effects, [{ dash: move }]);
  assert.deepEqual(release[2].repeat.effects, [{ pull: 1 }]);
  assert.deepEqual(release[3].area.effects, [{ knockback: move }]);
  for (const invalid of [NaN, Infinity, -1, 0, 32.01]) {
    assert.throws(() => dash(invalid));
    assert.throws(() => knockback({ distance: invalid }));
    assert.throws(() => pull(invalid));
  }
});

// Compiled by tsc only. A widening of the public action types breaks these expectations.
function invalidTypes() {
  // @ts-expect-error dash is not a repeat effect
  repeat(2, "1s", [dash(2)]);
  // @ts-expect-error per-target hits cannot move the caster
  damage(1, { onDamage: [dash(2)] });
  // @ts-expect-error structured motion requires a distance
  pull({ duration: "1s" });
  // @ts-expect-error only supported easing names are accepted
  knockback({ distance: 3, easing: "smooth" });
  // @ts-expect-error charge requires a maximum duration
  defineSkill({ id: "bad", charge: { min: "2t" }, release: [damage(1)] });
  // @ts-expect-error recovery requires a duration with units
  defineSkill({ id: "bad", recovery: { duration: 2 }, release: [damage(1)] });
  // @ts-expect-error maxScale is numeric
  defineSkill({ id: "bad", charge: { max: "1s", maxScale: "2" }, release: [damage(1)] });
  const timing = { duration: "6s", interval: "1s" } as const;
  // @ts-expect-error a zone must declare an event
  zone({ ...timing, radius: 4 });
  // @ts-expect-error zones do not support cones
  zone({ ...timing, shape: "cone", length: 2, radius: 4, onPulse: [damage(1)] });
  // @ts-expect-error zone events only support immediate effects
  zone({ ...timing, radius: 4, onPulse: [delay("1t")] });
  // @ts-expect-error zones are release-only
  at("hit", zone({ ...timing, radius: 4, onEnter: [damage(1)] }));
  // @ts-expect-error branches accept immediate effects only
  when(compare(1, "==", 1), [delay("1s")]);
  // @ts-expect-error no raw conditions
  when("true", [damage(1)]);
  // @ts-expect-error exactly one resource operation
  resource({ id: "mana", add: 2, consume: 4 });
  // @ts-expect-error repeat cannot create area actions
  repeat(2, "1s", [area({ radius: 1, effects: [damage(1)] })]);
  // @ts-expect-error no recursive projectile launch
  projectile({ speed: 1, range: 2, onHit: [projectile({ speed: 1, range: 2, onHit: [damage(1)] })] });
  // @ts-expect-error sectors require a full angle
  area({ shape: "sector", radius: 1, height: 2, effects: [damage(1)] });
}
