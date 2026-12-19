import { summonSwords, recallSwords } from "./swords.ts";
import { writePack } from "./write-pack.ts";

// Iron sword right-click summons twelve objects. Sneak-right-click changes their state to return.
writePack("example:swords", {
  skills: [summonSwords, recallSwords],
  bindings: [
    { trigger: "right_click", material: "IRON_SWORD", skill: summonSwords.id, cancel: true },
    { trigger: "sneak_right_click", material: "IRON_SWORD", skill: recallSwords.id, cancel: true },
  ],
});
