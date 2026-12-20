package dev.tickstage.skill.preview;

import com.google.gson.Gson;
import dev.tickstage.skill.offline.OfflinePack;
import dev.tickstage.skill.embedded.fx.format.Playback;

import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

public final class Preview {
    private static final String HELP = """
            java -jar skill-preview.jar --pack <技能包目录> --chase <对象组>  生成并执行追击场景，报告内含 script。
            java -jar skill-preview.jar --pack <技能包目录> --scenario <场景.json>
            场景按给定顺序执行同刻步骤，默认 JSON，--format html 输出逐刻回放。0 通过，1 验证失败，2 输入错误。
            java -jar skill-preview.jar --pack <技能包目录> (--skill <技能ID> | --combo <连招ID> --press 12,24)
              [--format json|html]
              [--effects <Studio effects 目录>] [--resource-pack <resourcepack.zip>]
              [--pack-sha1 <资源包 SHA-1>] [--config <配置路径>]
              [--level 1] [--ticks 120] [--distance 4] [--targets 3] [--mode vanilla|internal] [--seed 1]
              [--release <绝对刻> | --interrupt <绝对刻>]
              [--caster attack=10] [--target armor=0] [--resource mana=100]
            --resource-pack 读取本次使用的 Studio 模型和 PNG，校验 SHA-1 和 SHA-256 后生成 3D 视图。
            输出到标准输出，默认 JSON。属性和初始资源参数可重复指定不同的键。
            20 刻为 1 秒。第 0 刻受理，操作安排在对应刻推进之后。默认自动满蓄。
            离线世界按点模拟角色，没有原版受伤无敌帧和第三方伤害事件。连招第一段在第 0 刻触发。
            --press 仅填写后续各段的绝对刻，逗号分隔，严格递增。使用实际连招窗口，无按键缓冲。
            --level 适用于所有段。--caster 和 --target 支持 health、max_health、attack 等属性。
            """;
    private Preview() {}

    public static void main(String[] args) {
        if (args.length == 1 && args[0].equals("--version")) {
            System.out.println(Preview.class.getPackage().getImplementationVersion());
            return;
        }
        System.exit(run(args, System.out, System.err));
    }

    static int run(String[] args, PrintStream out, PrintStream err) {
        if (args.length == 1 && ("--help".equals(args[0]) || "-h".equals(args[0]))) {
            out.print(HELP);
            return 0;
        }
        if (java.util.Arrays.asList(args).contains("--scenario") || java.util.Arrays.asList(args).contains("--chase")) return Scenario.run(args, out);
        var packArgs = new ArrayList<String>();
        var options = new Options();
        try {
            options.parse(args, packArgs);
        } catch (IllegalArgumentException invalid) {
            err.println(invalid.getMessage());
            err.print(HELP);
            return 2;
        }
        try (var quiet = new PrintStream(OutputStream.nullOutputStream())) {
            var packs = new ArrayList<OfflinePack>();
            int status = OfflinePack.compile(packArgs.toArray(String[]::new), quiet, err, packs::add);
            if (status != 0) return status;
            var pack = packs.getFirst();
            var trace = Replay.run(pack, options);
            if (options.resourcePack != null) trace = withModels(trace, pack, options.resourcePack);
            var json = new Gson().toJson(trace);
            String payload = options.html ? html(json, trace.scene() != null) : json;
            byte[] bytes = payload.getBytes(StandardCharsets.UTF_8);
            if (bytes.length >= 32 * 1024 * 1024)
                throw new IllegalArgumentException("回放文件超过 32 MiB，请缩短 --ticks 或减少目标");
            out.write(bytes);
            out.write('\n');
            return out.checkError() ? 1 : 0;
        } catch (IOException | IllegalArgumentException | IllegalStateException failure) {
            err.println("无法生成技能回放 " + failure.getMessage());
            return 1;
        }
    }

    record Scene(StudioPack.Assets assets, List<List<StudioFrames.Pose>> frames,
                 List<StudioFrames.Emission> emissions, List<StudioFrames.Sound> sounds) {}

    private static Replay.Trace withModels(Replay.Trace trace, OfflinePack pack, Path archive) throws IOException {
        var used = new TreeMap<String, Playback>();
        for (var e : trace.events()) {
            if (!e.get("type").getAsString().equals("fx")) continue;
            String id = e.get("id").getAsString();
            var playback = pack.effects().get(id);
            if (playback != null) used.put(id, playback);
        }
        if (used.isEmpty()) {
            trace.warnings().add("本次施法未触发 Studio 特效，未读取资源包。");
            return trace;
        }
        var assets = StudioPack.load(archive, used.values());
        var player = new StudioFrames(trace.frames());
        var poses = player.render(trace.events(), used);
        var emissions = player.emissions();
        var sounds = player.sounds();
        if (player.dropped() > 0) trace.warnings().add("超过显示预算，省略 " + player.dropped() + " 条粒子或声音明细。");
        if (poses.stream().allMatch(List::isEmpty) && emissions.isEmpty()) {
            trace.warnings().add("当前时间范围内没有可绘制的 Studio 模型或粒子。");
            return trace;
        }
        return new Replay.Trace(trace.schema(), trace.skill(), trace.combo(), trace.ticks(), trace.mode(),
                trace.frames(), trace.events(), trace.warnings(), new Scene(assets, poses, emissions, sounds));
    }

    private static String html(String json, boolean withModels) throws IOException {
        String renderer = "";
        if (withModels) {
            try (var js = Preview.class.getResourceAsStream("viewer3d.js")) {
                if (js == null) throw new IOException("缺少三维回放脚本");
                renderer = new String(js.readAllBytes(), StandardCharsets.UTF_8);
            }
        }
        try (var template = Preview.class.getResourceAsStream("viewer.html")) {
            if (template == null) throw new IOException("缺少回放模板");
            String text = new String(template.readAllBytes(), StandardCharsets.UTF_8);
            return text.replace("/*__TICKSTAGE_VIEWER3D__*/", renderer)
                    .replace("__TICKSTAGE_TRACE__", json);
        }
    }

    static final class Options {
        private static final Set<String> PACK = Set.of("--pack", "--effects", "--pack-sha1", "--config");
        final Map<String, Double> caster = new HashMap<>(), target = new HashMap<>(), resources = new HashMap<>();
        String id, combo;
        Path resourcePack;
        final ArrayList<Integer> presses = new ArrayList<>();
        boolean html, internal;
        int ticks = 120, level = 1, targets = 3, release = -1, interrupt = -1;
        long seed = 1;
        Double distance;

        void parse(String[] args, ArrayList<String> packArgs) {
            var seen = new HashSet<String>();
            for (int i = 0; i < args.length; i += 2) {
                String key = args[i];
                if (i + 1 == args.length || args[i + 1].isBlank() || args[i + 1].startsWith("--"))
                    throw new IllegalArgumentException(key + " 缺少值");
                String value = args[i + 1];
                if (key.equals("--caster") || key.equals("--target") || key.equals("--resource")) {
                    var values = key.equals("--caster") ? caster : key.equals("--target") ? target : resources;
                    int equal = value.indexOf('=');
                    if (equal < 1 || !value.substring(0, equal).matches(key.equals("--resource")
                            ? "[a-z][a-z0-9_.-]*(?::[a-z][a-z0-9_.-]*)?" : "[a-z][a-z0-9_]*"))
                        throw new IllegalArgumentException(key + " 需要 名称=数值");
                    var name = value.substring(0, equal);
                    if (values.putIfAbsent(name, number(value.substring(equal + 1))) != null)
                        throw new IllegalArgumentException("重复设置 " + key + " " + name);
                    continue;
                }
                if (!seen.add(key)) throw new IllegalArgumentException("重复参数 " + key);
                if (PACK.contains(key)) {
                    packArgs.add(key);
                    packArgs.add(value);
                    continue;
                }
                switch (key) {
                    case "--resource-pack" -> resourcePack = Path.of(value);
                    case "--skill" -> id = value;
                    case "--combo" -> combo = value;
                    case "--press" -> {
                        int last = 0;
                        for (var time : value.split(",", -1)) {
                            int tick = integer(key, time, 1, 1200);
                            if (tick <= last || presses.size() >= 15)
                                throw new IllegalArgumentException("连招输入须严格递增，最多 15 个后续输入");
                            presses.add(tick);
                            last = tick;
                        }
                    }
                    case "--ticks" -> ticks = integer(key, value, 1, 1200);
                    case "--level" -> level = integer(key, value, 1, 1000);
                    case "--targets" -> targets = integer(key, value, 1, 12);
                    case "--release" -> release = integer(key, value, 0, 1200);
                    case "--interrupt" -> interrupt = integer(key, value, 0, 1200);
                    case "--seed" -> seed = Long.parseLong(value);
                    case "--distance" -> {
                        distance = number(value);
                        if (distance <= 0 || distance > 64) throw new IllegalArgumentException("距离须大于 0 且不超过 64");
                    }
                    case "--format" -> html = choice(value, "json", "html");
                    case "--mode" -> internal = choice(value, "vanilla", "internal");
                    default -> throw new IllegalArgumentException("未知参数 " + key);
                }
            }
            if (!seen.contains("--pack") || (id == null) == (combo == null))
                throw new IllegalArgumentException("需要 --pack，并选择 --skill 或 --combo");
            if ((combo == null) != presses.isEmpty()) throw new IllegalArgumentException("--combo 和 --press 必须配合使用");
            if (!presses.isEmpty() && presses.getLast() > ticks) throw new IllegalArgumentException("连招输入超过回放时长");
            if (release >= 0 && interrupt >= 0) throw new IllegalArgumentException("不能同时指定释放和打断");
            if (Math.max(release, interrupt) > ticks) throw new IllegalArgumentException("操作时刻超过回放时长");
        }

        private static boolean choice(String value, String first, String second) {
            if (value.equals(first)) return false;
            if (value.equals(second)) return true;
            throw new IllegalArgumentException("请指定 " + first + " 或 " + second);
        }

        private static double number(String value) {
            double number = Double.parseDouble(value);
            if (!Double.isFinite(number)) throw new IllegalArgumentException("需要有限数值");
            return number;
        }

        private static int integer(String key, String value, int min, int max) {
            int n = Integer.parseInt(value);
            if (n < min || n > max) throw new IllegalArgumentException(key + " 需要 " + min + ".." + max);
            return n;
        }
    }
}
