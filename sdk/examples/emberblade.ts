import { emberblade } from "./emberblade-pack.ts";
import { writePack } from "./write-pack.ts";

// 烬刃独立示例。玩家需要 tickstage.skill.use 和 tickstage.skill.passive.emberblade:edge。
// 铁剑右键突进，再右键横斩。穿插近战普攻叠印，三层后潜行右键引爆，或切烈焰棒蓄力群攻。
// 原版伤害模式保留受击无敌帧，最后一次普攻后稍等再引爆才能造成完整伤害。
// 被动监听所有近战武器。只给烬刃玩家授予被动权限，其他职业也能使用全局生效的物品绑定。
writePack("example:emberblade", emberblade);
