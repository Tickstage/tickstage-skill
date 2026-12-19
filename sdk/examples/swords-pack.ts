import { summonSwords, attackSwords, recallSwords, lineSwords, blackHole, sentinels, disarm } from "./swords.ts";
import { writePack } from "./write-pack.ts";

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
