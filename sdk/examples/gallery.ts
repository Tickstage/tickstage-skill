import { area, chain, damage, dash, delay, fx, heal, knockback, projectile, pull, repeat, status, zone,
  type SkillPack } from "../src/index.ts";
import { astralSkills } from "./astral.ts";

const glow = (shape: string) => fx("tickstage:" + shape, "caster");
const repel = (distance: number) => knockback({ distance, duration: "9t", easing: "easeOut" });
export const gallery: SkillPack = {
  statuses: [{id:"gallery:mirror", duration:"4s", controls:["reflect_projectiles"]}],
  skills: [
    ...astralSkills,
    { id:"gallery:gravity", name:"潮汐坍缩", target:"self", cooldown:"6s", release:[
      zone({at:"caster", shape:"cylinder", radius:8, height:5, duration:"48t", interval:"6t", limit:12,
        target:"enemies", fx:"tickstage:boundary", onPulse:[pull({distance:.8,duration:"6t",easing:"easeInOut"})],
        onExpire:[damage(8,"magic"), repel(5.5)]}),
      repeat(16,"3t",[glow("vortex")]), delay("3t"), glow("solar")
    ]},
    { id:"gallery:comet", name:"踏风震地", target:"aim", cooldown:"4s", release:[
      dash({distance:7,duration:"11t",easing:"easeInOut"}),repeat(6,"2t",[glow("wind")]),delay("2t"),
      area({at:"caster",shape:"cylinder",radius:5,height:5,limit:10,effects:[damage(7),repel(4)]}),
      repeat(4,"3t",[glow("solar")])
    ]},
    { id:"gallery:relay", name:"逐电奔雷", target:{type:"enemy",range:24}, cooldown:"5s",
      cast:{duration:"9t",fx:{id:"tickstage:wind",at:"caster"}},
      release:[chain({maxTargets:7,radius:7,interval:"9t",effects:[
        fx("lightning_arc"),fx("tickstage:thunder","target"),damage(6,"magic")
      ]})]},
    { id:"gallery:mirror", name:"碧海折光", target:"self", cooldown:"7s",
      release:[status("gallery:mirror"),repeat(20,"4t",[glow("aegis")])]},
    { id:"gallery:volley", name:"赤焰连珠", target:{type:"enemy",range:26}, cooldown:"4s",
      release:[repeat(3,"12t",[glow("wind"),projectile({speed:14,range:32,radius:.18,
        onHit:[fx("tickstage:thunder","target"),damage(5,"magic")]})])]},
    { id:"gallery:spring", name:"青藤复苏", target:"self", cooldown:"8s",
      release:[repeat(6,"8t",[glow("bloom"),heal(2)])]},
  ],
  bindings:[
    {trigger:"right_click",material:"AMETHYST_SHARD",skill:"astral:rise",cancel:true},
    {trigger:"left_click",material:"AMETHYST_SHARD",skill:"astral:burst",cancel:true},
    {trigger:"sneak_right_click",material:"AMETHYST_SHARD",skill:"astral:recall",cancel:true},
    {trigger:"sneak_left_click",material:"AMETHYST_SHARD",skill:"astral:watch",cancel:true},
    {trigger:"right_click",material:"ENDER_EYE",skill:"gallery:gravity",cancel:true},
    {trigger:"right_click",material:"FEATHER",skill:"gallery:comet",cancel:true},
    {trigger:"right_click",material:"LIGHTNING_ROD",skill:"gallery:relay",cancel:true},
    {trigger:"right_click",material:"PRISMARINE_CRYSTALS",skill:"gallery:mirror",cancel:true},
    {trigger:"right_click",material:"BLAZE_ROD",skill:"gallery:volley",cancel:true},
    {trigger:"right_click",material:"GLOW_BERRIES",skill:"gallery:spring",cancel:true},
  ],
};
