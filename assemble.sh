#!/usr/bin/env bash
# 运行 ./assemble.sh [--offline]，使用 JDK 21、Maven 和 Node.js 24。
# target/dist 中的服务端包各自独立。新服任选一个解压到服务端根目录，不要叠加或覆盖已有服。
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

# 隔离旧 class、SDK 输出和本地服务器。只复制构建输入，不清空开发者的工作区。
cp pom.xml "$stage/"
for module in core compiler simulation fx-format fx-runtime paper preview; do
  mkdir "$stage/$module"
  cp -R "$module/src" "$module/pom.xml" "$stage/$module/"
done
mkdir "$stage/sdk"
cp -R sdk/src sdk/examples sdk/test sdk/package*.json sdk/tsconfig*.json "$stage/sdk/"
cd "$stage"
mvn -B -ntp "$@" verify
(
  cd sdk
  npm ci --no-audit --no-fund
  npm test
  npm run build
  npm run test:java
)
# 只用实际交付的插件 JAR 编译外部调用示例，防止源码可用而打包遗漏公开类型。
mkdir -p "$stage/consumer"
javac --release 21 -proc:none -cp paper/target/TickstageSkill.jar -d "$stage/consumer" "$root/examples/ExternalSkills.java"
tools="$stage/Tools"
mkdir -p "$tools/preview/target" "$tools/replays"
cp compiler/target/skill-check.jar "$root/examples/ExternalSkills.java" "$root/README.md" "$tools/"
# 保留 SDK 的默认预览器相对路径，解压后可直接用 node sdk/examples/preview.ts 回放。
cp preview/target/skill-preview.jar "$tools/preview/target/"
mkdir "$tools/sdk"
cp -R sdk/src sdk/examples sdk/dist "$tools/sdk/"
cp -R "$root/agent" "$tools/agent"
cp "$root/sdk/STUDIO.md" "$tools/sdk/"
mkdir -p "$tools/examples"
cp "$root/examples/PACKS.md" "$tools/examples/"
cp "$root/examples/advanced.yml" "$tools/"
cp "$root/examples/advanced.yml" "$tools/sdk/examples/studio-config.yml"
cp paper/target/TickstageSkill.jar "$out/"
jar tf "$out/TickstageSkill.jar" >"$stage/contents"
if grep -Eq '^(skills/|statuses/|combos/|fragments/|bindings.yml|passives.yml|resources.yml)' "$stage/contents"; then exit 1; fi
cp "$root/examples/swords-scenario.json" "$tools/agent/"
cp "$root/preview/SCENARIOS.md" "$tools/"
cp "$root/examples/ObjectLoad.java" "$root/examples/ObjectLoad.md" "$tools/"
# Node 24 executes the project source directly. Include the checker and standard library for offline typing.
ts="$tools/sdk/node_modules/typescript"
mkdir -p "$ts/lib"
cp sdk/node_modules/typescript/{LICENSE.txt,ThirdPartyNoticeText.txt,package.json} "$ts/"
cp sdk/node_modules/typescript/lib/{typescript.js,lib*.d.ts} "$ts/lib/"
# 编辑示例直接运行源码，供外部项目安装的编译版另装入 tgz。
echo '{"type":"module","private":true}' > "$tools/sdk/package.json"
(cd sdk && npm pack --ignore-scripts --silent --pack-destination "$tools")

archive() {
  jar --create --no-manifest --file "$out/TickstageSkill-$1.zip" -C "$stage/$1" .
}

# 只在试玩包内启用随插件维护的示例，普通 JAR 默认不接管按键和被动。
enable_examples() {
  local file=$1
  grep -q '^# - ' "$file"
  sed -e '/^# 默认/d' -e '/^\[\]$/d' -e 's/^# - /- /' "$file" > "$file.tmp"
  mv "$file.tmp" "$file"
}

bundle() {
  local name=$1 generator=$2 combo=$3
  local plugins="$stage/$name/plugins"
  local pack="$plugins/TickstageSkill"
  mkdir -p "$plugins"
  if [[ "$name" == Play ]]; then
    mkdir "$pack"
    (cd "$pack" && jar -xf "$stage/paper/target/TickstageSkill-examples.zip")
    enable_examples "$pack/bindings.yml"
    enable_examples "$pack/passives.yml"
  else
    node "sdk/examples/$generator.ts" "$pack"
  fi
  cp paper/src/main/resources/config.yml "$pack/"
  archive "$name"

  # 从交付给服主的压缩包重新解包，校验实际目录、插件和配置，按真实连招跑到命中。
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
# Compile the exact SDK output and replay the scripted flight against the packaged engine.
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
  node agent/check.mjs
  node agent/check-chase.mjs "$stage/check-Swords/plugins/TickstageSkill"
  node agent/agent.mjs scenario "$stage/check-Swords/plugins/TickstageSkill" agent/swords-scenario.json > swords-report.json || { head -c 2000 swords-report.json; exit 1; }
  node sdk/examples/preview.ts replay.html
  test -s replay.html
  # 以普通下游项目身份安装本地包，检查导出入口和编译后相对导入。
  echo '{"private":true}' > package.json
  npm install --offline --ignore-scripts --no-audit --no-fund ./tickstage-skill-sdk-*.tgz
  node --input-type=module -e '
    import { param } from "@tickstage/skill-sdk";
    import { previewSkill } from "@tickstage/skill-sdk/preview";
    if (param("power") !== "param.power" || typeof previewSkill !== "function") process.exit(1);
  '
)
# Content archives never overwrite host configuration. Verify actual archives together.
node "$root/examples/package-content.mjs" "$stage" "$root/examples/displays"
mkdir "$stage/combined"
for name in Play Storm Emberblade Swords Gallery; do
  archive "$name"
  (cd "$stage/combined" && jar -xf "$out/TickstageSkill-$name.zip")
done
test ! -e "$stage/combined/plugins/TickstageSkill/config.yml"
test ! -e "$stage/combined/plugins/TickstageSkill.jar"
java -jar "$tools/skill-check.jar" --packs "$stage/combined/plugins/TickstageSkill"
# 任一构建或联测失败时保留之前的整套产物。
rm -f "$root/target/dist/TickstageSkill-Classes.zip"
mv "$out"/*.jar "$out"/*.zip "$root/target/dist/"
echo "已生成 TickstageSkill.jar、内容包 Play、Emberblade、Storm、Swords、Gallery 和离线工具包 Tools，目录 $root/target/dist"
