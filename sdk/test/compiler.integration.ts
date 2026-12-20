import assert from "node:assert/strict";
import { createHash } from "node:crypto";
import { spawnSync } from "node:child_process";
import { copyFileSync, existsSync, mkdirSync, mkdtempSync, readdirSync, readFileSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { delimiter, join } from "node:path";
import { test } from "node:test";
import { fileURLToPath } from "node:url";
import { emberblade } from "../examples/emberblade-pack.ts";
import { previewHtml, previewSkill } from "../src/preview.ts";
import { chainLightning, frostCircle, galeStep, healingCircle, healingTouch, spreadShot, swordRain, windSlash } from "../examples/skills.ts";
import {
  area, at, balance, call, chain, comboStep, compare, damage, dash, defineBindings, defineCombo, defineFragment, definePassives,
  createExtensionFactory, defineResources,
  defineSkill, defineStatus, delay, endZone, extension, fx, heal, knockback, not, or, param, projectile, pull, removeStatus, repeat, resource, serialize,
  serializeBindings, serializeFragment, serializePassives, serializeResources, serializeStatus, stacks, status, timeline, use, when, zone,
  type Shape, type Skill,
} from "../src/index.ts";

const jar = fileURLToPath(new URL("../../compiler/target/skill-check.jar", import.meta.url));

test("the Java checker links generated skills, statuses, resources, passives, combos and bindings", t => {
  assert.ok(existsSync(jar), "Build checker first with mvn -o -pl compiler -am package from the repository root");
  const dir = mkdtempSync(join(tmpdir(), "skill-sdk-"));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  function write(name: string, text: string) {
    const file = join(dir, name);
    writeFileSync(file, text);
    return file;
  }
  const statuses = join(dir, "statuses");
  mkdirSync(statuses);
  const ember = defineStatus({
    id: "ember", duration: "4s", maxStacks: 3, refresh: "extend",
    controls: ["root", "stun", "silence", "block_projectiles", "reflect_projectiles"],
    modifiers: [{ attribute: "attack", add: -1, multiplier: 0.9 }],
    pulse: { interval: "0.25s", damage: { amount: "caster.attack * 0.2", type: "magic" } },
    onFull: { damage: 4 },
  });
  write("statuses/ember.yml", serializeStatus(ember));
  write("statuses/frost_bind.yml", serializeStatus({ id: "frost_bind", duration: "8t", controls: ["root"] }));
  write("statuses/fire.yml", serializeStatus({ id: "fire:ember", duration: "1s" }));
  const pools = defineResources({
    mana: { max: 100, initial: 60, regenPerSecond: 2.5 }, rage: { max: 20 }, "core:rage": { name: "🔥".repeat(16), max: 30 },
  });
  const resources = write("resources.yml", serializeResources(pools));
  function check(...files: string[]) {
    const run = spawnSync("java", ["-jar", jar, "--statuses", statuses, "--resources", resources, ...files],
      { encoding: "utf8" });
    if (run.error) throw run.error;
    return run;
  }
  const condition = or(compare("caster.attack * 2", ">=", "target.health"), not(compare("caster.attack", "==", 1)));
  const drain = defineSkill({
    id: "drain", cost: { mana: 10, rage: 2 },
    release: [
      resource({ id: "mana", add: 1 }), status("ember"), delay("2t"),
      when(condition, [damage(2, { lifeSteal: 0.5, onDamage: [heal(1, "caster")] })], [heal(2)]),
      timeline(at("2t", area({ shape: "sector", radius: 4, height: 2, angle: 90, effects: [removeStatus("ember")] }))),
    ],
  });
  const ward = defineSkill({
    id: "ward", target: "self",
    fragments: { pulse: [damage(1)], close: [removeStatus("ember")] },
    release: [zone({
      shape: "cylinder", radius: 4, height: 2, duration: "6s", interval: "1s",
      onEnter: [status("ember")], onPulse: [call("pulse")], onExit: [call("close")], onExpire: [heal(2)],
    })],
  });
  const shot = defineSkill({
    id: "shot", cast: { duration: "2t", fx: { id: "charge", at: "caster" } }, charge: { min: "0.1s", max: "2s", maxScale: 2 },
    recovery: { duration: "6t" },
    release: [fx("aura", "caster"), fx("impact", "target"), fx("trail", "origin"), damage(10)],
  });
  const move = defineSkill({
    id: "move",
    release: [timeline(at("0t", dash(3))), damage(10, { onDamage: [knockback({ distance: 5, easing: "easeOut" })] }), pull(1)],
  });
  const ranked = defineSkill({
    id: "ranked", maxLevel: 1000,
    release: [
      damage("caster.attack + skill.level * 2"),
      heal("skill.level / 2", "caster"),
      when(compare("skill.level", ">=", 3), [damage("skill.level", "magic")], [heal("skill.level")]),
    ],
  });
  const lookup = defineSkill({
    id: "lookup",
    release: [
      damage(stacks("ember") + " + " + balance("core:rage", "target")),
      heal(balance("mana") + " * 0.1", "caster"),
      when(compare(stacks("fire:ember", "caster"), "<", "target.resource ( core:rage )"), [damage(1)]),
    ],
  });
  write("statuses/boost.yml", serializeStatus({
    id: "boost", duration: "2s", modifiers: [{ attribute: "attack", add: 1, multiplier: 1.1 }],
  }));
  write("statuses/guard.yml", serializeStatus({
    id: "guard", duration: "2s", controls: ["block_projectiles"],
  }));
  write("statuses/root.yml", serializeStatus({ id: "root", duration: "1s", controls: ["root"] }));
  write("statuses/burn.yml", serializeStatus({ id: "burn", duration: "2s", pulse: { interval: "1s", damage: 1 } }));
  write("statuses/weaken.yml", serializeStatus({
    id: "weaken", duration: "2s", modifiers: [{ attribute: "attack", multiplier: 0.8 }],
  }));
  const support = defineSkill({
    id: "support",
    release: [
      area({ at: "target", target: "party", radius: 5, effects: [
        status({ id: "boost", target: "target" }), status({ id: "guard", target: "target" }),
        when(condition, [heal(4, "target")], [resource({ id: "mana", target: "target", add: 1 })]),
      ] }),
      zone({ at: "caster", target: "allies", radius: 4, duration: "3s", interval: "1s",
        onEnter: [fx("lightning_arc", "target")], onExpire: [removeStatus({ id: "boost", target: "target" })] }),
    ],
  });
  const nearbySupport = defineSkill({
    id: "nearby_support", target: { type: "ally" },
    release: [
      area({ at: "target", target: "allies", radius: 4, effects: [heal(2, "target")] }),
      area({ at: "target", target: "party", radius: 4, effects: [heal(1, "target")] }),
    ],
  });
  const explicitEnemy = defineSkill({ id: "enemy_hit", target: { type: "enemy", range: 8 }, release: [damage(1)] });
  const mark = extension({
    id: "demo:mark", args: { power: "caster.attack * skill.level", delta: -2, tier: "-target.stacks(ember) + caster.resource(mana)" },
    options: { element: "frost", literal: "true" },
  });
  const marked = defineSkill({
    id: "marked", maxLevel: 3, fragments: { mark: [mark] },
    release: [
      call("mark"), damage(1, { onDamage: [when(condition, [mark])] }),
      chain({ maxTargets: 3, radius: 6, interval: "2t", effects: [mark] }),
      area({ radius: 4, effects: [mark] }),
    ],
  });
  const selfMark = defineSkill({ id: "self_mark", target: "self", release: [mark] });
  const skills = [marked, selfMark, chainLightning, frostCircle, swordRain(), healingCircle, healingTouch, nearbySupport, explicitEnemy,
    support, drain, ward, shot, move, ranked, lookup];
  const files = skills.map(skill => write(skill.id + ".yml", serialize(skill)));
  const passives = definePassives([
    { id: "thorns", trigger: "damaged", skill: "ward" },
    { id: "siphon", trigger: "melee_hit", skill: "drain" },
  ]);
  const passiveFile = write("passives.yml", serializePassives(passives));
  const combos = join(dir, "combos");
  mkdirSync(combos);
  const combo = defineCombo({ id: "blade:pair", steps: [comboStep("move", "1.5s"), comboStep("drain")] });
  write("combos/pair.yml", serialize(combo));
  const bindings = defineBindings([
    { trigger: "right_click", material: "stick", combo: combo.id, cancel: true, buffer: "0.5s" },
    { trigger: "swap_hand", material: "BLAZE_ROD", skill: "ward" },
    { trigger: "right_click", material: "BOW", skill: shot.id, cancel: true, buffer: "1t" },
    { trigger: "left_click", material: "BOW", action: "release", cancel: true },
    { trigger: "swap_hand", material: "BOW", action: "interrupt" },
  ]);
  const bindingFile = write("bindings.yml", serializeBindings(bindings));
  const valid = check("--passives", passiveFile, "--combos", combos, "--bindings", bindingFile, ...files);
  assert.equal(valid.status, 0, valid.stderr);
  assert.match(valid.stdout, /OK passives 2 /);
  assert.match(valid.stdout, /OK combos 1 /);
  assert.match(valid.stdout, /OK bindings 5 /);
  assert.match(valid.stdout, /Paper/);
  for (const skill of skills) assert.ok(valid.stdout.includes("OK " + skill.id + " "), valid.stdout);
  for (const [skill, reason] of [
    ["missing", /unknown skill/], ["shot", /charged skill/], [healingTouch.id, /ally skill/],
  ] as const) {
    write("passives.yml", serializePassives([{ id: "counter", trigger: "damaged", skill }]));
    const rejected = check("--passives", passiveFile, ...files);
    assert.equal(rejected.status, 1);
    assert.match(rejected.stderr, /passives\.yml:.*\$\[0\]\.skill/);
    assert.match(rejected.stderr, reason);
  }
  for (const invalid of [
    { skill: shot.id, action: "release" }, { action: "cancel" },
    { skill: shot.id, buffer: "1t" }, { skill: shot.id, buffer: "11t", cancel: true },
    { action: "interrupt", buffer: "1t", cancel: true },
  ]) {
    const badFile = write("invalid-binding.yml", JSON.stringify([{ trigger: "left_click", material: "BOW", ...invalid }]));
    const rejected = check("--bindings", badFile, ...files);
    assert.equal(rejected.status, 1);
    assert.match(rejected.stderr, /invalid-binding\.yml:.*\$\[0\]/);
    if ("buffer" in invalid) assert.match(rejected.stderr, /\.buffer:/);
    else assert.match(rejected.stderr, "skill" in invalid ? /exactly one/ : /\.action:/);
  }
  const unsafe = [
    damage(1), knockback(1), pull(1), resource({ id: "mana", target: "target", consume: 1 }),
    status("root"), status("burn"), status("weaken"),
    when(condition, [heal(1, "target")], [when(condition, [damage(1)])]), mark,
  ];
  const unsafeFiles = unsafe.map((effect, i) => write("unsafe-" + i + ".yml", serialize({
    id: "unsafe" + i,
    release: [i % 2 === 0
      ? area({ target: "allies", radius: 4, effects: [effect] })
      : zone({ target: "party", radius: 4, duration: "2s", interval: "1s", onPulse: [effect] })],
  })));
  const badSupport = check(...unsafeFiles);
  assert.equal(badSupport.status, 1);
  for (const [index, file] of unsafeFiles.entries()) {
    const path = index % 2 === 0 ? "$.release[0].area.effects" : "$.release[0].zone.onPulse";
    assert.ok(badSupport.stderr.split("\n").some(line => line.includes(file) && line.includes(path)), badSupport.stderr);
  }

  const forbiddenForAlly = [
    mark,
    damage(1), dash(1), knockback(1), pull(1),
    area({ radius: 3, effects: [heal(1, "target")] }),
    area({ target: "enemies", radius: 3, effects: [heal(1, "target")] }),
    zone({ target: "allies", radius: 4, duration: "1s", interval: "1t", onPulse: [heal(1, "target")] }),
    endZone("field"), projectile({ range: 8, speed: 20, onHit: [heal(1, "target")] }),
    chain({ maxTargets: 2, radius: 4, interval: "1t", effects: [heal(1, "target")] }),
    repeat(2, "1s", [damage(1)]), when(condition, [heal(1, "target")], [damage(1)]),
  ];
  const invalidAllyFiles = forbiddenForAlly.map((action, index) =>
    write("bad-ally-" + index + ".yml", serialize({
      id: "bad_ally_" + index, target: { type: "ally", range: 16 }, release: [action],
    })));
  const badAlly = check(...invalidAllyFiles);
  assert.equal(badAlly.status, 1);
  for (const file of invalidAllyFiles) {
    assert.ok(badAlly.stderr.split("\n").some(line => line.includes(file) && line.includes("$.release")), badAlly.stderr);
  }

  const missingCombo = check("--bindings", bindingFile, ...files);
  assert.equal(missingCombo.status, 1);
  assert.match(missingCombo.stderr, /bindings\.yml:.*\$\[0\]\.combo: unknown combo: blade:pair/);
  write("combos/pair.yml", serialize({ ...combo, steps: [comboStep("move"), comboStep("missing")] }));
  const missingStep = check("--combos", combos, ...files);
  assert.equal(missingStep.status, 1);
  assert.match(missingStep.stderr, /pair\.yml:.*\$\.steps\[1\]\.skill: unknown skill: missing/);

  const invalid = check(write("invalid.yml", serialize({ id: "invalid", release: [timeline(at("missing", damage(1)))] })));
  assert.equal(invalid.status, 1);
  assert.match(invalid.stderr, /missing/);
  const badMotion = check(
    write("too-long.yml", serialize({ id: "slow", release: [dash({ distance: 1, duration: "201t" })] })),
    write("invalid-call.yml", serialize({
      id: "bad_call", fragments: { jump: [dash(2)] }, release: [damage(1, { onDamage: [call("jump")] })],
    })),
  );
  assert.equal(badMotion.status, 1);
  assert.match(badMotion.stderr, /\$\.release\[0\]\.dash\.duration/);
  assert.match(badMotion.stderr, /\$\.fragments\.jump\[0\]\.dash/);
  const badTiming = check(
    write("bad-charge.yml", serialize({ ...shot, charge: { min: "2s", max: "3t" } })),
    write("bad-scale.yml", serialize({ ...shot, charge: { max: "1s", maxScale: 17 } })),
    write("bad-recovery.yml", serialize({ ...shot, recovery: { duration: "0.01s" } })),
  );
  assert.equal(badTiming.status, 1);
  assert.match(badTiming.stderr, /\$\.charge\.min/);
  assert.match(badTiming.stderr, /\$\.charge\.maxScale/);
  assert.match(badTiming.stderr, /\$\.recovery\.duration/);

  const badLevels = [0, 1.5, 1001, "3"];
  const invalidLevels = check(...badLevels.map((maxLevel, i) =>
    write("level-" + i + ".yml", JSON.stringify({ ...ranked, maxLevel }))));
  assert.equal(invalidLevels.status, 1);
  for (const [i] of badLevels.entries()) {
    assert.ok(invalidLevels.stderr.split("\n").some(line =>
      line.includes("level-" + i + ".yml:") && line.includes("$.maxLevel")), invalidLevels.stderr);
  }

  const unknownRefs = check(
    write("unknown-arg.yml", serialize({
      id: "c", release: [extension({ id: "demo:mark", args: { tier: stacks("missing_status") } })],
    })),
    write("unknown-stack.yml", serialize({ id: "a", release: [damage(stacks("missing_status"))] })),
    write("unknown-balance.yml", serialize({
      id: "b", release: [when(compare(balance("missing_pool"), ">", 0), [heal(1)])],
    })),
  );
  assert.equal(unknownRefs.status, 1);
  assert.match(unknownRefs.stderr, /unknown-arg\.yml.*unknown status: missing_status/);
  assert.match(unknownRefs.stderr, /unknown-stack\.yml.*unknown status: missing_status/);
  assert.match(unknownRefs.stderr, /unknown-balance\.yml.*未定义的资源 missing_pool/);

  const drainFile = join(dir, "drain.yml");
  for (const [field, value, reason] of [
    ["pulse", { interval: "1s", damage: { amount: "caster.attack * skill.level" } }, /skill\.level/],
    ["onFull", { damage: "skill.level" }, /skill\.level/],
    ["pulse", { interval: "1s", damage: stacks("ember") }, /target\.stacks/],
    ["onFull", { damage: { amount: balance("mana") } }, /caster\.resource/],
  ] as const) {
    write("statuses/ember.yml", JSON.stringify({ ...ember, [field]: value }));
    const rejected = check(drainFile);
    assert.equal(rejected.status, 1);
    assert.ok(rejected.stderr.includes("$." + field + ".damage"), rejected.stderr);
    assert.match(rejected.stderr, reason);
  }
  write("statuses/ember.yml", serializeStatus({ ...ember, onFull: { damage: "1 +" } }));
  const badStatus = check(drainFile);
  assert.equal(badStatus.status, 1);
  assert.match(badStatus.stderr, /ember\.yml:.*\$\.onFull\.damage/);
  write("statuses/ember.yml", serializeStatus(ember));

  write("resources.yml", serializeResources({ ...pools, rage: { max: 1 } }));
  const overBudget = check(drainFile);
  assert.equal(overBudget.status, 1);
  assert.match(overBudget.stderr, /消耗超过资源上限 rage/);

  write("resources.yml", JSON.stringify({ ...pools, mana: { max: 100, name: "🔥".repeat(16) + "a" } }));
  const badName = check(drainFile);
  assert.equal(badName.status, 1);
  assert.match(badName.stderr, /resources\.yml:.*\$\.mana\.name/);

  write("resources.yml", JSON.stringify({ ...pools, mana: { max: 100, initial: 101 } }));
  const badResource = check(drainFile);
  assert.equal(badResource.status, 1);
  assert.match(badResource.stderr, /resources\.yml:.*\$\.mana\.initial/);
});

test("aim supports shots, caster-centered areas and dashes while preserving action scopes", t => {
  const dir = mkdtempSync(join(tmpdir(), "skill-aim-"));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  const library = join(dir, "fragments");
  mkdirSync(library);
  const mark = extension({ id: "demo:mark" });
  const shot = { speed: 32, range: 24, onHit: [fx("impact", "target"), damage(3), knockback(1), mark] };
  const angled = projectile({ ...shot, yaw: -180, pitch: 90, turnRate: 0 });
  writeFileSync(join(library, "angled.yml"), serializeFragment({ id: "angled", effects: [angled] }));
  writeFileSync(join(library, "step.yml"), serializeFragment({ id: "step", effects: [dash(3)] }));
  const centered = area({ radius: 2, at: "caster", effects: [damage(1)] });
  const locked = area({ radius: 2, at: "target", effects: [damage(1)] });
  writeFileSync(join(library, "centered.yml"), serializeFragment({ id: "centered", effects: [centered] }));
  writeFileSync(join(library, "locked.yml"), serializeFragment({ id: "locked", effects: [locked] }));
  const check = (...skills: Skill[]) => {
    const paths = skills.map(skill => {
      const path = join(dir, skill.id + ".yml");
      writeFileSync(path, serialize(skill));
      return path;
    });
    const run = spawnSync("java", ["-jar", jar, "--fragments", library, ...paths], { encoding: "utf8" });
    if (run.error) throw run.error;
    return run;
  };
  const shapes: Shape[] = [
    { shape: "sphere", radius: 5 },
    { shape: "cylinder", radius: 5, height: 4 },
    { shape: "box", width: 4, height: 3, depth: 6 },
    { shape: "sector", radius: 5, height: 4, angle: 100 },
    { shape: "cone", length: 6, radius: 3 },
    { shape: "capsule", length: 6, radius: 2 },
  ];
  const aimedAreas = shapes.flatMap(shape =>
    (["enemies", "allies", "party"] as const).map((target): Skill => ({
      id: "aim_" + shape.shape + "_" + target, target: "aim",
      release: [area({
        ...shape, at: "caster", target,
        effects: target === "enemies"
          ? [fx("impact", "target"), damage(3, { onDamage: [knockback(1)] })]
          : [fx("glow", "target"), heal(3, "target")],
      })],
    })));
  const valid = check(
    spreadShot, windSlash, galeStep, ...aimedAreas,
    { id: "timed_dash", target: "aim", release: [timeline(at("2t", dash(5)))] },
    { id: "shared_dash", target: "aim", release: [timeline(at("0t", use("step")), at("5t", centered))] },
    { id: "aim_timeline", target: "aim", release: [timeline(at("1t", use("centered")))] },
    { id: "aim_mixed", target: "aim", release: [centered, angled] },
    { id: "volley", target: "aim", cast: { duration: "4t", fx: { id: "warmup", at: "caster" } },
      release: [fx("charge", "origin"), delay("2t"), repeat(2, "1t", [use("angled")]),
        timeline(at("1t", fx("launch", "caster"), projectile({ ...shot, yaw: 180, pitch: -90 })))] },
    { id: "repeated", target: "aim", release: [repeat(2, "2t", [angled])] },
    { id: "tracked", release: [projectile({ ...shot, yaw: 0, pitch: 0, turnRate: 4 })] },
  );
  assert.equal(valid.status, 0, valid.stderr);
  for (const name of ["spread_shot", "wind_slash", "gale_step", "timed_dash", "shared_dash",
    "aim_timeline", "aim_mixed", "volley", "repeated", "tracked",
    ...aimedAreas.map(skill => skill.id)])
    assert.ok(valid.stdout.includes("OK " + name + " "), valid.stdout);

  const invalid: Skill[] = [
    { id: "direct_extension", target: "aim", release: [mark, angled] },
    { id: "enemy_offset", release: [projectile({ ...shot, yaw: 1 })] },
    { id: "enemy_repeat", target: { type: "enemy" }, release: [repeat(1, "1t", [use("angled")])] },
    { id: "enemy_pitch", release: [timeline(at("1t", projectile({ ...shot, pitch: -0.5 })))] },
    { id: "empty_aim", target: "aim", release: [delay("1t"), fx("charge", "caster")] },
    { id: "dash_hit", target: "aim", release: [projectile({ ...shot, onHit: [use("step")] })] },
    { id: "dash_area", target: "aim", release: [area({ at: "caster", radius: 2, effects: [use("step")] })] },
    { id: "dash_repeat", target: "aim", release: [repeat(2, "1t", [use("step")])] },
    { id: "turn", target: "aim", release: [projectile({ ...shot, turnRate: 1 })] },
    { id: "repeat_turn", target: "aim", release: [angled, repeat(2, "1t", [projectile({ ...shot, turnRate: 1 })])] },
    { id: "target_fx", target: "aim", release: [fx("spark", "target"), angled] },
    { id: "implicit_target", target: "aim", release: [fx("spark"), angled] },
    { id: "cast_target", target: "aim", cast: { duration: "1t", fx: { id: "spark", at: "target" } }, release: [angled] },
    { id: "direct_damage", target: "aim", release: [damage(1), angled] },
    { id: "repeat_heal", target: "aim", release: [repeat(2, "1t", [heal(1), angled])] },
    { id: "implicit_center", target: "aim", release: [area({ radius: 1, effects: [damage(1)] })] },
    { id: "target_center", target: "aim", release: [locked] },
    { id: "mixed_center", target: "aim", release: [timeline(at("1t", area({ radius: 1, effects: [damage(1)] }), angled))] },
    { id: "shared_center", target: "aim", release: [centered, use("locked")] },
    { id: "unsafe_party", target: "aim", release: [area({ at: "caster", radius: 2, target: "party", effects: [damage(1)] })] },
  ];
  const rejected = check(...invalid);
  assert.equal(rejected.status, 1);
  for (const id of ["dash_hit", "dash_area", "dash_repeat"]) {
    assert.ok(rejected.stderr.split("\n").some(line =>
      line.includes(id + ".yml:") && line.includes("shared fragment step cannot use dash here")), rejected.stderr);
  }
  for (const skill of invalid) {
    assert.ok(rejected.stderr.split("\n").some(line => line.includes(skill.id + ".yml:") && line.includes("$.")),
      rejected.stderr);
  }
});

test("shared fragments resolve across files and enforce scope at each use", t => {
  const dir = mkdtempSync(join(tmpdir(), "skill-fragments-"));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  const library = join(dir, "fragments");
  mkdirSync(library);
  const spark = defineFragment({ id: "storm:spark", effects: [fx("lightning_arc", "target"), damage(2)] });
  const burst = defineFragment({ id: "burst", effects: [use(spark.id), delay("2t"), use(spark.id)] });
  const field = "storm:field";
  const finish = defineFragment({ id: "finish", effects: [endZone(field, true)] });
  writeFileSync(join(library, "finish.yml"), serializeFragment(finish));
  writeFileSync(join(library, "burst.yml"), serializeFragment(burst));
  writeFileSync(join(library, "spark.yaml"), serializeFragment(spark));

  function check(skill: Skill) {
    const path = join(dir, "skill.yml");
    writeFileSync(path, serialize(skill));
    const run = spawnSync("java", ["-jar", jar, "--fragments", library, path], { encoding: "utf8" });
    if (run.error) throw run.error;
    return run;
  }

  const valid = check({
    id: "storm", fragments: { burst: [heal(1)] },
    release: [
      endZone(field),
      zone({ key: field, radius: 4, interval: "1s", duration: "4s", onExpire: [use(spark.id)] }),
      call("burst"), use("burst"), damage(1, { onDamage: [use(spark.id)] }), use(finish.id),
    ],
  });
  assert.equal(valid.status, 0, valid.stderr);
  assert.match(valid.stdout, /OK fragments /);
  assert.match(valid.stdout, /OK storm /);

  const missing = check({ id: "storm", fragments: { local: [damage(1)] }, release: [use("local")] });
  assert.equal(missing.status, 1);
  assert.match(missing.stderr, /\$\.release\[0\]\.use: unknown shared fragment: local/);

  const badScope = check({ id: "storm", release: [damage(1, { onDamage: [use("burst")] })] });
  assert.equal(badScope.status, 1);
  assert.match(badScope.stderr, /onDamage\[0\]\.use: shared fragment burst cannot use delay here/);

  for (const nested of [
    timeline(at("1t", use(finish.id))),
    repeat(2, "2t", [use(finish.id)]),
    damage(1, { onDamage: [use(finish.id)] }),
  ]) {
    const rejected = check({ id: "storm", release: [nested] });
    assert.equal(rejected.status, 1);
    assert.match(rejected.stderr, /shared fragment finish cannot use endZone here/);
  }
});

test("the Java checker loads a generated pack and rejects a missing shared fragment", t => {
  const base = mkdtempSync(join(tmpdir(), "skill-pack-"));
  t.after(() => rmSync(base, { recursive: true, force: true }));
  const root = join(base, "storm pack");
  const script = fileURLToPath(new URL("../examples/pack.ts", import.meta.url));
  const generated = spawnSync(process.execPath, [script, root], { encoding: "utf8" });
  assert.equal(generated.status, 0, generated.stderr);
  const check = () => spawnSync("java", ["-jar", jar, "--pack", root], { encoding: "utf8" });
  const valid = check();
  assert.equal(valid.status, 0, valid.stderr);
  assert.ok(valid.stdout.includes("OK pack 2 " + root), valid.stdout);
  assert.match(valid.stdout, /OK combos 1 /);
  assert.match(valid.stdout, /OK passives 1 /);
  assert.match(valid.stdout, /OK bindings 1 /);
  rmSync(join(root, "fragments", "storm~impact.yml"));
  const broken = check();
  assert.equal(broken.status, 1);
  assert.match(broken.stderr, /unknown shared fragment: storm:impact/);
  assert.doesNotMatch(broken.stdout, /OK pack /);
});

test("Emberblade links with the built-in Paper configuration and no external actions", async t => {
  const base = mkdtempSync(join(tmpdir(), "emberblade-cli-"));
  t.after(() => rmSync(base, { recursive: true, force: true }));
  const root = join(base, "pack");
  const script = fileURLToPath(new URL("../examples/emberblade.ts", import.meta.url));
  const config = fileURLToPath(new URL("../../paper/src/main/resources/config.yml", import.meta.url));
  const generated = spawnSync(process.execPath, [script, root], { encoding: "utf8" });
  assert.equal(generated.status, 0, generated.stderr);
  const run = spawnSync("java", ["-jar", jar, "--pack", root, "--config", config], { encoding: "utf8" });
  assert.equal(run.status, 0, run.stderr);
  assert.match(run.stdout, /OK pack 6 /);
  assert.match(run.stdout, /OK combos 1 /);
  assert.match(run.stdout, /OK passives 1 /);
  assert.match(run.stdout, /OK bindings 6 /);
  assert.doesNotMatch(run.stdout, /未核对/);

  const simulation = fileURLToPath(new URL("../../simulation/target/", import.meta.url));
  const testClasses = join(simulation, "test-classes");
  const classes = join(simulation, "classes");
  const probe = "dev.tickstage.skill.simulation.EmberbladeProbe";
  const built = existsSync(join(testClasses, probe.replaceAll(".", "/") + ".class"))
    && existsSync(join(classes, "dev/tickstage/skill/simulation/SkillSimulation.class"));
  await t.test("play two charge cycles and detach during a combo", {
    skip: built ? false : "Build with mvn -o -pl simulation -am package to include the gameplay probe",
  }, () => {
    const classpath = [jar, testClasses, classes].join(delimiter);
    const play = spawnSync("java", ["-cp", classpath, probe, root], { encoding: "utf8" });
    assert.equal(play.status, 0, play.stderr);
    assert.match(play.stdout, /OK Emberblade simulation/);
  });
});

test("SDK factories and --actions agree on required names and empty signatures", t => {
  const dir = mkdtempSync(join(tmpdir(), "skill-actions-"));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  const catalog = join(dir, "actions.json");
  const file = join(dir, "mark.yml");
  const snapshot = JSON.stringify({ version: 1, actions: [
    { id: "demo:mark", args: ["power"], options: ["element"] },
    { id: "demo:clear", args: [], options: [] },
  ] });
  writeFileSync(catalog, snapshot);
  const action = createExtensionFactory(JSON.parse(snapshot));
  function check(...release: ReturnType<typeof extension>[]) {
    writeFileSync(file, serialize({ id: "mark", release }));
    const run = spawnSync("java", ["-jar", jar, "--actions", catalog, file], { encoding: "utf8" });
    if (run.error) throw run.error;
    return run;
  }
  const valid = check(
    action({ id: "demo:mark", args: { power: "caster.attack * skill.level" }, options: { element: "frost" } }),
    action({ id: "demo:clear" }),
  );
  assert.equal(valid.status, 0, valid.stderr);
  assert.match(valid.stdout, /OK actions 2 /);
  for (const spec of [
    { id: "demo:mark", args: { strength: 1 }, options: { element: "frost" } },
    { id: "demo:clear", options: { extra: "frost" } },
  ] as const) {
    assert.throws(() => action(spec), RangeError);
    const rejected = check(extension(spec));
    assert.equal(rejected.status, 1);
    assert.ok(rejected.stderr.includes(spec.id) && rejected.stderr.includes("参数不匹配"), rejected.stderr);
  }
});

test("point skills require explicit centers and restrict point FX to the outer scope", t => {
  const dir = mkdtempSync(join(tmpdir(), "skill-point-"));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  function check(skills: Skill[]) {
    const files = skills.map(skill => {
      const path = join(dir, skill.id + ".yml");
      writeFileSync(path, serialize(skill));
      return path;
    });
    const run = spawnSync("java", ["-jar", jar, ...files], { encoding: "utf8" });
    if (run.error) throw run.error;
    return run;
  }
  const hit = { radius: 2, effects: [fx("spark", "target"), damage(1)] };
  const impact = area({ ...hit, at: "point" });
  const field = { radius: 4, duration: "2s", interval: "1s", onPulse: [heal(2, "target")] } as const;
  const preview = fx("lightning_arc", "point");
  const valid = check([{
    id: "point", target: "point", cast: { duration: "4t", fx: { id: "glow", at: "point" } },
    release: [
      fx("spark", "caster"), delay("2t"), preview, impact, fx("spark", "origin"),
      area({ at: "point", shape: "box", width: 3, height: 2, depth: 4, target: "allies", effects: [heal(1, "target")] }),
      zone({ ...field, at: "point", shape: "sphere", target: "party" }),
    ],
  }]);
  assert.equal(valid.status, 0, valid.stderr);
  assert.match(valid.stdout, /OK point /);

  const invalid: Skill[] = [
    { id: "no_point", target: "point", release: [fx("glow", "caster"), delay("1t")] },
    { id: "direct", target: "point", release: [damage(1), impact] },
    { id: "implicit", target: "point", release: [area(hit)] },
    { id: "entity", target: "point", release: [area({ ...hit, at: "target" })] },
    { id: "caster_zone", target: "point", release: [zone({ ...field, at: "caster" })] },
    { id: "entity_fx", target: "point", release: [fx("spark", "target"), impact] },
    { id: "entity_cast", target: "point", cast: { duration: "1t", fx: { id: "spark", at: "target" } }, release: [impact] },
    { id: "nested_fx", target: "point", release: [area({ at: "point", radius: 2, effects: [preview] })] },
    { id: "nested_zone", target: "point", release: [zone({ ...field, at: "point", onPulse: [preview] })] },
    { id: "unsafe", target: "point", release: [area({ ...hit, at: "point", target: "party" })] },
    { id: "repeat_point", target: "point", release: [repeat(2, "1t", [preview]), impact] },
    { id: "wrong_center", target: "self", release: [impact] },
    { id: "wrong_fx", release: [preview] },
    { id: "wrong_cast", cast: { duration: "1t", fx: { id: "spark", at: "point" } }, release: [damage(1)] },
  ];
  const rejected = check(invalid);
  assert.equal(rejected.status, 1);
  for (const skill of invalid) {
    assert.ok(rejected.stderr.includes(join(dir, skill.id + ".yml:")), rejected.stderr);
  }
});

test("the checker recognizes zone boundaries and validates Studio zone references", t => {
  const dir = mkdtempSync(join(tmpdir(), "skill-zone-fx-"));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  const effects = join(dir, "effects");
  mkdirSync(effects);
  const field = { radius: 4, duration: "4s", interval: "1s", onPulse: [damage(1)] } as const;
  const file = join(dir, "field.yml");
  function check(text: string, ...options: string[]) {
    writeFileSync(file, text);
    const run = spawnSync("java", ["-jar", jar, ...options, file], { encoding: "utf8" });
    if (run.error) throw run.error;
    return run;
  }
  const boundary = serialize({ id: "field", release: [zone({ ...field, fx: "tickstage:boundary" })] });
  const valid = check(boundary, "--effects", effects);
  assert.equal(valid.status, 0, valid.stderr);
  const studio = serialize({ id: "field", release: [zone({ ...field, fx: "studio:ice" })] });
  const standalone = check(studio);
  assert.equal(standalone.status, 0, standalone.stderr);
  const missing = check(studio, "--effects", effects);
  assert.equal(missing.status, 1);
  assert.match(missing.stderr, /studio:ice/);
  for (const fx of ["lightning_arc", "tickstage:guard_ring", { id: "studio:ice" }]) {
    const invalid = check(JSON.stringify({ id: "field", release: [{ zone: { ...field, fx } }] }));
    assert.equal(invalid.status, 1);
    assert.match(invalid.stderr, /\$\.release\[0\]\.zone\.fx/);
  }
});

test("Java accepts the generated summon, attack, formation, recall black hole and sentinel skills with seven bindings", t => {
  const base = mkdtempSync(join(tmpdir(), "swords-pack-cli-"));
  t.after(() => rmSync(base, { recursive: true, force: true }));
  const root = join(base, "swords");
  const script = fileURLToPath(new URL("../examples/swords-pack.ts", import.meta.url));
  const generated = spawnSync(process.execPath, [script, root], { encoding: "utf8" });
  assert.equal(generated.status, 0, generated.stderr);
  const valid = spawnSync("java", ["-jar", jar, "--pack", root], { encoding: "utf8" });
  assert.equal(valid.status, 0, valid.stderr);
  assert.match(valid.stdout, /OK pack 7 /);
  assert.match(valid.stdout, /OK bindings 7 /);
});

test("the Java checker links the standalone frostward example", t => {
  const base = mkdtempSync(join(tmpdir(), "frostward-pack-cli-"));
  t.after(() => rmSync(base, { recursive: true, force: true }));
  const root = join(base, "frostward");
  const script = fileURLToPath(new URL("../examples/frostward.ts", import.meta.url));
  const generated = spawnSync(process.execPath, [script, root], { encoding: "utf8" });
  assert.equal(generated.status, 0, generated.stderr);
  const valid = spawnSync("java", ["-jar", jar, "--pack", root], { encoding: "utf8" });
  assert.equal(valid.status, 0, valid.stderr);
  assert.match(valid.stdout, /OK pack 4 /);
  assert.match(valid.stdout, /OK passives 1 /);
  assert.match(valid.stdout, /OK bindings 3 /);
});

const previewJar = fileURLToPath(new URL("../../preview/target/skill-preview.jar", import.meta.url));

test("Java preview binds fragment formulas in the caller scope and preserves arithmetic grouping", async () => {
  const strike = defineFragment({
    id: "test:strike", params: { base: "required", scale: "skill.level - 1", adjustment: -2 },
    effects: [when(compare(param("scale"), ">", 0), [
      damage("param.base * param.scale + param.adjustment", { onDamage: [heal("-param.adjustment")] }),
    ])],
  });
  const echo = defineFragment({
    id: "test:echo", params: { raw: 8 },
    effects: [use(strike, { base: param("raw"), scale: 1, adjustment: -3 })],
  });
  const skill = defineSkill({
    id: "test:duet", maxLevel: 3,
    fragments: {
      hit: {
        params: { power: "required", bonus: 1 },
        effects: [use(strike, { base: "param.power + param.bonus" })],
      },
    },
    release: [call("hit", { power: "caster.attack * 3 - target.armor" }), use(echo)],
  });
  const replay = await previewSkill({ skills: [skill], fragments: [echo, strike] }, {
    skill: skill.id, level: 3, targets: 1, caster: { attack: 4 }, target: { armor: 1 }, ticks: 2,
  });
  assert.deepEqual(replay.events.filter(event => event.type === "hit").map(event => event.actual), [22, 5]);
  assert.deepEqual(replay.events.filter(event => event.type === "heal").map(event => event.actual), [2, 3]);
});

test("Java preview records charge, release, damage and resource changes", async () => {
  assert.ok(existsSync(previewJar), "Build the preview tool with mvn -o -pl preview -am package first");
  const replay = await previewSkill(emberblade, {
    skill: "emberblade:flare", ticks: 24, release: 15, distance: 3, targets: 1, seed: -42,
    caster: { attack: 6, crit_chance: 0 }, target: { armor: 4 }, resources: { "emberblade:heat": 50 },
  });
  assert.equal(replay.schema, "tickstage-skill-preview/v1");
  assert.equal(replay.skill.target, "aim");
  assert.equal(replay.combo, undefined);
  assert.equal(replay.scene, undefined);
  assert.ok(replay.frames.every(frame => frame.step === 0));
  assert.equal(replay.frames.length, 25);
  assert.equal(replay.frames[5].phase, "charge");
  assert.equal(replay.frames[14].resources["emberblade:heat"], 50);
  assert.equal(replay.frames[15].resources["emberblade:heat"], 20);
  assert.ok(replay.events.some(event => event.type === "hit" && event.actual === 6));
  const cancelled = await previewSkill(emberblade, {
    skill: "emberblade:flare", jar: previewJar, ticks: 30, interrupt: 5, mode: "internal",
    resources: { "emberblade:heat": 50 },
  });
  assert.equal(cancelled.mode, "internal");
  assert.equal(cancelled.frames[30].resources["emberblade:heat"], 50);
  assert.ok(cancelled.events.some(event => event.type === "interrupt"));
  assert.ok(!cancelled.events.some(event => event.type === "hit"));
});

test("Java preview runs Emberblade assault and checks the actual recovery and combo window", async () => {
  const options = {
    combo: "emberblade:assault", press: [8], distance: 7, ticks: 40, targets: 1, caster: { attack: 6 },
  } as const;
  const replay = await previewSkill(emberblade, options);
  assert.equal(replay.combo?.id, options.combo);
  assert.deepEqual(replay.combo.steps.map(step => step.id), ["emberblade:rush", "emberblade:cleave"]);
  assert.deepEqual(replay.skill, replay.combo.steps[0]);
  assert.equal(replay.frames[0].step, 0);
  assert.equal(replay.frames[7].step, 0);
  assert.equal(replay.frames[8].step, 1);
  assert.equal(replay.frames[8].actors.find(actor => actor.id === "caster")?.x, 6);
  assert.deepEqual(replay.events.filter(event => event.type === "hit").map(e => [e.tick, e.id, e.actual]),
    [[8, "emberblade:cleave", 5]]);
  assert.equal(replay.frames[8].resources["emberblade:heat"], 30);

  await assert.rejects(previewSkill(emberblade, { ...options, press: [5] }), /RECOVERING|后摇/);
  await assert.rejects(previewSkill(emberblade, { ...options, press: [31] }), /过期|窗口/);
  const html = await previewHtml(emberblade, { ...options, press: [30] });
  assert.match(html, /emberblade:assault/);
});

test("Java preview passes multiple press ticks and the same level to every step", async () => {
  const combo = "emberblade:guarded";
  const pack = {
    ...emberblade,
    combos: [...emberblade.combos, { id: combo, steps: [comboStep("emberblade:guard"), ...emberblade.combos[0].steps] }],
    skills: emberblade.skills.map(skill => ({ ...skill, maxLevel: 2 })),
  };
  const options = { combo, press: [4, 12], level: 2, ticks: 15, distance: 7 };
  const replay = await previewSkill(pack, options);
  assert.deepEqual(replay.combo?.steps.map(skill => skill.level), [2, 2, 2]);
  assert.deepEqual([0, 4, 12].map(tick => replay.frames[tick].step), [0, 1, 2]);
  const limited = pack.skills.map(skill => skill.id === "emberblade:cleave" ? { ...skill, maxLevel: 1 } : skill);
  await assert.rejects(previewSkill({ ...pack, skills: limited }, options), /emberblade:cleave.*等级上限/);
});

test("Java preview accepts literal paths, propagates stderr and removes temporary packs", async t => {
  const root = mkdtempSync(join(tmpdir(), "preview SDK & files-"));
  const original = process.env.TMPDIR;
  t.after(() => {
    if (original === undefined) delete process.env.TMPDIR;
    else process.env.TMPDIR = original;
    rmSync(root, { recursive: true, force: true });
  });
  process.env.TMPDIR = root;
  const effects = join(root, "Studio exports");
  mkdirSync(effects);
  copyFileSync(new URL("../../fx-runtime/src/test/resources/playback/valid/minimal.fxp.json", import.meta.url),
    join(effects, "fixture.fxp.json"));
  const pack = { skills: [{ id: "show", release: [fx("fixture")] }] };
  const options = { skill: "show", effects, packSha1: "0".repeat(40), ticks: 24 };
  const html = await previewHtml(pack, options);
  assert.match(html, /<!doctype html>/i);
  assert.match(html, /tickstage-skill-preview\/v1/);
  assert.ok(!html.includes("__TICKSTAGE_TRACE__"));
  await assert.rejects(previewSkill(pack, { ...options, packSha1: "1".repeat(40) }),
    (err: Error & { stderr?: string }) => !!err.stderr?.includes("version_mismatch"));
  assert.deepEqual(readdirSync(root), ["Studio exports"]);
});

test("Java preview rejects a resource pack whose digest differs from the effect", async t => {
  const root = mkdtempSync(join(tmpdir(), "preview-hash-"));
  t.after(() => rmSync(root, { recursive: true, force: true }));
  copyFileSync(new URL("../../fx-runtime/src/test/resources/playback/valid/minimal.fxp.json", import.meta.url),
    join(root, "fixture.fxp.json"));
  const resourcePack = join(root, "other pack.zip");
  const zip = Buffer.alloc(22);
  zip.writeUInt32LE(0x06054b50);
  writeFileSync(resourcePack, zip);
  const pack = { skills: [{ id: "show", release: [fx("fixture")] }] };
  await assert.rejects(previewSkill(pack, {
    skill: "show", effects: root, resourcePack, packSha1: "0".repeat(40),
  }), (error: Error & { code?: number; stderr?: string }) => error.code === 1 && !!error.stderr?.includes("资源包"));
});

test("the HTML example writes one new replay and refuses to replace it", t => {
  const root = mkdtempSync(join(tmpdir(), "preview-example-"));
  t.after(() => rmSync(root, { recursive: true, force: true }));
  const output = join(root, "preview.html");
  const script = fileURLToPath(new URL("../examples/preview.ts", import.meta.url));
  const run = () => spawnSync(process.execPath, [script, output], { cwd: root, encoding: "utf8" });
  const created = run();
  assert.equal(created.status, 0, created.stderr);
  assert.match(readFileSync(output, "utf8"), /emberblade:cleave/);
  writeFileSync(output, "keep");
  assert.notEqual(run().status, 0);
  assert.equal(readFileSync(output, "utf8"), "keep");
});

test("the Studio kit pins one archive, validates a three-stage object combo and refuses stale inputs", t => {
  const root = mkdtempSync(join(tmpdir(), "studio-kit-"));
  t.after(() => rmSync(root, { recursive: true, force: true }));
  const contents = join(root, "pack");
  const assets = join(contents, "assets", "testfx");
  for (const folder of ["items/fixture", "models/item", "textures/item"]) {
    mkdirSync(join(assets, folder), { recursive: true });
  }
  for (const name of ["a", "b"]) {
    writeFileSync(join(assets, "items/fixture", name + ".json"),
      JSON.stringify({ model: { type: "minecraft:model", model: "testfx:item/tile" } }));
  }
  writeFileSync(join(assets, "models/item/tile.json"),
    JSON.stringify({ parent: "minecraft:item/generated", textures: { layer0: "testfx:item/tile" } }));
  const png = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR4nGNouPP/PwAHlgNblkwzEwAAAABJRU5ErkJggg==";
  writeFileSync(join(assets, "textures/item/tile.png"), Buffer.from(png, "base64"));
  const archive = join(root, "resourcepack.zip");
  const jarTool = spawnSync("jar", ["--create", "--file", archive, "-C", contents, "assets"], { encoding: "utf8" });
  assert.equal(jarTool.status, 0, jarTool.stderr);
  const data = readFileSync(archive);
  const hash = (key: string) => createHash(key).update(data).digest("hex");
  const source = JSON.parse(readFileSync(new URL("../../fx-runtime/src/test/resources/playback/valid/minimal.fxp.json",
    import.meta.url), "utf8"));
  source.resourcePack = { sha1: hash("sha1"), sha256: hash("sha256") };
  const ids = ["rune_crystal", "frost_lantern"];
  mkdirSync(join(root, "effects"));
  for (const id of ids) {
    source.effect.id = id;
    writeFileSync(join(root, "effects", id + ".fxp.json"), JSON.stringify(source));
  }
  const script = fileURLToPath(new URL("../examples/studio.ts", import.meta.url));
  const generate = (dest: string) => spawnSync(process.execPath, [script, dest, root], { encoding: "utf8" });
  const kit = join(root, "out");
  const run = generate(kit);
  assert.equal(run.status, 0, run.stderr);
  assert.deepEqual(readFileSync(join(kit, "resourcepack.zip")), data);
  const server = join(kit, "plugins", "TickstageSkill");
  assert.ok(readFileSync(join(server, "config.yml"), "utf8").includes(hash("sha1")));
  const checked = spawnSync("java", ["-jar", jar, "--pack", server, "--pack-sha1", hash("sha1")], { encoding: "utf8" });
  assert.equal(checked.status, 0, checked.stderr);
  assert.match(checked.stdout, /OK bindings 3/);
  assert.match(checked.stdout, /OK combos 1/);
  const comboHtml = readFileSync(join(kit, "preview/prism_sequence.html"), "utf8");
  const matchCombo = comboHtml.match(/<script type="application\/json" id="trace">(.*?)<\/script>/);
  assert.ok(matchCombo);
  const trace = JSON.parse(matchCombo[1]) as import("../src/preview.ts").SkillPreview;
  assert.equal(trace.combo?.id, "prism:sequence");
  assert.deepEqual(trace.events.filter(e => e.type === "cast").map(e => e.tick), [0, 24, 58]);
  assert.deepEqual(trace.events.filter(e => e.type === "release").map(e => e.tick), [4, 24, 58]);
  const hits = trace.events.filter(e => e.type === "hit");
  assert.ok(hits.length > 0 && hits.every(e => e.tick > 24 && e.tick < 58 && e.actual === 5));
  assert.ok(trace.scene);
  const scene = trace.scene;
  assert.equal(scene.assets.sha256, hash("sha256"));
  assert.deepEqual(scene.sounds.map(sound => sound.tick), [4, 26, 58]);
  const cues = trace.events.filter(e => e.type === "fx");
  assert.deepEqual(cues.map(e => [e.tick, e.id, e.to]), [
    [4, "frost_lantern", "caster"], [26, "rune_crystal", "enemy1"], [58, "frost_lantern", "caster"],
  ]);
  assert.equal(new Set(cues.map(e => e.instance)).size, 3);
  for (const cue of cues) {
    const pose = scene.frames[cue.tick + 10].find(p => p.instance === cue.instance);
    assert.equal(pose?.model, "testfx:fixture/b");
    assert.equal(pose?.anchor[0], cue.to === "enemy1" ? 9 : 0);
    assert.equal(scene.frames[cue.tick + 20].some(p => p.instance === cue.instance), false);
    const emissions = scene.emissions.filter(e => e.instance === cue.instance);
    assert.deepEqual(emissions.map(e => e.tick), [cue.tick + 10, cue.tick + 10]);
    assert.ok(scene.sounds.some(sound => sound.instance === cue.instance && sound.tick === cue.tick));
  }
  for (const id of ids) {
    const html = readFileSync(join(kit, "preview", id + ".html"), "utf8");
    const match = html.match(/<script type="application\/json" id="trace">(.*?)<\/script>/);
    assert.ok(match);
    const trace = JSON.parse(match[1]);
    assert.equal(trace.scene.assets.sha256, hash("sha256"));
    assert.equal(trace.scene.assets.textures["testfx:item/tile"], png);
    assert.equal(trace.scene.frames.length, trace.frames.length);
    const tick = trace.skill.windup;
    if (id === "rune_crystal") {
      const hits = trace.events.filter((e: { type: string; to: string }) => e.type === "hit" && e.to === "enemy1");
      assert.deepEqual(hits.map((e: { tick: number }) => e.tick - tick), [0, 18, 36, 54, 72, 90, 100]);
      assert.equal(hits.at(-1).actual, 8);
    }
    assert.equal(trace.scene.frames[tick][0].effect, id);
    assert.equal(trace.scene.frames[tick + 10][0].model, "testfx:fixture/b");
    assert.equal(trace.scene.frames[tick + 20].length, 0);
    assert.equal(trace.scene.emissions.length, 2);
    assert.equal(trace.scene.sounds[0].tick, tick);
    assert.ok(!html.includes("__TICKSTAGE_VIEWER3D__"));
    assert.ok(html.includes("function createStudioView("));
  }
  assert.notEqual(generate(kit).status, 0);
  writeFileSync(archive, "stale");
  const stale = join(root, "rejected");
  assert.notEqual(generate(stale).status, 0);
  assert.ok(!existsSync(stale));
});

test("high-level objectGroup generates a standalone pack accepted by the Java checker", t => {
  const base = mkdtempSync(join(tmpdir(), "object-group-"));
  t.after(() => rmSync(base, { recursive: true, force: true }));
  const root = join(base, "orbs");
  const script = fileURLToPath(new URL("../examples/orbs-pack.ts", import.meta.url));
  const generated = spawnSync(process.execPath, [script, root], { encoding: "utf8" });
  assert.equal(generated.status, 0, generated.stderr);
  const check = spawnSync("java", ["-jar", jar, "--pack", root], { encoding: "utf8" });
  assert.equal(check.status, 0, check.stderr);
  assert.match(check.stdout, /OK pack 4 /);
  assert.match(check.stdout, /OK bindings 4 /);
});

test("every mechanism discovery example compiles with its dependencies in Java", async t => {
  const { compilePack, mechanismCatalog } = await import("../src/index.ts");
  const root = mkdtempSync(join(tmpdir(), "mechanisms-"));
  t.after(() => rmSync(root, { recursive: true, force: true }));
  const files = compilePack({
    skills: Object.entries(mechanismCatalog.actions).map(([key, { example }]): Skill => ({
      id: "demo:" + key.toLowerCase(), release: [example],
      ...(key === "dash" || key === "telegraph" ? { target: "aim" } : {}),
      ...(key === "call" ? { fragments: { strike: [damage(2)] } } : {}),
    })),
    fragments: [{ id: "demo:strike", effects: [damage(2)] }],
    statuses: [{ id: "chill", duration: "2s" }],
    resources: { mana: { max: 100 } },
  });
  for (const dir of ["skills", "fragments", "statuses"]) mkdirSync(join(root, dir));
  for (const [name, text] of Object.entries(files)) writeFileSync(join(root, name), text);
  const check = spawnSync("java", ["-jar", jar, "--pack", root], { encoding: "utf8" });
  assert.equal(check.status, 0, check.stderr);
  assert.ok(check.stdout.includes("OK pack " + Object.keys(mechanismCatalog.actions).length + " "));
});

test("animated object path and first-damage callback compile together in Java", async t => {
  const { objectGroup } = await import("../src/index.ts");
  const root = mkdtempSync(join(tmpdir(), "object-callback-"));
  t.after(() => rmSync(root, { recursive: true, force: true }));
  const group = objectGroup({
    id: "test:probe", verbs: { fire: "seek" },
    motion: { path: [
      { tick: 0, local: [0, 1, 0] },
      { tick: 10, local: [0, 2, 1], c1: [1, 2, 0], c2: [0, 2, 2], easing: "easeInOut" },
    ] },
    onDamage: [when(compare("skill.level", ">", 0), [heal(2)], [fx("lightning_arc")])],
  });
  const yaml = join(root, "probe.yml");
  writeFileSync(yaml, serialize(group.summon({ id: "summon" })));
  const valid = spawnSync("java", ["-jar", jar, yaml], { encoding: "utf8" });
  assert.equal(valid.status, 0, valid.stderr);
  const invalid = JSON.parse(readFileSync(yaml, "utf8"));
  invalid.release[0].spawn.onDamage[0].else = [{ damage: 1 }];
  writeFileSync(yaml, JSON.stringify(invalid));
  const rejected = spawnSync("java", ["-jar", jar, yaml], { encoding: "utf8" });
  assert.equal(rejected.status, 1, rejected.stderr);
});

test("Java checks staged formation boundaries and multi-target options on SDK output", async t => {
  const { objectGroup } = await import("../src/index.ts");
  const formation = { columns: 3, spacing: 1.2, rowHeight: 1, height: 1, forward: 1, arc: 1, duration: 12 };
  const group = objectGroup({ id: "probe:group", count: 6, verbs: { fire: "seek", line: "formation" },
    maxTargets: 3, retarget: true, motion: { formation, stages: [{ tick: 12, formation }] } });
  const skill = JSON.parse(serialize(group.summon({ id: "deploy" })));
  const dir = mkdtempSync(join(tmpdir(), "skill-formation-"));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  const file = join(dir, "deploy.yml");
  function check(ok: boolean) {
    writeFileSync(file, JSON.stringify(skill));
    const run = spawnSync("java", ["-jar", jar, file], { encoding: "utf8" });
    assert.equal(run.status === 0, ok, run.stdout + run.stderr);
  }
  check(true);
  const spawn = skill.release[0].spawn;
  spawn.maxTargets = 9;
  check(false);
  spawn.maxTargets = 3;
  spawn.motion.stages[0].tick = 11;
  check(false);
});

test("Java accepts serialized object counters and rejects writes to shared frames in callbacks", async t => {
  const { objectGroup, objectWhen, objectSet, objectAdd } = await import("../src/index.ts");
  const key = "var.object.hits";
  const group = objectGroup({ id: "probe:counter", verbs: { fire: "seek" },
    onDamage: [objectAdd(key, 1), objectWhen(compare(key, ">=", 2), [heal(key), objectSet(key, 0)])] });
  const skill = JSON.parse(serialize(group.summon({ id: "deploy" })));
  const dir = mkdtempSync(join(tmpdir(), "skill-counter-"));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  const file = join(dir, "deploy.yml");
  for (const scope of ["object", "owner", "cast"]) {
    skill.release[0].spawn.onDamage[1].then[1].set.key = "var." + scope + ".hits";
    writeFileSync(file, JSON.stringify(skill));
    const run = spawnSync("java", ["-jar", jar, file], { encoding: "utf8" });
    assert.equal(run.status === 0, scope === "object", run.stdout + run.stderr);
  }
});

test("PvE scheduler, targeted counter and single zone resolution compile together", async t => {
  const { compilePack, telegraph } = await import("../src/index.ts");
  const root = mkdtempSync(join(tmpdir(), "pve-composition-"));
  t.after(() => rmSync(root, { recursive: true, force: true }));
  const shape = { at: "caster", shape: "sector", radius: 12, height: 4, angle: 90 } as const;
  const cut = area({ ...shape, target: "mob_players", effects: [damage(5)] });
  const files = compilePack({ skills: [
    { id: "test:combo", target: "aim", release: [
      timeline(at("0t", telegraph(shape)), at("4t", cut)),
      repeat(2, "3t", [cut]),
      projectile({ target: "mob_players", range: 8, speed: 12, onHit: [damage(3)] }),
    ] },
    { id: "test:counter", target: { type: "mob_player", range: 12 }, release: [damage(6)] },
    { id: "test:ring", target: "point", release: [zone({
      at: "point", target: "mob_players", radius: 3, duration: "4s", interval: "2t",
      onResolve: {
        min: 2, members: [damage("18 / zone.count")],
        otherwise: { at: "point", target: "mob_players", radius: 12, effects: [damage(16)] },
      },
    })] },
  ] });
  mkdirSync(join(root, "skills"));
  for (const [name, text] of Object.entries(files)) writeFileSync(join(root, name), text);
  const check = spawnSync("java", ["-jar", jar, "--pack", root], { encoding: "utf8" });
  assert.equal(check.status, 0, check.stderr);
  assert.match(check.stdout, /OK pack 3 /);
});

test("Java validates impact-only shared and local fragments with ranked recipients", async t => {
  const { compilePack } = await import("../src/index.ts");
  const dir = mkdtempSync(join(tmpdir(), "impact-selection-"));
  t.after(() => rmSync(dir, { recursive: true, force: true }));
  const field = { at: "point", target: "mob_players", radius: 3, where: compare(stacks("mark"), ">=", 1), limit: 3 } as const;
  const files = compilePack({
    statuses: [{ id: "mark", duration: "20t" }],
    fragments: [{ id: "pool", effects: [
      zone({ ...field, sort: "lowestHealth", duration: "20t", interval: "2t", onExpire: [damage(7)] }),
    ] }],
    skills: [{
      id: "shatter", target: { type: "mob_player", range: 20 },
      fragments: { burst: [area({ ...field, sort: "farthest", effects: [damage(3)] }), use("pool")] },
      release: [projectile({ target: "mob_players", speed: 20, range: 20, onHit: [call("burst")] })],
    }],
  });
  for (const [name, data] of Object.entries(files)) {
    const file = join(dir, name);
    mkdirSync(join(file, ".."), { recursive: true });
    writeFileSync(file, data);
  }
  const check = spawnSync("java", ["-jar", jar, "--pack", dir], { encoding: "utf8" });
  assert.equal(check.status, 0, check.stderr);
  assert.match(check.stdout, /OK pack 1 /);
});
