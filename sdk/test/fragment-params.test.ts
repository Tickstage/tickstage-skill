import assert from "node:assert/strict";
import { test } from "node:test";
import {
  area, at, balance, call, chain, compare, compilePack, damage, defineFragment, defineSkill, defineStatus,
  extension, heal, param, projectile, repeat, resource, serializeFragment, stacks, status, timeline, use, when,
  zone, type Action, type Fragment, type FragmentArgs, type Immediate, type LocalFragment,
} from "../src/index.ts";

const hit = defineFragment({
  id: "fire:hit", params: { base: "required", power: "caster.attack * skill.level" },
  effects: [when(compare(param("power"), ">", 0), [
    damage("param.base + param.power", { onDamage: [heal("-param.base")] }),
    extension({ id: "fire:glow", args: { amount: param("power") }, options: { color: "param.color" } }),
  ])],
});

test("typed fragments preserve parameter names and references without expansion", () => {
  const base: "required" = hit.params.base;
  assert.equal(base, "required");
  assert.equal(param("power"), "param.power");
  assert.deepEqual(use(hit, { base: -2 }), use("fire:hit", { base: -2 }));
  const wrapper = defineFragment({
    id: "wrapper", params: { scale: -2 },
    effects: [use(hit, { base: "param.scale * 2" })],
  });
  assert.deepEqual(use(wrapper), { use: "wrapper" });
  const skill = {
    id: "fire", fragments: {
      wrapper: { params: { amount: "required" }, effects: [use(wrapper, { scale: "param.amount + 1" })] },
      old: [call("wrapper", { amount: 5 })],
    },
    release: [call("old"), { use: { id: "wrapper" } }, use("external:library", { bonus: "caster.attack" })],
  };
  const files = compilePack({ skills: [skill], fragments: [wrapper, hit] });
  assert.deepEqual(JSON.parse(files["fragments/fire~hit.yml"]), hit);
  assert.deepEqual(JSON.parse(files["skills/fire.yml"]), skill);
  assert.deepEqual(JSON.parse(serializeFragment(wrapper)), wrapper);
});

test("only numeric expressions bind parameters; lookup IDs and option strings stay literal", () => {
  const literal = defineFragment({
    id: "literal",
    params: { amount: "caster.resource(param.mana)" },
    effects: [
      resource({ id: "param.mana", add: 1 }), status("param.mark"),
      when(compare(stacks("param.mark"), ">", balance("param.mana")), [damage("param.amount")]),
      extension({ id: "demo:show", options: { text: "param.missing" } }),
    ],
  });
  assert.deepEqual(JSON.parse(serializeFragment(literal)), literal);
  assert.throws(() => defineStatus({ id: "burn", duration: "2s", onFull: { damage: param("power") } }), /Status damage/);
});

test("declarations and arguments reject malformed names, counts and expressions", () => {
  const sixteen = Object.fromEntries(Array.from({ length: 16 }, (_, i) => ["v" + i, i]));
  const all = defineFragment({ id: "all", params: sixteen, effects: [heal(1)] });
  assert.doesNotThrow(() => use(all, sixteen));
  assert.equal(param("p".repeat(32)), "param." + "p".repeat(32));
  for (const bad of ["", "A", "x.y", "a-b", "a:b", "_price", "1x", "x".repeat(33)]) {
    assert.throws(() => param(bad));
    assert.throws(() => compare("param." + bad, ">", 0));
    assert.throws(() => use("test", { [bad]: 1 }));
  }
  for (const bad of [null, [], {}, new Map(), { ...sixteen, more: 1 }, { power: true }, { price: Infinity },
    { amount: "skill.level +" }, { amount: "1".padStart(257) }, { amount: "1 > 0" }, { amount: "param.Bad" }]) {
    const args = bad as unknown as FragmentArgs;
    assert.throws(() => call("local", args));
    assert.throws(() => use("external", args));
    assert.throws(() => defineFragment({ id: "test", params: args, effects: [damage(1)] }));
  }
  assert.throws(() => use("external", { amount: "required" }));
  assert.throws(() => defineFragment({ id: "bad", params: { a: 2, b: "param.a" }, effects: [damage(1)] }), /Unbound/);
  for (const bad of [{ effects: [heal(1)] }, { params: {} }, { params: { a: 1 }, effects: [] }]) {
    assert.throws(() => defineSkill({ id: "bad", fragments: { local: bad as LocalFragment }, release: [heal(1)] }));
  }
});

test("compilePack checks all nested uses, including unused and unreachable branches", () => {
  const missing = use(hit.id);
  const actions: Action[] = [
    area({ radius: 2, effects: [missing] }),
    chain({ radius: 2, interval: "1t", maxTargets: 2, effects: [missing] }),
    projectile({ speed: 10, range: 4, onHit: [missing] }),
    repeat(2, "1t", [missing]),
    timeline(at("2t", missing)),
    damage(1, { onDamage: [missing] }),
    when(compare(1, "==", 1), [heal(1)], [missing]),
    ...["onEnter", "onPulse", "onExit", "onExpire"].map(event =>
      zone({ radius: 4, duration: "2s", interval: "1s", onEnter: [heal(1)], [event]: [missing] })),
  ];
  for (const action of actions) {
    assert.throws(() => compilePack({ skills: [{ id: "s", release: [action] }], fragments: [hit] }), /Missing argument base/);
  }
  const bare = { id: "s", release: [heal(1)] };
  assert.throws(() => compilePack({ skills: [bare], fragments: [hit, { id: "unused", effects: [missing] }] }), /Missing/);
  assert.throws(() => compilePack({ skills: [{ ...bare, fragments: { unused: [missing] } }], fragments: [hit] }), /Missing/);
  for (const action of [use(hit.id, { base: 1, excess: 0 }), { use: { id: hit.id } }]) {
    assert.throws(() => compilePack({ skills: [{ id: "s", release: [action] }], fragments: [hit] }), /argument/);
  }
});

test("local and shared bodies see only their own parameters, including forwarded arguments", () => {
  const fragments = { local: { params: { power: "required" }, effects: [heal(param("power"))] }, plain: [damage(1)] };
  for (const action of [call("local"), call("local", { power: 1, extra: 1 }), call("plain", { power: 1 }),
    call("local", { power: "param.power" }), use("outside", { amount: param("power") })]) {
    assert.throws(() => compilePack({ skills: [{ id: "bad", fragments, release: [action] }] }));
  }
  assert.throws(() => defineFragment({ id: "shared", effects: [call("local")] }), /local fragment/);
  const escaped: Immediate[] = [
    damage("2 + param.outer"), heal("param.outer", "target"),
    when(compare(param("outer"), ">", 0), [heal(1)]),
    extension({ id: "demo:show", args: { value: param("outer") } }),
    use("outside", { value: param("outer") }),
  ];
  for (const effect of escaped) {
    assert.throws(() => defineSkill({ id: "x", release: [effect] }), /Unbound/);
    assert.throws(() => defineFragment({ id: "x", params: { inner: 1 }, effects: [effect] }), /Unbound/);
  }
  assert.throws(() => defineSkill({
    id: "x", release: [call("outer", { base: 1 })],
    fragments: {
      outer: { params: { base: 2 }, effects: [call("inner")] },
      inner: [damage("param.base")],
    },
  }), /Unbound/);
});

function invalidTypes() {
  // @ts-expect-error a typed use requires base
  use(hit);
  // @ts-expect-error providing only the optional argument cannot satisfy the required argument
  use(hit, { power: 3 });
  // @ts-expect-error a typed use does not accept unknown keys
  use(hit, { base: 1, typo: 2 });
  // @ts-expect-error arguments must be numeric expressions
  call("local", { amount: false });
  // @ts-expect-error local object syntax requires params
  const old: LocalFragment = { effects: [heal(1)] };
  // @ts-expect-error declarations are formula defaults or required
  const invalid: Fragment = { id: "x", params: { amount: {} }, effects: [damage(1)] };
}
