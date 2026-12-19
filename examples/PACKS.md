# Tickstage Skill 技能包

## 安装

1. 把唯一的 TickstageSkill.jar 放到 Paper 1.21.11 的 plugins 目录。空白启动创建 config.yml 和空的 packs 目录。默认不添加技能、资源或物品展示。
2. 按需将内容 ZIP 解压到新服根目录。已有服务器只复制其中的新增包目录，先备份，避免覆盖自定义内容。宿主配置保留在 plugins/TickstageSkill/config.yml。
3. 从 Tools 目录运行下列命令，路径指向包含 packs 的插件数据目录。确认通过后在游戏控制台运行 tskill reload。

```sh
node agent/agent.mjs check-packs /path/to/plugins/TickstageSkill
java -jar skill-check.jar --packs /path/to/plugins/TickstageSkill
```

两条检查命令任选一条。Paper 会再校验实际物品和表现配置。给玩家 tickstage.skill.use 权限，额外的被动权限见 README。

| 发行包 | 目录 ID | 操作 |
| --- | --- | --- |
| Gallery | gallery、studio | 羽毛冲刺、末影之眼聚怪、避雷针连锁、火焰弹连射、海晶砂粒反射、发光浆果治疗、紫水晶碎片控制星冠；工作坊示例用 /tskill cast studio:aurora |
| Swords | blades | 钻石剑和回响碎片 |
| Emberblade | emberblade | 金剑和岩浆膏 |
| Storm | storm | 铜锭右键连招，使用 storm:mana |
| Play | 根目录散装示例 | 保留旧 ID 和按键，供已有服务器参考。它参与全量重载，不支持单包卸载 |

## 生命周期

- /tskill packs 列出当前已启用的命名包及直接依赖。
- /tskill reload gallery 启用或替换指定包。其他包沿用上次通过检查的定义，未保存好的兄弟包不阻止本次更新。
- /tskill unload gallery 仅从当前运行实例移除，不删除文件。要永久移除，请在成功卸载后把该目录移到 packs 之外。只要目录还在，全量重载和重启会重新发现它。
- /tskill reload 重新扫描整个目录，含根资源、全部技能与包。它会结束原有技能的活动实例。宿主设置和外部服务选择在重启时读取。

先在后台校验，再在主线程刻边界替换目录。校验失败保留原目录和在场技能。重载会结束该包及其依赖者的旧施法，清理相应对象、投射物、区域、状态、位移、可停止的特效和排队输入。已结算的伤害、冷却与施法者变量保留。资源定义不变时保留本地余额，定义更改或移除时清除对应的本地余额，外部账户仍由提供者管理。其他包继续运行。

## 写一个包

在 packs/ember/pack.yml 声明元数据，id 必须与目录同名。namespaces 默认仅包含 id，depends 默认为空。包名和命名空间使用小写字母开头，后续可含小写字母、数字、下划线和连字符，最长 32 个字符。

```yaml
id: ember
namespaces: [ember]
depends: [fuel]
```

在 packs/fuel/pack.yml 声明 id: fuel，在该目录的 resources.yml 定义资源。

```yaml
"fuel:energy": {max: 50, initial: 30, regenPerSecond: 1}
```

在 packs/ember/skills/flash.yml 写入下列内容。

```yaml
id: "ember:flash"
target: self
cost: {"fuel:energy": 5}
release:
  - fx: {id: "tickstage:solar", at: caster}
```

公开的跨包引用范围是根资源和直接依赖导出的资源，依赖不传递授权。技能、状态、特效、连招、被动、片段与绑定在本包编译。各包不能共享命名空间、对象组、命名区域或同一个按键与物品组合。先卸载依赖者再卸载基础包。api-only-skills 必须始终指向现有技能。包内不允许 config.yml 或符号链接。外观放在包的 displays.yml 顶层 groups 列表中，宿主显式设定的同组外观优先。

## Agent 和 SDK

```sh
node agent/agent.mjs init ./project ember
node agent/agent.mjs verify ./project ./export
node agent/agent.mjs check-packs ./export
```

使用新目录。复制 export/packs/ember 到插件数据目录的 packs 下。SDK 可用 compilePacks 导出多个 NamedSkillPack。check 和 build 支持多包项目，verify 执行单个包的场景。离线预览仍以单包目录为输入，含外部依赖的包要提供完整资源定义。
