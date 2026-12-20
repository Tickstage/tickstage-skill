import assert from "node:assert/strict";
import {execFileSync} from "node:child_process";
import {mkdtempSync, mkdirSync, writeFileSync, rmSync, readFileSync, readdirSync, statSync} from "node:fs";
import {tmpdir} from "node:os";
import {join, dirname, resolve} from "node:path";
import {pathToFileURL} from "node:url";

const root = mkdtempSync(join(tmpdir(), "Tickstage SDK 离线 "));
const version = process.argv[3];
try {
  execFileSync("jar", ["xf", resolve(process.argv[2])], {cwd: root});
  assert.deepEqual(readdirSync(root), ["skill-sdk"]);
  const sdk = join(root, "skill-sdk");
  const load = file => import(pathToFileURL(join(sdk, file)).href);
  assert.equal(JSON.parse(readFileSync(join(sdk, "package.json"), "utf8")).version, version);
  for (const file of ["LICENSE-TickstageFX.txt", "LICENSE-Gson.txt", "LICENSE-SnakeYAML.txt", "LICENSE-TypeScript.txt", "ThirdPartyNoticeText.txt"])
    assert.ok(statSync(join(sdk, "licenses", file)).size > 0);
  const {compilePacks, VERSION} = await load("src/index.ts");
  assert.equal(VERSION, version);
  assert.equal((await load("dist/index.js")).VERSION, version);
  const {eclipse} = await load("examples/eclipse.ts");
  const files = compilePacks([eclipse]);
  assert.ok(files["packs/eclipse/skills/eclipse~moon_well.yml"]);
  for (const [name, data] of Object.entries(files)) {
    const file = join(root, "content", name);
    mkdirSync(dirname(file), {recursive:true});
    writeFileSync(file, data);
  }
  const run = (...args) => execFileSync("java", ["-jar", ...args], {cwd:root, encoding:"utf8"}).trim();
  for (const name of ["skill-check.jar", "skill-preview.jar"])
    assert.equal(run(join("skill-sdk", name), "--version"), version);
  assert.match(run(join("skill-sdk", "skill-check.jar"), "--packs", "content"), /OK packs 1/);
  for (const file of ["src/preview.ts", "dist/preview.js"]) {
    const {previewSkill} = await load(file);
    const replay = await previewSkill({skills:[{id:"wave", release:[{damage:3}]}]}, {skill:"wave", distance:2, ticks:4});
    assert.equal(replay.skill.id, "wave");
  }
  console.log("OFFLINE_SDK PASS", version, process.platform, Object.keys(files).length);
} finally {
  rmSync(root, {recursive:true, force:true});
}
