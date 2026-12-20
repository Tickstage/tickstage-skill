#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")"
root=$PWD
case "$*" in
  '') ;;
  --offline) export npm_config_offline=true ;;
  *) echo '用法 ./assemble.sh [--offline]' >&2; exit 2 ;;
esac
mkdir -p target/dist
stage=$(mktemp -d "$root/target/assemble.XXXXXXXX")
trap 'rm -rf "$stage"' EXIT
out="$stage/out"
mkdir "$out"

cp pom.xml "$stage/"
mkdir "$stage/examples"
cp -R examples/warden examples/eclipse "$stage/examples/"
for module in core compiler simulation fx-format fx-runtime paper preview; do
  mkdir "$stage/$module"
  cp -R "$module/src" "$module/pom.xml" "$stage/$module/"
done
mkdir "$stage/sdk"
cp -R sdk/src sdk/examples sdk/test sdk/package*.json sdk/tsconfig*.json "$stage/sdk/"
cd "$stage"
version=$(node -p "require('./sdk/package.json').version")
node -e '
  const lock=require("./sdk/package-lock.json");
  if ([lock.version,lock.packages[""].version].some(v=>v!==process.argv[1])) throw Error("SDK lock version mismatch");
' "$version"
mvn -B -ntp "$@" verify
(
  cd sdk
  npm ci --no-audit --no-fund
  npm test
  npm run build
  npm run test:java
)
mkdir -p "$stage/consumer"
javac --release 21 -proc:none -cp paper/target/TickstageSkill.jar -d "$stage/consumer" "$root/examples/ExternalSkills.java"
tools="$stage/Tools"
mkdir -p "$tools/preview/target" "$tools/replays"
cp compiler/target/skill-check.jar "$root/examples/ExternalSkills.java" "$tools/"
cp preview/target/skill-preview.jar "$tools/preview/target/"
mkdir "$tools/sdk"
cp -R sdk/src sdk/examples sdk/dist "$tools/sdk/"
cp -R "$root/agent" "$tools/agent"
mkdir -p "$tools/examples"
cp "$root/examples/advanced.yml" "$tools/"
cp "$root/examples/advanced.yml" "$tools/sdk/examples/studio-config.yml"
cp paper/target/TickstageSkill.jar "$out/"
jar tf "$out/TickstageSkill.jar" >"$stage/contents"
if grep -q '^studio/fx/player/' "$stage/contents"; then exit 1; fi
grep -q '^dev/tickstage/skill/embedded/fx/bukkit/EmbeddedFx.class$' "$stage/contents"
if grep -Eq '^(skills/|statuses/|combos/|fragments/|bindings.yml|passives.yml|resources.yml)' "$stage/contents"; then exit 1; fi
cp "$root/examples/swords-scenario.json" "$tools/agent/"
cp "$root/examples/ObjectLoad.java" "$tools/"
ts="$tools/sdk/node_modules/typescript"
mkdir -p "$ts/lib"
cp sdk/node_modules/typescript/{LICENSE.txt,ThirdPartyNoticeText.txt,package.json} "$ts/"
cp sdk/node_modules/typescript/lib/{typescript.js,lib*.d.ts} "$ts/lib/"
node -e '
  const pkg=require("./sdk/package.json");
  delete pkg.devDependencies;
  pkg.scripts=Object.fromEntries(Object.entries(pkg.scripts).filter(([name])=>name.startsWith("example")));
  console.log(JSON.stringify(pkg,null,2));
' > "$tools/sdk/package.json"
test "$(java -jar "$tools/skill-check.jar" --version)" = "$version"
test "$(java -jar "$tools/preview/target/skill-preview.jar" --version)" = "$version"
unzip -p "$out/TickstageSkill.jar" plugin.yml | grep -Fx "version: '$version'"
sdkRoot="$stage/portable/skill-sdk"
mkdir -p "$sdkRoot/licenses"
cp -R "$tools/sdk/"{src,dist,examples,package.json} "$sdkRoot/"
cp "$tools/skill-check.jar" "$tools/preview/target/skill-preview.jar" "$sdkRoot/"
cp "$ts/LICENSE.txt" "$sdkRoot/licenses/LICENSE-TypeScript.txt"
cp "$ts/ThirdPartyNoticeText.txt" "$sdkRoot/licenses/"
cp "$stage/compiler/src/main/java/dev/tickstage/skill/cli/"LICENSE-*.txt "$sdkRoot/licenses/"
cp "$stage/fx-format/src/main/resources/META-INF/LICENSE-TickstageFX.txt" "$sdkRoot/licenses/"
(cd sdk && npm pack --ignore-scripts --silent --pack-destination "$tools")

archive() {
  jar --create --no-manifest --file "$out/TickstageSkill-$1.zip" -C "$stage/$1" .
}

jar --create --no-manifest --file "$out/TickstageSkill-SDK.zip" -C "$stage/portable" skill-sdk
node "$root/.github/check_sdk.mjs" "$out/TickstageSkill-SDK.zip" "$version"

bundle() {
  local name=$1 generator=$2 combo=$3
  local plugins="$stage/$name/plugins"
  local pack="$plugins/TickstageSkill"
  mkdir -p "$plugins"
  if [[ "$name" == Play ]]; then
    mkdir "$pack"
    (cd "$pack" && jar -xf "$stage/paper/target/TickstageSkill-examples.zip")
    cp "$root/examples/play/"{bindings,passives}.yml "$pack/"
  else
    node "sdk/examples/$generator.ts" "$pack"
  fi
  cp paper/src/main/resources/config.yml "$pack/"
  archive "$name"

  local unpack="$stage/check-$name"
  mkdir "$unpack"
  (cd "$unpack" && jar -xf "$out/TickstageSkill-$name.zip")
  pack="$unpack/plugins/TickstageSkill"
  java -jar "$tools/skill-check.jar" --pack "$pack" --config "$pack/config.yml"
  local args=(--pack "$pack" --config "$pack/config.yml" --combo "$combo" --press 10 --caster attack=6 --distance 7 --targets 3)
  local preview="$tools/preview/target/skill-preview.jar"
  java -jar "$preview" "${args[@]}" > "$unpack/replay.json"
  node -e '
    const replay = require(process.argv[1]);
    if (replay.combo?.id !== process.argv[2] || !replay.frames.some(f => f.step === 1) ||
        !replay.events.some(e => e.type === "hit" && e.tick >= 10 && e.actual > 0))
      throw Error("连招未衔接或没有产生实际伤害 " + process.argv[2]);
  ' "$unpack/replay.json" "$combo"
  java -jar "$preview" "${args[@]}" --format html > "$tools/replays/$name.html"
}

bundle Play - gale_style
bundle Emberblade emberblade emberblade:assault
bundle Storm pack storm:pair
mkdir -p "$stage/Swords/plugins"
node sdk/examples/swords-pack.ts "$stage/Swords/plugins/TickstageSkill"
cp paper/src/main/resources/config.yml "$stage/Swords/plugins/TickstageSkill/"
cp "$root/examples/displays/Swords.yml" "$stage/Swords/plugins/TickstageSkill/config.yml"
archive Swords
mkdir "$stage/check-Swords"
(cd "$stage/check-Swords" && jar -xf "$out/TickstageSkill-Swords.zip")
java -jar "$tools/skill-check.jar" --pack "$stage/check-Swords/plugins/TickstageSkill"
cp "$root/examples/SwordTrace.java" "$tools/"
java -cp "$tools/preview/target/skill-preview.jar" "$tools/SwordTrace.java" "$stage/check-Swords/plugins/TickstageSkill" > "$tools/replays/swords.tsv" 2> "$tools/replays/swords.log" || { cat "$tools/replays/swords.log" >&2; exit 1; }
node "$tools/agent/agent.mjs" replay "$stage/check-Swords/plugins/TickstageSkill" "$tools/agent/swords-scenario.json" "$tools/replays/Swords.html"
mkdir -p "$stage/Gallery/plugins"
node sdk/examples/gallery-pack.ts "$stage/Gallery/plugins/TickstageSkill"
cp "$root/examples/displays/Gallery.yml" "$stage/Gallery/plugins/TickstageSkill/config.yml"
archive Gallery
mkdir "$stage/check-Gallery"
(cd "$stage/check-Gallery" && jar -xf "$out/TickstageSkill-Gallery.zip")
gallery="$stage/check-Gallery/plugins/TickstageSkill"
java -jar "$tools/skill-check.jar" --pack "$gallery" --config "$gallery/config.yml"
cp -R "$root/editor" "$tools/editor"
cp "$root/examples/gallery-scenario.json" "$tools/agent/"
node "$tools/editor/check.mjs" "$stage/studio-example.yml"
java -jar "$tools/skill-check.jar" "$stage/studio-example.yml"
node "$tools/agent/agent.mjs" scenario "$gallery" "$tools/agent/gallery-scenario.json" > "$stage/gallery-check.json"
node "$tools/agent/agent.mjs" replay "$gallery" "$tools/agent/gallery-scenario.json" "$tools/replays/Gallery.html"
node "$tools/agent/agent.mjs" chase "$gallery" astral:halo "$tools/agent/astral-scenario.json" > "$stage/astral-check.json"
archive Tools
mkdir "$stage/check-tools"
(
  cd "$stage/check-tools"
  jar -xf "$out/TickstageSkill-Tools.zip"
  test "$(java -jar skill-check.jar --version)" = "$version"
  node agent/agent.mjs --version | node -e '
    const info=JSON.parse(require("node:fs").readFileSync(0,"utf8"));
    if(!info.ok || info.version!==process.argv[1]) throw Error("Tools version mismatch");
  ' "$version"
  node agent/check.mjs
  node agent/check-chase.mjs "$stage/check-Swords/plugins/TickstageSkill"
  node agent/agent.mjs scenario "$stage/check-Swords/plugins/TickstageSkill" agent/swords-scenario.json > swords-report.json || { head -c 2000 swords-report.json; exit 1; }
  node sdk/examples/preview.ts replay.html
  test -s replay.html
  echo '{"private":true}' > package.json
  npm install --offline --ignore-scripts --no-audit --no-fund ./tickstage-skill-sdk-*.tgz
  node --input-type=module -e '
    import { param } from "@tickstage/skill-sdk";
    import { previewSkill } from "@tickstage/skill-sdk/preview";
    if (param("power") !== "param.power" || typeof previewSkill !== "function") process.exit(1);
  '
)
node "$root/examples/package-content.mjs" "$stage" "$root/examples/displays"
warden="$stage/Warden/plugins/TickstageSkill"
mkdir -p "$warden/packs"
cp -R "$root/examples/warden" "$warden/packs/"
java -jar "$tools/skill-check.jar" --packs "$warden"
eclipse="$stage/Eclipse/plugins/TickstageSkill"
mkdir -p "$eclipse/packs"
cp -R "$root/examples/eclipse" "$eclipse/packs/"
java -jar "$tools/skill-check.jar" --packs "$eclipse"
mkdir "$stage/combined"
for name in Play Storm Emberblade Swords Gallery Warden Eclipse; do
  archive "$name"
  (cd "$stage/combined" && jar -xf "$out/TickstageSkill-$name.zip")
done
test ! -e "$stage/combined/plugins/TickstageSkill/config.yml"
test ! -e "$stage/combined/plugins/TickstageSkill.jar"
java -jar "$tools/skill-check.jar" --packs "$stage/combined/plugins/TickstageSkill"
rm -f "$root/target/dist/TickstageSkill-Classes.zip"
mv "$out"/*.jar "$out"/*.zip "$root/target/dist/"
echo "已生成 TickstageSkill.jar、内容包 Play、Emberblade、Storm、Swords、Gallery、Warden、Eclipse、独立 SDK 和离线工具包 Tools，目录 $root/target/dist"
