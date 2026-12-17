import assert from "node:assert/strict";
import { spawnSync } from "node:child_process";
import { existsSync, mkdirSync, mkdtempSync, rmSync, writeFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { test } from "node:test";
import { fileURLToPath } from "node:url";
import { chainLightning, swordRain } from "../examples/skills.ts";
import {
  area, at, call, compare, damage, dash, defineSkill, delay, heal, knockback, not, or, pull, removeStatus,
  resource, serialize, status, timeline, when, zone,
} from "../src/index.ts";

const jar = fileURLToPath(new URL("../../compiler/target/skill-check.jar", import.meta.url));

test("the Java compiler accepts generated skills and rejects an invalid mark", t => {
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
  write("statuses/ember.yml", "id: ember\nduration: 4s\n");
  const resources = write("resources.yml", "mana: {max: 100}\n");
  function check(...files: string[]) {
    const run = spawnSync("java", ["-jar", jar, "--statuses", statuses, "--resources", resources, ...files],
      { encoding: "utf8" });
    if (run.error) throw run.error;
    return run;
  }
  const condition = or(compare("caster.attack * 2", ">=", "target.health"), not(compare("caster.attack", "==", 1)));
  const drain = defineSkill({
    id: "drain",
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
    id: "shot", cast: { duration: "2t" }, charge: { min: "0.1s", max: "2s", maxScale: 2 },
    recovery: { duration: "6t" }, release: [damage(10)],
  });
  const move = defineSkill({
    id: "move",
    release: [timeline(at("0t", dash(3))), damage(10, { onDamage: [knockback({ distance: 5, easing: "easeOut" })] }), pull(1)],
  });
  const skills = [chainLightning, swordRain(), drain, ward, shot, move];
  const valid = check(...skills.map(skill => write(skill.id + ".yml", serialize(skill))));
  assert.equal(valid.status, 0, valid.stderr);
  for (const skill of skills) assert.ok(valid.stdout.includes("OK " + skill.id + " "), valid.stdout);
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
});
