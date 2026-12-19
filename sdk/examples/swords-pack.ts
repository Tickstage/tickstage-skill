import { summonSwords, attackSwords, recallSwords, lineSwords, blackHole, sentinels, disarm } from "./swords.ts";
import { writePack } from "./write-pack.ts";

// 铁剑右键召唤十二剑，瞄准敌人左键追击，潜行右键提前召回，潜行左键列阵，换手键施放引力黑洞。
writePack("example:swords", {
  skills: [summonSwords, attackSwords, recallSwords, lineSwords, blackHole, sentinels, disarm],
  bindings: [
    { trigger: "right_click", material: "BLAZE_ROD", skill: sentinels.id, cancel: true },
    { trigger: "sneak_right_click", material: "BLAZE_ROD", skill: disarm.id, cancel: true },
    { trigger: "right_click", material: "IRON_SWORD", skill: summonSwords.id, cancel: true },
    { trigger: "left_click", material: "IRON_SWORD", skill: attackSwords.id, cancel: true },
    { trigger: "sneak_right_click", material: "IRON_SWORD", skill: recallSwords.id, cancel: true },
    { trigger: "sneak_left_click", material: "IRON_SWORD", skill: lineSwords.id, cancel: true },
    { trigger: "swap_hand", material: "IRON_SWORD", skill: blackHole.id, cancel: true },
  ],
});
