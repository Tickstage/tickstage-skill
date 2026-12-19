# 逐刻技能场景验证

在 Tools 目录执行，技能包目录应包含 `skills/` 及技能引用的资源。场景示例见源码 `examples/swords-scenario.json`。

```sh
java -jar preview/target/skill-preview.jar --pack /path/to/plugins/TickstageSkill --scenario swords-scenario.json
```

入口接受 `--config`、`--effects`、`--pack-sha1`。整包先经过 OfflinePack 校验，然后创建直接伤害模式的 SkillSimulation。使用真实引擎的冷却、消耗、投射物和对象生命周期。场景没有原版无敌帧和第三方事件，也不会执行外部动作或调用 Paper 权限服务。

## 输入

```json
{
  "ticks": 5,
  "actors": [
    {"id":"a","team":"blue","at":[0,0,0],"attributes":{"attack":10}},
    {"id":"b","team":"red","at":[4,0,0],"health":100,"hitbox":[0.6,1.8]}
  ],
  "steps": [
    {"tick":0,"obstacle":{"min":[2,-1,-1],"max":[3,1,1]}},
    {"tick":0,"cast":{"actor":"a","skill":"ember_bolt","target":"b","level":1,"expect":"ACCEPTED"}},
    {"tick":1,"move":{"actor":"b","to":[5,0,0]}},
    {"tick":5,"assert":{"actor":"a","hits":0}},
    {"tick":5,"assert":{"actor":"b","health":100}}
  ]
}
```

- 步骤按 tick 升序，允许相同 tick。同刻按数组顺序执行。第 0 刻可直接执行；第 N 刻先推进引擎到 N，再执行脚本。
- 角色坐标以碰撞箱中心为原点，三个分量依次为 x、y、z。hitbox 是宽、高，默认点模型。初始生命与上限默认为 100，默认 attack 为 10、armor 为 0。
- 每个步骤只接受一个动作。cast 的 level 默认为 1，expect 默认为 ACCEPTED，允许显式指定其他 CastResult。受理成功不保证最终命中。
- assert 的 actor 必填。hits 为该施法者实际造成的累计命中次数。health 检查自身剩余生命。resources 是资源名到余额的映射。objects 断言该角色指定 group 的存活数量。state 要求该组非空且全部对象同态。数值容差为 1e-8。
- 输入最多 256 KiB、64 个角色、512 个步骤、1200 刻和 64 个障碍。模拟最多 512 个活跃对象、16384 条引擎记录（包括粒子轨迹）和 4096 项检查。未知字段、重复键、无效数字和超限都不会被静默忽略。

## 阵位和瞄准

下面的步骤检查第 36 刻 hero 拥有的 blades:swords 组。要求 12 个对象中任意两个的距离至少为 1.2 格，每个对象的前向与指向 dummy 中心的方向相差最多 1 度。

```json
{"tick":36,"assert":{"actor":"hero","group":"blades:swords","objects":12,"minSpacing":1.2,"aim":{"target":"dummy","maxAngle":1}}}
```

- minSpacing 按引擎运动点计算三维直线距离，取值从 0 到 10 亿格。对象少于两个时失败。使用 motion.tip 时运动点是尖端，检查不考虑模型宽度和显示偏移。
- aim 的 target 是角色 ID，maxAngle 取 0 到 180 度。检查使用当前步骤的三维位置和引擎朝向。空组、朝向无效或任一运动点与目标中心重合时失败。
- 两项都需要 group，可独立使用。如果组中包含无运动姿态的逻辑对象，检查失败。建议同时断言 objects 数量，避免遗漏提前消失的对象。报告的 actual 显示最近距离、最大夹角或无法计算的原因。

## 输出

默认标准输出为单个 JSON 文档，schema 为 tickstage.scenario.v1。退出码 0 表示所有检查通过，1 表示行为不符、运行异常或模拟超出预算，2 表示参数、场景输入或技能包编译错误。检查失败时读取 checks 中 ok 为 false 的记录，查看 tick、actor、field、expected 和 actual；输入或模拟错误见 errors。events 记录脚本动作、对象生命周期和实际伤害，同刻不同引擎事件流按对象事件在前、伤害在后合并。

## HTML 场景回放

省略 `--format` 或使用 `--format json` 可获得上述 JSON。加上 `--format html` 即可将同一场景保存为可直接打开的离线网页，无需服务器或外部依赖。

```sh
java -jar preview/target/skill-preview.jar --pack /path/to/plugins/TickstageSkill --scenario swords-scenario.json --format html > swords.html
```

页面保存第 0 刻至结束刻的真实模拟快照。同一刻的动作全部执行后采样，时间轴上的伤害柱表示该刻总伤害。点击施法标签、失败检查或时序图可以跳转到对应刻。使用空格播放或暂停，左右方向键逐刻移动。拖动画布旋转视角，滚轮缩放，可切换轨迹和碰撞盒。

角色标记和飞行图标只用于展示坐标与状态。没有坐标的逻辑对象只计入数量和状态。碰撞盒显示脚本指定的角色宽度和高度，以及按运动半径展开的碰撞体。若同一拥有者的同一组含多种半径，省略该组碰撞框，避免猜测。场景不包含 Minecraft 客户端模型或原版无敌帧。

退出码 1 仍会生成带错误提示的 HTML，默认跳到第一个失败断言。退出码 2 输出 JSON 诊断，表示没有可用回放。HTML 单独限制为 120000 个角色及对象采样点、32 MiB 数据，超出时请减少时间或对象数量。
