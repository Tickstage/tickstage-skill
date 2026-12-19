#!/usr/bin/env bash
set -eu -o pipefail
if [ "$#" -eq 2 ]; then
  case "$1" in /*) ;; *) set -- "$PWD/$1" "$2";; esac
  case "$2" in /*) ;; *) set -- "$1" "$PWD/$2";; esac
fi
cd "$(dirname "$0")"
dist=../../target/dist
cache=${STUDIO_LOCAL_M2:-"$HOME/.m2/repository"}
paper=${PAPER_API_JAR:-"$cache/io/papermc/paper/paper-api/1.21.11-R0.1-SNAPSHOT/paper-api-1.21.11-R0.1-SNAPSHOT.jar"}
test -f "$paper" || { echo "Offline Paper API missing at $paper" >&2; exit 2; }
mkdir -p target
stage=$(mktemp -d "$PWD/target/build.XXXXXX")
trap 'rm -rf "$stage"' EXIT
plugins="$stage/server/plugins"
mkdir -p "$plugins" "$stage/classes" "$stage/tests"
jar="$plugins/TickstageSkill.jar"
if [ "$#" -eq 0 ]; then
  unzip -p "$dist/TickstageSkill-Play.zip" plugins/TickstageSkill.jar > "$jar"
  unzip -p "$dist/TickstageSkill-Tools.zip" skill-check.jar > "$stage/check.jar"
elif [ "$#" -eq 2 ]; then
  cp "$1" "$jar"
  cp "$2" "$stage/check.jar"
else
  echo 'Usage: build.sh [TickstageSkill.jar skill-check.jar]' >&2
  exit 2
fi
cp -R pack "$plugins/TickstageSkill"
java -jar "$stage/check.jar" --pack "$plugins/TickstageSkill" --actions actions.json
cp="$jar:$paper"
while IFS= read -r file; do cp="$cp:$file"; done < <(find "$cache/net/kyori" "$cache/net/md-5" -name '*.jar' | sort)
javac --release 21 -encoding UTF-8 -proc:none -cp "$cp" -d "$stage/classes" src/*.java
javac --release 21 -encoding UTF-8 -proc:none -cp "$cp:$stage/classes" -d "$stage/tests" test/*.java
java -ea -cp "$cp:$stage/classes:$stage/tests" dev.tickstage.example.AccountsTest
jar --create --file "$plugins/TickstageBridgeExample.jar" -C "$stage/classes" . -C . plugin.yml
jar --create --no-manifest --file "$stage/TickstageBridgeExample.zip" -C "$stage/server" .
# Only publish into a generated build directory. Never replace a running server or its world.
if [ -d target/server ]; then
  if [ -f target/server/server.properties ] || [ -f target/server/eula.txt ] || [ -d target/server/world ]; then
    echo 'Refusing to replace a Paper server at target/server' >&2
    exit 1
  fi
  old=$(mktemp -d "$PWD/target/previous.XXXXXX")
  mv target/server "$old/"
  echo "Previous build retained in $old/server"
fi
mv "$stage/server" target/
mv "$stage/TickstageBridgeExample.zip" target/
echo "BRIDGE_BUILD PASS $PWD/target/server/plugins"
