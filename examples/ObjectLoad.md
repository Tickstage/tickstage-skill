# 十二剑离线负载基准

使用 Java 21、当前交付的 Tools 和 Swords 压缩包。这里测量单线程 SkillSimulation 的运行开销，包含离线世界的空间查询、轨迹与事件记录。它不连接 Minecraft 服务器，不涉及 Paper 世界访问、区块、展示实体、网络发包、其他插件或客户端渲染，不能换算成服务器 TPS 或承诺在线人数。

## 从仓库根目录复跑

```sh
set -eu
d=$(mktemp -d)
unzip -q target/dist/TickstageSkill-Tools.zip preview/target/skill-preview.jar -d "$d"
unzip -q target/dist/TickstageSkill-Swords.zip -d "$d"
jar="$d/preview/target/skill-preview.jar"
javac -proc:none --release 21 -cp "$jar" -d "$d" examples/ObjectLoad.java
mkdir -p target/qa
java -XX:ActiveProcessorCount=2 -Xms128m -Xmx512m -cp "$d:$jar" ObjectLoad "$d/plugins/TickstageSkill" > "$d/report.json"
cp "$d/report.json" target/qa/object-load.json
```

若只持有已解压的交付内容，在包含 ObjectLoad.java 的目录使用以下命令，将路径换成实际位置。

```sh
jar=/path/to/Tools/preview/target/skill-preview.jar
pack=/path/to/Swords/plugins/TickstageSkill
d=$(mktemp -d)
javac -proc:none --release 21 -cp "$jar" -d "$d" ObjectLoad.java
java -XX:ActiveProcessorCount=2 -Xms128m -Xmx512m -cp "$d:$jar" ObjectLoad "$pack" > object-load.json
```

基准通过 OfflinePack 解析技能包。技能 ID、运动参数、生命周期和命中伤害以随附的十二剑示例为准。若更换为其他平衡参数，先同步校验条件。异常或校验失败时退出码非零，诊断发往标准错误。

## 每轮负载

- 预热分别运行 50、100、200 名施法者各一轮，使用 2400 个运动对象的上限，预热不计入报告。正式阶段按相同人数顺序分别运行默认档和扩容档，扩容档只将 movingObjects 改成 2400。每个组合连续 3 轮，每轮 200 个战斗刻，按最快速度推进。
- 每名施法者有一个独立移动目标，目标碰撞箱宽 0.6 格、高 1.8 格。各组平行间隔 12 格，避免串线，不模拟人群聚集。被拒绝的施法者及其目标仍留在世界内移动。
- 第 0 刻所有人尝试召唤，按实际返回值记录 ACCEPTED 和 CAPACITY。第 10 刻列阵，第 25 刻出击，第 100 刻再次出击，第 106 刻提前召回。只向成功召唤的角色发送后续指令。第 95、150 刻逐人核对飞剑已归队、目标血量正确，第二轮追击不应产生任何伤害。
- 每刻检查存活对象数，按整组 12 把接纳，不接受一部分。第 200 刻先验证对象自然到期，再移除角色，检查存活对象、待执行任务和活跃施法归零。每轮新建独立模拟世界，报告只保存汇总数据，避免跨轮保留所有轨迹。
- 每刻从移动输入开始计时，到单次 sim.advance(1) 返回为止，包含该刻的施法和引擎执行。建图、编译、统计、逐人断言及结束后的移除不计入刻耗时。全程不主动触发 GC。为降低测试本身的影响，先编译 Java 程序再独立启动 JVM。

## JSON 口径

- 每个 results 元素对应一个人数和容量组合。acceptedPerRound 与 rejectedPerRound 为每轮人数，每轮均验证实际结果。peakObjects 为同时存活峰值。totalHits、totalArrivals、totalExpired 是三轮合计。每轮明细在 rounds 中。
- tickMs 合并 600 刻，attackTickMs 合并三轮的第 25 至 84 刻共 180 个样本。耗时单位为毫秒，百分位采用排序后向上取整的秩，另记最大值和大于 50 毫秒的样本数。
- gcCount 和 gcTimeMs 为该组合内各 JVM GC 管理计数器的增量和，包含该组合准备与清理，可能包含前一轮积累的垃圾。sampledHeapPeakBytes 为每刻后及轮次边界采样的已用堆峰值。堆采样包括尚未回收的对象，不能证明内存泄漏或推断进程常驻内存。比较版本时应保持 JVM 参数、硬件和负载一致，并重复独立运行观察波动。
