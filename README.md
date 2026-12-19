# Tickstage Skill

用 JDK 21、Maven 和 Node.js 24 运行 `bash assemble.sh`。依赖已缓存时可以加 `--offline`。构建会运行 Java、TypeScript 和跨语言测试，解压生成的服务端包并检查连招伤害，最后验证外部调用示例和离线工具。

## 独立使用

在 Paper 1.21.11 新服根目录解压 Play、Emberblade、Storm 中的一个包。不要覆盖已有服务器。Play 预先启用示例按键和被动，单独安装 JAR 时默认关闭。给测试玩家授予 `tickstage.skill.use`，用 `/tskill list` 查看技能，按 bindings.yml 操作。被动还需授予相应的 `tickstage.skill.passive.<规则ID>`。不配置等级服务时，普通技能按 1 级使用。资源由本地账户管理。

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
