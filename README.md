# Tickstage Skill

用 JDK 21、Maven 和 Node.js 24 运行 `bash assemble.sh`。依赖已缓存时可以加 `--offline`。构建会运行 Java、TypeScript 和跨语言测试，解压生成的服务端包并检查连招伤害，最后验证外部调用示例和离线工具。

## 独立使用

多包安装、按键和重载规则见 [技能包指南](examples/PACKS.md)。

把 TickstageSkill.jar 放到 Paper 1.21.11 的 plugins 目录即可空白启动。Play、Emberblade、Storm、Swords、Gallery 是独立内容包，不含插件。不要覆盖已有服务器。Play 预先启用示例按键和被动，单独安装 JAR 时默认关闭。给测试玩家授予 `tickstage.skill.use`，用 `/tskill list` 查看技能，按 bindings.yml 操作。被动还需授予相应的 `tickstage.skill.passive.<规则ID>`。不配置等级服务时，普通技能按 1 级使用。资源由本地账户管理。

## 最小安装与可选能力

空白安装不写入示例、绑定、被动或默认资源。运行 /tskill help 查看常用入口，管理员可用 /tskill debug 查看诊断入口。/tskill debug performance、damage、attributes、actions 分别查看负载、结算、属性与扩展。原诊断命令仍可调用。高级参数见 Tools 的 advanced.yml。直接接入外部战斗服务时使用 delegated 和 combat-provider，内置计算使用 internal，默认 vanilla。不同属性可以各自在 attribute-sources 选择服务或可选适配器。未配置的资源不会强制显示在动作栏。自定义对象组必须显式定义外观。

## 让外部插件提供等级

在主线程通过 Bukkit ServicesManager 注册 SkillLevelProvider，并把 config.yml 的 level-provider 设为该服务的 id。返回 0 表示未解锁，正整数不能超过技能上限。服务失效或查询失败时拒绝施放。只读本地缓存，避免阻塞服务器线程。由 Tickstage 负责按键、连招和被动。施法时锁定等级，付款前复核时如果玩家已经不能使用该等级，取消施放。

## 让外部插件直接施法

在调用方的 plugin.yml 中声明依赖 TickstageSkill，编译时引用插件 JAR，不要把 API 类再打包一份。通过 `getServer().getServicesManager().load(TickstageSkillApi.class)` 获取服务，服务停用后重新获取。仅在主线程调用。示例见源码 examples/ExternalSkills.java 或 Tools 包根目录的 ExternalSkills.java。

把外部插件独占的技能加入 config.yml 并重启服务器，避免玩家从命令、连招、按键或被动直接施放。例如：

```yaml
api-only-skills: [ember_bolt]
```

同一输入只交给一个插件。不要再为外部接管的按键或命中事件配置第二个监听器。可信 API 由调用方传入等级和授权回调，未带回调的调用不检查玩家解锁状态。回调只读取缓存，不触发技能或扣费。ACCEPTED 可能仅代表开始前摇。禁止在结果未知时重试扣费。

普通 interrupt 尊重可打断设置，cancel 会强制终止当前施法和未执行的后续步骤，保留已经产生的消耗与冷却。已经发出的投射物和已经创建的区域独立运行。授权变化不会追溯已经释放的效果。

资源可选用 SkillResourceProvider 整体接管。扣费由引擎发起一次，外部按键监听器不应重复扣费。

## 跨施法技能对象

在源码 sdk 目录运行 `npm run example:swords -- /tmp/swords-demo`，或从 Tools 根目录运行 `node sdk/examples/swords-pack.ts /tmp/swords-demo`，使用不存在的新输出目录。发行包改用钻石剑和回响碎片以避免多包冲突。以下按键描述适用于源码示例。铁剑右键召唤十二剑，潜行左键列阵，瞄准敌人左键错峰追击，潜行右键提前召回，换手键发动引力黑洞。烈焰棒右键使三个浮游对象进入自动警戒，潜行右键解除。警戒对象每 20 刻错峰搜索最近的敌人，本体出击，命中后自动归队，不额外生成弹丸。Paper 通过现有粒子轨迹显示运动，未绑定剑模型。

Tools 中的 replays/swords.tsv 和 swords.log 来自 SwordTrace.java 对交付包的逐刻模拟。可在 Tools 目录运行 `java -cp preview/target/skill-preview.jar SwordTrace.java <技能包目录>`，重现移动目标、主动召回和障碍物测试。离线测试可以通过 setHitbox 设置以坐标为中心的实体宽高，默认仍是点。Paper 使用实际包围盒和方块碰撞形状，真实伤害还受无敌帧等规则影响。

motion.formation 用 columns 指定每排数量，spacing 和 rowHeight 控制横向、纵向间隔，height 和 forward 相对施法者中心及水平朝向定位。arc 为正时两侧后撤，duration 为展开刻数。十二剑用 13 刻从环绕展开到两排各六把。列阵后下达追击指令，每个对象保持阵位瞄准 aimTicks 刻，再按 stagger 错峰出发。acceleration 为每刻增加的速度，0 表示立即达到 speed，turn 为每刻最大转角（度），初次起飞和近距离收尾直接对准目标。

motion.tip 是模型中心到前端的距离。轨迹坐标是碰撞检测的参考点，collision 为扫掠半径。Paper 按飞行方向将模型向后移 tip 格，组外观的 tip-offset 可覆盖此值。更换模型或缩放后请按实际尺寸校准。十二剑使用原版铁剑、tip 0.62 和 collision 0.08。碰撞按目标包围盒计算，模型轮廓与包围盒可能存在差异。

运动参数 motion 使用格和 tick，spin 为度/刻，speed 为格/刻，stagger 为相邻对象发射间隔。orbit 和 formation 负责跟随，seek 沿每刻的线段检测最近碰撞，return 只检查地形，连续 20 刻被阻挡则解散。guard 负责自动索敌。区域更新之后先处理对象过期，再按创建顺序移动，然后处理独立投射物与到期施法。

- 每个技能的 release 最多包含一次 spawn 或 command，前面只能有 set、add。推荐用 self 目标。每次可生成 1 到 64 个对象，寿命为 1 到 72000 tick。对象按施法者和完整组名隔离，建议使用带包名前缀的组名。旧对象使用创建时的指令表。
- command 只改变支持该指令且需要切换状态的对象。没有匹配对象时返回 NO_OBJECT，不扣费，不启动冷却。前摇结束会再次检查。离场、死亡和关闭引擎会清理对象，取消原施法不会追溯销毁已生成对象。
- var.cast.x 只属于一次施法，var.owner.x 在同一施法者、同一技能 ID 命名空间内共享，无前缀的技能共享默认空间，离场清除。变量名使用小写字母开头，后续可含小写字母、数字和下划线，总长最多 32。每个作用域最多存 64 个非零数，读取缺失键得到 0，写 0 释放位置，绝对值上限 10 亿。前置 set/add 先试算，失败返回 VARIABLE_ERROR，不扣费、不进冷却。已释放后的写入失败会终止后续动作，不退款。对象创建时复制施法变量，每个对象有独立的数值存储。var.object.x 在同一对象的多次出击间保留，对象销毁时清除，仅能在 spawn.onDamage 内使用。
- 通过 limits.objects、objects-per-owner、object-work-per-tick 限制总数、每人数量及每刻创建和指令工作量。容量不足时拒绝整次操作。SkillSimulation.objectEvents() 可读出逐对象生命周期记录。宿主可将 ObjectEvents 作为 SkillEngine 的监听器，在每刻结束后用 drain 限量读取，dropped() 报告观测队列溢出。观测事件不驱动战斗结算。
- config.yml 中的 api-only-skills 必须引用现有技能，禁止从玩家绑定、连招和被动引用这些 ID。修改该配置后重启。重载时按启动设置检查新目录，失败时保留上一版。

玩家技能与 API 独占技能不能共享对象组或同时使用同一 owner 变量命名空间。已发布的这两类标识在重载时保留访问归属，改变归属需重启。

## Agent 离线创作

解压 Tools，在根目录使用 Node.js 24、JDK 21 执行下列命令。已附 SDK 和 TypeScript 类型检查器，离线使用无需 npm install。仅运行可信的本地工程，skill.mts 是以当前用户权限执行的代码。

```sh
node agent/agent.mjs mechanisms
node agent/agent.mjs mechanisms spawn
node agent/agent.mjs init demo
node agent/agent.mjs check demo
node agent/agent.mjs verify demo demo-pack
node agent/agent.mjs scenario demo-pack demo/scenario.json
node agent/agent.mjs preview demo-pack demo:bolt demo.html
```

编辑 demo/skill.mts 的默认导出和 demo/scenario.json。check 执行类型检查、SDK 生成与 Java 编译，build 另需新目录且不执行场景，verify 要求场景也通过才导出。所有命令输出 JSON，失败返回非零。TypeScript 诊断指向源码行列，Java 编译诊断指向生成的 YAML。每次使用新输出目录，避免覆盖既有技能包。示例按第 0、1、10 刻输入，验证冷却拒绝和两次成功命中，目标剩余 88 点生命。agent/swords-scenario.json 配合 Swords 的 plugins/TickstageSkill 目录，验证追击、召回、阻挡和清理。

objectGroup 会为组内技能补命名空间、推断目标和追击范围，默认召唤冷却等于对象寿命。参见 sdk/examples/orbs-pack.ts。前置变量写入读取扣费前的资源，场景报告里的 HIT 表示碰撞接触，实际伤害看 hit 记录和目标生命。警戒状态被手动攻击或召回接管后，需重新发出 guard 指令才会恢复自动索敌。列阵沿玩家当前朝向的横轴展开，贴墙时环位会裁剪。limits.moving-objects 默认限制全服最多 1024 个运动对象，此值为配置上限，尚未作为服务器承载能力验收。

## 多阶段技能表现

仅显式配置的组会显示物品，可在 config.yml 设置 enabled、limit、sounds 后重启。按组显式选择展示物品，未配置组不生成物品模型，按位移更新位置和朝向。展示预算和声音不参与命中结算。可用 /tskill performance 检查实体数量与异常。需要自定义 Studio 模型、动画和音效时，参见 sdk/STUDIO.md 的三段组合示例。

Tools 的 replays/Swords.html 为逐刻交互回放。自行生成时运行 `node agent/agent.mjs replay <技能包目录> agent/swords-scenario.json scene.html`。可以拖动时间轴、查看碰撞箱与轨迹。断言失败时仍输出可定位的 HTML 并返回非零退出码。详见 SCENARIOS.md。

## 展示预算与外部接入

object-displays.range 默认 48 格。展示只考虑附近有观众且区块已加载的对象，超额时按施法者轮换。/tskill performance 报告展示数量、距离剔除、超额和回收。/tskill damage watch <施法者> 后用 /tskill damage 查看对象接触次数、伤害提交次数、确认生命损失和未知结果。高频攻击受原版伤害保护、吸收与事件监听影响，离线直接伤害不能替代实服结果。

负载基准见 examples/ObjectLoad.md，第三方服务接入见 examples/integration/README.md。示例外部服务须独立测试，避免覆盖现有账户。

## 外部控制器

使用 castTracked 或 castAtTracked 获取本次受理的句柄，再用 status(handle) 查询前摇、释放、结束、中断、取消或失败状态，以及释放刻、结束刻和仍在运行的派生实例数量。瞬发技能可在返回时已经结束。拒绝受理没有句柄。句柄属于创建它的引擎，关闭后重新获取服务，不能跨重启使用。不要根据技能名或最后一次施法猜测需要清理的实例。

cancel 仅停止当前施法时间轴。clearCast(handle) 停止该次时间轴和仍归其所有的对象、命名或无名区域、投射物和可停止的播放实例。clearOwned(owner) 批量清理当前归属，返回取消时间轴和清理实例的数量。二者只在主线程且非战斗派发期间执行，重复清理不会再结算。已播放的一次性声音、粒子、已生效的伤害、状态、资源和冷却不会被回滚。反射后转手的投射物不再受原句柄控制。

伤害诊断中的 castId 表示来源施法，持续状态归属最后一次施加或刷新的施法。objectId 表示独立对象。场景文件内把施法编号按成功受理顺序重新编号，0 代表未知。事件取消与吸收变化仅作诊断，未观测到事件且处于受伤保护窗口只标为疑似。多次或嵌套事件无法归因时保留未知。

## 对象运动与结算动作

motion.path 是可选的 2 至 64 个关键帧。每帧指定 tick 和 local 三元数组，按向右、向上、水平向前表示相对施法者的位置。每个分量在 -12 到 12 格内。首帧从 0 刻开始，后续时间严格递增。抵达帧可用 linear、easeIn、easeOut、easeInOut 缓动，也可同时设置局部控制点 c1 和 c2，生成三次贝塞尔段。首尾相同则循环，否则保持末帧。速度和地形仍限制真实移动。轨迹适用于 orbit、guard 和返回阵位。多对象按槽位绕竖轴复制。

spawn.onDamage 仅在实际扣血得到确认后执行，每次有效命中执行一次。允许 1 至 8 个顶层动作，条件最多 4 层，两侧分支合计不超过 16 个节点，受技能总展开限制。支持 if、fx、status、removeStatus、resource、heal、extension 和仅写入 var.object 的 set、add，禁止递归伤害。目标死亡后需要有效目标的动作不会再执行。变量与等级来自发起召唤的施法，不能从召回命令窃取更高等级。HIT 只代表接触，DAMAGED 表示确认掉血。显示、声音与粒子不参与伤害结算。

在 object-displays.groups 下按组配置 item、item-model、offset、scale、facing、rotation、fxp，以及 spawn、damaged、recall、destroy 四个阶段的声音和粒子。宿主外观需重启，包内 displays.yml 支持按包重载。缺失或超预算的 FXP 只降级显示。自定义模型需要正确分发配套资源包，服务端不能保证客户端渲染了任意指定的资源键。

## 按施法核对伤害与表现

外部控制器可用 `api.damageHistory(handle)` 查询 castTracked 或 castAtTracked 的结算快照，涵盖瞬发和派生效果。每条记录包含原始请求、提交量、结果、吸收变化标记及疑似受伤保护标记。UNKNOWN 的损失值是 NaN。仅根据 APPLIED 统计已确认损失。切换命令观察对象、清理战场不会改写已记录的结算。详见 examples/integration/README.md。

最多保留最近受理或更新的 512 次施法，每次保留末尾 64 条，total 包含已截掉的条目。truncated 表示历史不完整。受理或最后一次结算后满 1200 刻、或因容量被淘汰时 expired 为真，后续命中不会重新建立该窗口。读取不续期。其他引擎的句柄返回 null。

分组展示可另外配置 contact（接触实体）、blocked（追击碰墙）、arrived（回到阵位），默认静默。contact 和 damaged 可以先后触发，只有后者代表确认扣血。碰墙信号使用扫掠交点，飞行物保留安全位置。离线场景用 minSpacing 与 aim.maxAngle 验证阵位和朝向，语法见 preview/SCENARIOS.md。

## 控制器事件、多目标与编队切换

外部插件可在主线程调用 `api.subscribeCasts(owner, listener)` 订阅指定施法者，或用 `api.subscribeCasts(listener)` 观察所有施法者。受理后依次报告 PREPARING、付款后的 RELEASED 和时间轴终态。前摇失败、打断或主动取消会直接报告相应终态。未受理的调用看返回值。瞬发事件可能全部早于 castTracked 返回，应用事件里的 handle 关联记录。回调只读取快照，施法和清理安排在后续刻。结束观察时调用返回值的 close()。时间轴结束后仍可通过 status(handle) 查询派生对象。

运动对象在 spawn 下可以设置 maxTargets（1 至 8，默认 1）和 retarget（默认 false）。手动追击以指定目标为首，再按距离选取合法敌人，按对象创建次序轮转分配。警戒按槽位分配。retarget 允许每个对象在单次追击中因原目标失效补锁一次，不重置发射计时。分配只决定追踪方向，实际命中仍取路径上首先碰到的实体或地形。

motion.stages 可选，须先定义 motion.formation。每个阶段包含 tick 和完整的 formation，最多 8 个阶段。tick 相对进入列阵时刻，范围 1 至 72000，不得早于上一段的开始刻加 duration。切换从实际位置开始，受速度、地形和对象寿命约束。例子使用已有的运动对象，仅列出需要合并到 spawn 的字段。

```yaml
maxTargets: 3
retarget: true
motion:
  formation: {columns: 6, spacing: 1.28, rowHeight: 1.25, height: 1.15, forward: 1, arc: 1, duration: 13}
  stages:
    - tick: 19
      formation: {columns: 12, spacing: 0.88, rowHeight: 1, height: 2.1, forward: 2, arc: 1.5, duration: 14}
    - tick: 42
      formation: {columns: 6, spacing: 1.55, rowHeight: 1.25, height: 1.15, forward: 1.5, arc: -0.6, duration: 14}
```

## 逐对象计数和阶段外观

以下片段放进运动对象的 spawn。每次确认目标实际掉血时，该对象的 hits 加一。第二次触发电弧并清零，其他对象的计数保持不变。命中导致目标死亡时仍可执行纯数值和变量更新。需要读取已失效实体属性、资源或状态的条件会跳过两个分支，实体效果也跳过。

```yaml
onDamage:
  - add: {key: var.object.hits, value: 1}
  - if: "var.object.hits >= 2"
    then:
      - fx: {id: lightning_arc, at: target}
      - set: {key: var.object.hits, value: 0}
```

SDK 中用 objectAdd、objectSet、objectWhen 与 compare 组合上述动作。只有对象回调允许访问 var.object。普通 release 的 set 和 add 仍写入施法或施法者作用域。计数与阈值动作都计入原有的回调节点上限。

在 config.yml 的 object-displays.groups 对应组中配置 phases，重启生效。阶段名为 orbit、guard、formation、aim、seek、return。aim 表示追击开始后尚在瞄准或等待错峰发射，战斗状态依旧是 seek。阶段继承组外观，可覆盖 item、item-model、scale、offset、rotation、facing、tip-offset。trail 指定移动时使用的粒子，interval 为采样间隔（1 至 40 刻）。enter 只在可见对象切换阶段时播放，初次展示用 spawn。粒子受距离、区块和预算限制，外观不改变命中。

```yaml
phases:
  formation: {item: GOLDEN_SWORD}
  aim: {item: DIAMOND_SWORD, enter: {particle: "minecraft:electric_spark"}}
  seek: {item: NETHERITE_SWORD, trail: "minecraft:flame", interval: 1}
  return: {item: DIAMOND_SWORD, trail: "minecraft:soul_fire_flame", interval: 2}
```

## 自动追击场景

在解压后的 Tools 目录运行 `node agent/agent.mjs chase <技能包目录> blades:swords chase.json`。工具从编译后的对象组查找召唤、可选列阵与追击指令，并尝试生成和执行离线场景。输出路径须不存在。检查报告中的轨迹、接触、实际掉血与诊断提示，再用 `node agent/agent.mjs replay <技能包目录> chase.json chase.html` 查看回放。工具不修改源技能包。离线伤害和 Paper 原版受伤保护规则有差异。

## 多玩法演示包 Gallery

在已放入插件的独立 Paper 1.21.11 测试服根目录解压 TickstageSkill-Gallery.zip。为试玩者授予 tickstage.skill.use 权限。无需客户端资源包。不同示例包各有独立配置，请勿叠加解压。控制台也可用 /tskill castas <施法实体 UUID> <技能 ID> [目标 UUID]。只有指定敌人的技能接受最后一个参数。

| 手持物 | 输入 | 技能 | 玩法 |
| --- | --- | --- | --- |
| 末影之眼 | 右键 | gallery:gravity | 以自己为中心持续牵引附近敌人，区域结束时结算伤害和击退 |
| 羽毛 | 右键 | gallery:comet | 向视线水平方向冲刺最多 7 格，随后在实际落点震退敌人 |
| 避雷针 | 右键 | gallery:relay | 对指定敌人引雷，每 9 刻向附近未命中的敌人跳转，最多 7 个 |
| 海晶砂粒 | 右键 | gallery:mirror | 持续 4 秒反射技能投射物，不接管原版箭矢 |
| 火焰弹 | 右键 | gallery:volley | 向指定敌人连发 3 枚投射物，可与折光对练 |
| 发光浆果 | 右键 | gallery:spring | 自身分 6 次恢复生命，每次 2 点 |
| 紫水晶碎片 | 右键、左键 | astral:rise、astral:burst | 升起八枚星晶，向指定敌人与附近目标分流 |
| 紫水晶碎片 | 潜行右键、潜行左键 | astral:recall、astral:watch | 提前召回、自动警戒 |

直接打开 Tools 中的 editor/index.html。轨迹工坊可导入一个含 spawn.motion.path 的 JSON 技能，拖动局部坐标关键帧和贝塞尔控制点、调整时长、预览、撤销和导出。导出的 JSON 语法 .yml 可放进 skills 目录。预览展示理想路径，速度、碰撞和结算需再通过场景或实服验证。Tools 的 replays/Gallery.html 演示连锁、反射与恢复。SDK 的 motionPath 支持 to、相对位移 by、停顿 hold 与 loop 收尾，见 sdk/examples/astral.ts。

内置单次粒子图形包括 tickstage:vortex、solar、wind、thunder、aegis、bloom（均带 tickstage: 前缀）。用于 fx 动作，可配合 repeat 叠加播放，沿用每名观众和全服的粒子预算。不可用作持续区域的 zone.fx。

## 实时事件

控制器可在主线程调用 api.subscribeObjects(owner, listener) 或 api.subscribeDamage(owner, listener)，省略 owner 可观察所有施法者。对象事件保留原召唤施法编号。伤害事件含普通施法和派生效果的结算尝试，不会开启历史记录。HIT 代表接触，DAMAGED 表示确认掉血。诊断无法归因时保留 UNKNOWN。回调只读，需要再次施法时应推迟到下一刻，停用前调用每个订阅的 close()。接口不回放历史事件。
