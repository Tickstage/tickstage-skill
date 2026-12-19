# 在对象技能里编排 Studio 特效

示例 `examples/studio-blades.ts` 把五个独立对象编成一组。铁剑右键依次召唤、追击、召回，追击时瞄准敌人。每一步的下一次输入窗口是 50 刻。示例回放把一个敌人放在 9 格外，输入和特效按下表排列。

| 动作 | 输入刻 | 释放刻 | 特效启动刻 | 锚点 |
|---|---:|---:|---:|---|
| 起势 | 0 | 4 | 4 | 施法者位置的霜灯 |
| 追击 | 24 | 24 | 26 | 目标身上的符晶 |
| 收势 | 58 | 58 | 58 | 施法者位置的第二盏霜灯 |

飞剑实际命中由碰撞决定。表中的时间描述输入和特效，不能据此预判伤害帧。第二段延迟 2 刻启动符晶，之后才能接受下一次施法。手动操作时可以在窗口内调整节奏。

## 生成和验证

准备 JDK 21、Node.js 24 和同一次 Studio 导出的资源包与播放文件。已有导出目录时跳过以下构建。使用 Tickstage 主仓库的源示例时，在它的 delivery 目录中执行以下命令。studio-fx 需在 PATH 中。

```sh
studio-fx build examples/rune_crystal/rune_crystal.fx.json examples/frost_lantern/frost_lantern.fx.json --out /tmp/prism-export
studio-fx verify /tmp/prism-export
```

在解压后的 Tools 根目录执行以下命令。选择尚不存在的输出目录。

```sh
node sdk/examples/studio.ts /tmp/prism-kit /tmp/prism-export
java -jar skill-check.jar --pack /tmp/prism-kit/plugins/TickstageSkill
```

从源码运行时，先在仓库根目录用 Maven 构建预览器和检查器，然后用相同的 node 命令，检查器路径改为 `compiler/target/skill-check.jar`。输入目录必须包含 `resourcepack.zip`、`effects/rune_crystal.fxp.json` 和 `effects/frost_lantern.fxp.json`。脚本校验资源包与播放文件是否匹配，三份预览成功后才创建输出目录。

用浏览器打开 `preview/prism_sequence.html` 检查三段连招。另两份回放对应紫水晶碎片右键的符晶破阵、潜行右键的提灯照雪。输出的 plugins 目录只含技能数据，另需安装 TickstageSkill 插件 JAR。请使用独立测试服，向客户端分发同一份 resourcepack.zip，并给测试玩家 tickstage.skill.use。

## 编写自己的时间轴

```ts
import { objectGroup } from "@tickstage/skill-sdk";

const blades = objectGroup({
  id: "prism:blades", count: 5, lifetime: "8s",
  verbs: { strike: "seek", gather: "return" },
});
const summon = blades.summon({
  id: "summon",
  studio: [{ tick: 0, effect: "frost_lantern", anchor: "caster" }],
});
const strike = blades.command("strike", {
  id: "strike",
  studio: [{ tick: 2, effect: "rune_crystal", anchor: "target" }],
});
```

- 每段 `studio` 接受 1 到 64 个条目。tick 是本段正式释放后的绝对偏移，范围 0 到 72000。引擎按偏移排序，同刻按填写顺序执行。before 写入先执行，随后创建或控制对象，再执行特效时间轴，最后执行 after。最后一个时间点会延迟后续动作，已启动的播放实例不占用剩余施法时间。
- `studioTrack(cues)` 也能直接放进普通 release 数组。两种写法都只生成受支持的 timeline 和 fx。锚点是 caster、target 或 origin，定点效果请直接使用 point 技能的 fx。模型关键帧、粒子和声音由 FXP 文件提供，固定或跟随行为由 Studio 导出的锚点模式决定。
- 离线三维预览记录逐刻模型姿态、粒子发射位置与声音的时间、音高和音量。播放器不合成客户端声音，也不模拟客户端光影或粒子随机扩散。这里的 FXP 绑定施法者或目标，飞剑本身的显示由对象渲染器负责。
