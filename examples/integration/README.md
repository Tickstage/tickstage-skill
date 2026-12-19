# TickstageSkill 第三方插件接入示例

在独立 Paper 1.21.11 测试服验证 TickstageSkill 与外部插件的服务注册、等级复核、资源扣费和动作回调。这个示例内含两个接入演示技能、两个仅供非玩家验证的技能和两种资源。不要与 Swords、Play 或已有服的配置合并，启用外部资源服务会接管整本账。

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
| BRIDGE_VERIFY FAIL | 验证失败，检查随附异常、服务注册状态及相关技能的配置 |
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

## 非玩家控制器与第三方伤害取消

仅在空白隔离服执行。需要允许怪物生成，建议普通难度。使用控制台或同时具备 `skillbridge.admin` 与 `tickstage.skill.admin` 的测试管理员。等待前一轮验证结束后执行：

```text
skillbridge boss
```

这个命令会在出生点所在区块的高空临时生成两只牛和一只史莱姆，覆盖全服当前的伤害观察记录。它不会自动启动，不会伤害玩家。只在本次施法者与本次目标之间注册伤害取消条件。正常结束或发生异常时会注销测试监听器并移除测试实体，释放本次申请的区块票。

| 检查点 | 通过条件 |
|---|---|
| BOSS_PHASE_REVOKED | 施法受理后第 3 刻改变阶段，原授权回调在第 10 刻拒绝释放，结果为 NOT_AUTHORIZED，法力与冷却不变 |
| BOSS_ISOLATION PASS | 同一实体的两次施法和另一实体的施法各自生成两个对象和一个区域。按句柄清除第一组只影响这一组，按实体重置清除第二组，另一实体仍有完整三项 |
| 伤害观察记录 | 命令自动执行 tskill damage watch 和 tskill damage。第三方监听器在 HIGHEST 取消伤害，检查提交 1 次、取消 1 次、实际扣血 0 次以及对应的 castId |
| BOSS_DAMAGE_CANCELLED | 日志里的 castId 与伤害观察一致，目标血量不变，法力 39。技能已支付 1 点，未触发 onDamage 的 1 点返还 |
| BOSS_VERIFY PASS | 另一施法者死亡后原句柄没有存活派生物，重复清理不再移除任何项 |

若出现 BOSS_VERIFY FAIL，请检查异常、插件加载顺序、世界生成规则与服务注册状态。该验证控制器负责断言被取消的事件与实际血量，观察记录的文字和编号仍需与日志交叉核对。

### 接口约定

```java
var request = api.castTracked(owner, null, "bridge:field", 1, () -> encounter.phase() == expectedPhase);
if (request.result() == TickstageSkillApi.Result.ACCEPTED) {
    var handle = request.handle();
    var snapshot = api.status(handle);
    if (snapshot != null && snapshot.objects() > 0) {
        api.clearCast(handle);
    }
}
```

实际可编译用法见 src/BossProbe.java。定点入口为 `castAtTracked(owner, point, skillId, level, permit)`。受理失败返回空句柄，受理成功后保存原始句柄，不能用编号重建。状态快照的 ENDED 只代表施法时间轴结束，独立对象、区域、投射物和特效仍需查看对应计数。普通 cancel 只停止当前施法；clearCast 按句柄清理，clearOwned 按施法者重置，均不退款或重置冷却。嵌套在战斗回调中清理会被拒绝，应推迟到下一次主线程调度。停用后重新取得服务与新句柄。

### 按施法读取伤害

在主线程对已受理的句柄调用 `api.damageHistory(handle)`。瞬发伤害可能在施法返回前已经入账，延迟命中则需要稍后重新读取。控制台无需提前打开 watch。每次读取都是独立快照，按发生顺序排列。

```java
var history = api.damageHistory(handle);
if (history != null && !history.expired() && !history.truncated()) {
    double confirmed = history.entries().stream()
            .map(TickstageSkillApi.DamageEntry::result)
            .filter(result -> result.outcome() == dev.tickstage.skill.core.DamageResult.Outcome.APPLIED)
            .mapToDouble(dev.tickstage.skill.core.DamageResult::healthLost).sum();
    // 这里只统计已确认的生命损失，未知结果不能推断为零伤害。
}
```

`skillbridge boss` 在独立测试服创建临时生物，先连续两次施法校验实际损失与疑似受伤保护，再让事件监听器取消第三次伤害，检查每条结果的目标与施法编号。只对这个临时目标重置一次保护计时，以便第三次触发事件。

### 施法生命周期

`skillbridge boss` 用 `api.subscribeCasts(owner, events::add)` 观察临时生物。通过 BOSS_LIFECYCLE 时已核对前摇撤权及原因、瞬发阶段顺序、其他生物隔离、时间轴结束时的存活对象和区域数，以及退订后不再接收事件。示例只在短期探针中保存事件列表，长时间运行的插件应按需消费并在停用时退订。
