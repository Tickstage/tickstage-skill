#!/usr/bin/env bash
# 从已固定的 Tickstage 提交同步格式、播放器源码和测试样本。不会替换本模块的门面或改编测试。
set -euo pipefail
if [[ $# != 1 ]]; then
    echo "用法: $0 <Tickstage 本地仓库>" >&2
    exit 2
fi
upstream=$(cd "$1" && pwd)
cd "$(dirname "$0")"
commit=3b688bcc16ac23ae7f775b6b8a9a998ac9f68601
tree=9dbaa2f24cc48f3a059a463d17845a2562004ece
source_dir=src/main/java/studio/fx/player

read_upstream() {
    git --no-replace-objects -C "$upstream" "$@"
}

if [[ $(read_upstream rev-parse --verify "$commit:delivery/plugin") != "$tree" ]]; then
    echo "Tickstage 播放器目录与固定的 Git 树不匹配" >&2
    exit 1
fi

copy_blob() {
    local input=$1 output=$2
    mkdir -p "$(dirname "$output")"
    read_upstream cat-file blob "$commit:$input" > "$output"
}

for file in format/{Issue,Op,ParticleKind,Playback,PlaybackException,PlaybackParser,Transform}.java; do
    copy_blob "delivery/plugin/$source_dir/$file" "../fx-format/$source_dir/$file"
done
for file in runtime/{Anchor,AnchorPose,EffectInstance,EndReason,FxBackend,InstanceManager,PlayOptions}.java \
            bukkit/{BukkitBackend,EffectRegistry,EntityAnchor}.java; do
    copy_blob "delivery/plugin/$source_dir/$file" "$source_dir/$file"
done
copy_blob LICENSE-MIT ../fx-format/src/main/resources/META-INF/LICENSE-TickstageFX.txt
copy_blob LICENSE-MIT src/main/resources/META-INF/LICENSE-TickstageFX.txt
for fixture in valid/minimal.fxp.json invalid/op_order.fxp.json; do
    copy_blob "delivery/fixtures/playback/$fixture" "src/test/resources/playback/$fixture"
done
