# TickstageSkill 第三方插件接入示例

在独立 Paper 1.21.11 测试服验证 TickstageSkill 与外部插件的服务注册、等级复核、资源扣费和动作回调。这个示例只认两个技能和两种资源。不要与 Swords、Play 或已有服的配置合并，启用外部资源服务会接管整本账。

## 离线构建

使用 JDK 21、Bash 和 unzip。在仓库根目录先执行 `bash assemble.sh --offline`，再执行以下命令。

```sh
bash examples/integration/build.sh
```

默认从 target/dist 的 Play 和 Tools 包读取实际发布 JAR。也可直接传入两个文件。

```sh
bash examples/integration/build.sh /path/to/TickstageSkill.jar /path/to/skill-check.jar
```

编译时从 STUDIO_LOCAL_M2 或 ~/.m2/repository 取缓存的 Paper 1.21.11 API、Kyori 与 BungeeCord 依赖。可用 PAPER_API_JAR 指定 Paper API。脚本不会下载依赖、启动服务、向已有服安装插件或把引擎 API 打入伴生插件。

- `BRIDGE_ACCOUNTS PASS` 表示独立测试通过，包括无效价格和服务关闭、双资源原子扣费、会话失效、等级降低、未知技能、错误动作和上限钳制。
- `BRIDGE_BUILD PASS` 表示配置已通过 skill-check 的扩展声明校验，编译和打包完成。此时还没有验证真实 Paper 运行。
- 输出为 examples/integration/target/TickstageBridgeExample.zip，也可直接复制同级 server/plugins 目录。请从构建目录复制到全新测试服运行，避免把运行中的世界存放在构建目录。

## 真实 Paper 控制台验证

把压缩包解到空测试服根目录，启动后等待 `BRIDGE_READY`。主插件先加载，启动初期可能提示等待服务注册。控制台执行以下命令。

```text
tskill actions
skillbridge verify
```

扩展清单应显示 `bridge:mark`，参数为 power 和 element。verify 使用临时不可见盔甲架，不需要玩家在线。它会暂时保留出生点区块，完成、异常或停服时移除盔甲架并释放自己申请的区块票。约 26 刻后核实以下结果。

| 日志 | 应观察到的结果 |
|---|---|
| BRIDGE_REVOKED | 第 3 刻撤权，10 刻前摇结束后 mana 40、focus 5、付款 0、动作 0、冷却 0 |
| BRIDGE_VERIFY PASS | 重新授予等级 2，mana 32、focus 4、付款 1、动作 1、power 6，冷却期内再次尝试未扣费 |
| BRIDGE_VERIFY FAIL | 验证失败，检查随附异常、服务注册状态及两个技能的配置 |
| BRIDGE_CLOSED | 插件已停用，定时任务、注册和临时账户已清理 |

可重复执行。验证过程中再次执行只会提示已有任务。控制台自检使用可信 API 和动态授权回调。真实玩家命令对 SkillLevelProvider 的查询需另行执行下列步骤。

## 玩家入口验证

测试玩家需要 `tickstage.skill.use`，管理命令需要 `skillbridge.admin`，默认仅管理员具备。以下示例使用在线玩家 Alex。

1. 控制台执行 `skillbridge grant Alex 2`，玩家执行 `/tskill cast bridge:hosted`。等待 10 刻后用 `skillbridge status Alex` 核对余额 32 和 4，动作次数 1，power 6。
2. 玩家执行 `/tskill cast bridge:external` 应被拒绝。该技能只允许外部插件调用。
3. 控制台执行 `skillbridge cast Alex` 后在 10 刻内执行 `skillbridge grant Alex 0`。前摇结束后余额与动作次数应保持不变。单独重试应返回 NOT_AUTHORIZED。
4. 重新授权后由控制台执行 `skillbridge cast Alex`。ACCEPTED 只表示受理。等待前摇结束再次查看账户，余额为 24 和 3，动作次数 2。此时立即重试返回 COOLDOWN。
5. 玩家重新登录后需再次授权。可在控制台用 `tskill actions export` 导出实际签名供离线核对。

## 实现边界

BridgeAccounts 使用单线程内存账户，退出即移除，没有再生、数据库持久化或自动重试。grant 只修改授权等级，不重置已存在的余额。资源、等级和动作都通过 Bukkit ServicesManager 注册，施法入口每次重新读取 TickstageSkillApi。动作将带符号的 power 数值记录到自己的账户，以便核对实际结算，未执行外部伤害。前摇撤权通过 permit 复核，无需强制打断。每次扣费先完整检查两种资源后一次提交，动作失败不会触发再次扣费或补发。
