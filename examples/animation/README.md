# 动画驱动技能

这两个最小示例使用项目版哥布林头目的动作和挂点。也可以在其他模型中创建同名动作和 Locator。用绑定该模型的怪物施放，Mobs 规则中的目标类型要与技能一致。完整的模型特效、火药状态和三连发示例见工作区 `goblin-chief/plugins/TickstageSkill/packs/goblin/`。

| 文件 | Mobs 目标 | 模型准备 | 预期结果 |
| --- | --- | --- | --- |
| [sweep.yml](sweep.yml) | `aim` | `hammer` 挂点和 `saw_sweep` 动作，依次标记 16、25、36 刻 | 起手锁定朝向，第 16 刻释放，第 25 刻按当时位于扇区内的玩家结算，第 36 刻收招 |
| [throw.yml](throw.yml) | `point` | `cradle` 挂点和 `toss_keg` 动作，仅标记 24、36 刻 | 起手锁定落点，第 24 刻从当前挂点抛出，首次碰撞处造成范围伤害，第 36 刻收招 |

在 Blockbench 的 Effects → Sound 关键帧中填写 `tickstage:release`、`tickstage:hit`、`tickstage:end`。每秒 20 刻。飞行物必须省略 hit。没有飞行物的动作必须标记 hit，可与 release 同刻。收招结束必须晚于二者。编译器拒绝重复、乱序或越界的标记。

- `cast.animation` 指向动作名。动作决定前摇、命中和收招，不要再配置 duration、charge、recovery、delay、repeat 或 chain。起手时检查模型、动作、标记与挂点，缺失时返回 `MODEL_UNAVAILABLE` 并记录原因。释放前被打断不会扣费或进入冷却。旧技能可继续使用原有时长配置。
- `cast.fx.locator` 配合 `at: caster` 定位到施法者挂点。Studio 模型特效逐刻跟随挂点。将 `projectile.locator` 填为发射口名称，发射位置取释放帧的世界坐标。`flightFx` 填已注册的 Studio 特效 ID，飞行中由引擎同步位置和朝向，碰撞或清理时移除。
- 单枚动画驱动的定点投射物可加 `carry: true`。需同时指定 locator 和 flightFx。模型在前摇期间跟随挂点，释放后跟随弹道。`cast.fx` 配成 `at: point` 可以把落点预警保留到投射物终止。FXP 的 timeoutTicks 应覆盖前摇及最长飞行时间。
- `arcHeight` 控制相对起终点连线的抛物线弧高。`aimHeight` 给锁定的点增加垂直偏移。定点飞行物不追踪，直射可用 yaw、pitch 分散多枚投射物。相同 `hitGroup` 只在同次施法内去重，每枚仍独立检测碰撞。
- 默认撞墙停止。使用 `impactBlocks: true` 时，首次碰撞方块也触发 onHit，只允许 at: point 的 FX、区域选择或持续区域，且禁止穿透。未加载区块只终止飞行。若允许爆炸范围内隔墙伤害，设置区域的 `sight: false`。

在 Skill 仓库根目录构建后，可用下列命令检查语法。实际模型绑定和挂点在施法时校验。

```sh
java -jar compiler/target/skill-check.jar examples/animation/sweep.yml examples/animation/throw.yml
```
