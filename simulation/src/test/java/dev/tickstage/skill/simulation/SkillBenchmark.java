package dev.tickstage.skill.simulation;

import dev.tickstage.skill.compiler.ActionCatalog;
import dev.tickstage.skill.compiler.DefinitionFiles;
import dev.tickstage.skill.compiler.ResourceCompiler;
import dev.tickstage.skill.compiler.SkillValidation;
import dev.tickstage.skill.core.ExtensionCall;
import dev.tickstage.skill.compiler.SkillCompiler;
import dev.tickstage.skill.compiler.StatusCompiler;
import dev.tickstage.skill.core.Action;
import dev.tickstage.skill.core.geometry.AreaTarget;
import dev.tickstage.skill.core.projectile.Aabb;
import dev.tickstage.skill.core.projectile.Vec3;
import dev.tickstage.skill.core.CastResult;
import dev.tickstage.skill.core.Skill;
import dev.tickstage.skill.core.SkillEngine;
import dev.tickstage.skill.core.resource.ResourceDefinition;
import dev.tickstage.skill.core.status.StatusDefinition;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/** Single-threaded offline workload. Each sample covers cast submissions and one simulation tick. */
public final class SkillBenchmark {
    static final int CASTERS = 100, TARGETS = 500, PERIOD = 200;
    private static final List<String> MIX = List.of("chain_lightning", "storm_field", "storm_lance");

    record Scenario(List<Skill> skills, Map<String, ResourceDefinition> resources) {}
    private static final class Counter {
        long calls, arguments;
        void receive(ExtensionCall call) {
            calls++;
            arguments += call.args().size();
        }
    }

    record State(int casts, int pending, int statuses, int zones, int projectiles, int motions) {
        static State read(SkillEngine engine) {
            return new State(engine.activeCasts(), engine.pendingTasks(), engine.activeStatuses(),
                    engine.activeZones(), engine.activeProjectiles(), engine.activeMotions());
        }

        boolean empty() {
            return casts == 0 && pending == 0 && statuses == 0 && zones == 0 && projectiles == 0 && motions == 0;
        }
    }

    record Timing(long p50, long p95, long p99, long max) {
        static Timing measure(long[] samples) {
            if (samples.length == 0) return new Timing(0, 0, 0, 0);
            Arrays.sort(samples);
            return new Timing(percentile(samples, 50), percentile(samples, 95), percentile(samples, 99),
                    samples[samples.length - 1]);
        }

        private static long percentile(long[] sorted, int percent) {
            return sorted[(int) ((sorted.length * (long) percent - 1) / 100)];
        }
    }

    record Result(int ticks, int attempts, int accepted, int hits, int heals, double restored, int errors, Timing timing,
                  int submissionTicks, Timing submissionTiming, long motionSteps, double distance,
                  int impactTicks, Timing impactTiming, long extensionCalls, long evaluatedArgs, State beforeClose, State afterClose) {
        void print(String phase) {
            System.out.printf(Locale.ROOT,
                    "%s ticks=%d attempts=%d accepted=%d hits=%d heals=%d restored=%.2f errors=%d tick_ms p50=%.6f p95=%.6f p99=%.6f max=%.6f%n",
                    phase, ticks, attempts, accepted, hits, heals, restored, errors, timing.p50 / 1e6, timing.p95 / 1e6,
                    timing.p99 / 1e6, timing.max / 1e6);
            System.out.printf(Locale.ROOT,
                    "%s submission_ticks=%d motion_steps=%d moved_blocks=%.3f submission_tick_ms p50=%.6f p95=%.6f p99=%.6f max=%.6f%n",
                    phase, submissionTicks, motionSteps, distance, submissionTiming.p50 / 1e6, submissionTiming.p95 / 1e6,
                    submissionTiming.p99 / 1e6, submissionTiming.max / 1e6);
            if (impactTicks > 0) System.out.printf(Locale.ROOT,
                    "%s impact_ticks=%d impact_tick_ms p50=%.6f p95=%.6f p99=%.6f max=%.6f%n",
                    phase, impactTicks, impactTiming.p50 / 1e6, impactTiming.p95 / 1e6,
                    impactTiming.p99 / 1e6, impactTiming.max / 1e6);
            System.out.println(phase + " extension_calls=" + extensionCalls + " evaluated_args=" + evaluatedArgs);
            System.out.println(phase + " beforeClose=" + beforeClose + " afterClose=" + afterClose);
            if (attempts > 0 && accepted == 0)
                throw new IllegalStateException("No cast was accepted. Check target, resources and prerequisite skills.");
            if (errors != 0 || !afterClose.empty()) throw new IllegalStateException("Simulation error or incomplete cleanup");
        }
    }

    public static void main(String[] args) throws IOException {
        if (args.length < 3) throw new IllegalArgumentException(
                "SkillBenchmark <skills> <statuses> <resources.yml> [--skill ID] [--actions actions.json] [--warmup N] [--ticks N] [--burst]");
        int warmup = 1000, ticks = 4000;
        boolean burst = false;
        String id = null;
        ActionCatalog actions = null;
        for (int i = 3; i < args.length; i++) {
            String arg = args[i];
            if (arg.equals("--burst")) {
                burst = true;
                continue;
            }
            if (++i == args.length) throw new IllegalArgumentException("Missing value for " + arg);
            switch (arg) {
                case "--skill" -> id = args[i];
                case "--actions" -> {
                    if (actions != null) throw new IllegalArgumentException("Duplicate --actions");
                    actions = ActionCatalog.parse(args[i], DefinitionFiles.read(Path.of(args[i])));
                }
                case "--warmup" -> warmup = Integer.parseInt(args[i]);
                case "--ticks" -> ticks = Integer.parseInt(args[i]);
                default -> throw new IllegalArgumentException("Unknown option " + arg);
            }
        }
        var scenario = load(Path.of(args[0]), Path.of(args[1]), Path.of(args[2]), id);
        System.out.printf("纯 Java 离线模拟，不能代表实服性能。JDK=%s casters=%d targets=%d period=%d mode=%s skills=%s%n",
                Runtime.version(), CASTERS, TARGETS, PERIOD, burst ? "burst" : "staggered",
                scenario.skills.stream().map(Skill::id).toList());
        if (actions != null) System.out.println("扩展动作只执行参数求值与计数回调，不包含第三方插件的实际逻辑。");
        run(scenario, warmup, burst, actions).print("warmup");
        run(scenario, ticks, burst, actions).print("measured");
    }

    static Scenario load(Path skills, Path statuses, Path resources, String selection) throws IOException {
        var definitions = new HashMap<String, StatusDefinition>();
        var statusCompiler = new StatusCompiler();
        for (var file : files(statuses)) {
            var status = statusCompiler.compile(file.toString(), Files.readString(file));
            if (definitions.put(status.id(), status) != null) throw new IllegalArgumentException("Duplicate status " + status.id());
        }
        var compiler = new SkillCompiler(definitions);
        var fragments = skills.resolveSibling("fragments");
        if (Files.isDirectory(fragments)) compiler = compiler.withLibrary(fragments, null);
        var registry = new HashMap<String, Skill>();
        for (var file : files(skills)) {
            var skill = compiler.compile(file.toString(), Files.readString(file));
            if (registry.put(skill.id(), skill) != null) throw new IllegalArgumentException("Duplicate skill " + skill.id());
        }
        var chosen = selection == null ? MIX : List.of(selection);
        var selected = chosen.stream().map(id -> {
            var skill = registry.get(id);
            if (skill == null) throw new IllegalArgumentException("Unknown skill " + id);
            return skill;
        }).toList();
        return new Scenario(selected, new ResourceCompiler().compile(resources.toString(), Files.readString(resources)));
    }

    private static List<Path> files(Path directory) throws IOException {
        try (var paths = Files.list(directory)) {
            return paths.filter(Files::isRegularFile).filter(p -> p.toString().matches(".*\\.ya?ml")).sorted().toList();
        }
    }

    private static boolean support(Skill skill) {
        return skill.allyTarget() || skill.release().stream().anyMatch(action ->
                action instanceof Action.Area area && area.target() != AreaTarget.ENEMIES
                || action instanceof Action.Zone field && field.spec().target() != AreaTarget.ENEMIES);
    }

    static Result run(Scenario scenario, int ticks, boolean burst) {
        return run(scenario, ticks, burst, null);
    }

    static Result run(Scenario scenario, int ticks, boolean burst, ActionCatalog actions) {
        if (ticks < 1) throw new IllegalArgumentException("Expected a positive tick count");
        var samples = new long[ticks];
        var impacts = new long[ticks];
        int impactTicks = 0;
        int interval = burst ? PERIOD : PERIOD / CASTERS;
        var submissions = new long[Math.ceilDiv(ticks, interval)];
        var sim = new SkillSimulation(scenario.resources);
        var engine = sim.engine();
        int attempts = 0, accepted = 0;
        var counter = new Counter();
        State before;
        try (sim) {
            var required = scenario.skills.stream().flatMap(s -> s.extensions().stream()).distinct().toList();
            if (!required.isEmpty()) {
                if (actions == null) throw new IllegalArgumentException("Extension benchmark requires --actions actions.json");
                var checks = SkillValidation.effectsOnly(id -> true).withActions(actions);
                for (var skill : scenario.skills) checks.check(skill.id(), skill);
                for (var signature : required) sim.register(signature, counter::receive);
            }
            var targets = new UUID[TARGETS];
            var casters = new UUID[CASTERS];
            // A single dense grid. Each aim point is 3.75 blocks ahead along X.
            for (int i = 0; i < TARGETS; i++) {
                targets[i] = sim.spawn("red", 1e9, (i % 25) * .75, 0, (i / 25) * .75);
            }
            boolean ground = scenario.skills.stream().anyMatch(Skill::pointTarget);
            if (ground) sim.projectileWorld().addObstacle(new Aabb(new Vec3(-64, -2, -64), new Vec3(64, -1, 64)));
            double startingHealth = scenario.skills.stream().anyMatch(SkillBenchmark::support) ? 5e8 : 1e9;
            for (int i = 0; i < CASTERS; i++) {
                casters[i] = sim.spawn("blue", 1e9, startingHealth, (i % 10) * 1.5 - 3.75, 0, (i / 10) * 1.5);
                sim.setAttribute(casters[i], "attack", 4);
                if (ground) sim.face(casters[i], 3.75, -1, 0);
            }
            for (int tick = 0; tick < ticks; tick++) {
                long outcomes = sim.impactCount() + counter.calls;
                long start = System.nanoTime();
                int phase = tick % PERIOD;
                if (tick % interval == 0) {
                    int first = burst ? 0 : phase / (PERIOD / CASTERS);
                    int end = burst ? CASTERS : first + 1;
                    for (int i = first; i < end; i++) {
                        var skill = scenario.skills.get((i + tick / PERIOD) % scenario.skills.size());
                        var target = switch (skill.target()) {
                            case SELF, AIM, POINT -> null;
                            case ALLY -> casters[i ^ 1]; // Pair adjacent teammates in each row.
                            case ENEMY -> targets[(i / 10) * 50 + (i % 10) * 2];
                        };
                        attempts++;
                        if (engine.cast(casters[i], target, skill) == CastResult.ACCEPTED) accepted++;
                    }
                }
                engine.tick();
                samples[tick] = System.nanoTime() - start;
                // Delayed damage, healing and extension callbacks may run well after the input tick.
                if (sim.impactCount() + counter.calls != outcomes) impacts[impactTicks++] = samples[tick];
                // Include the same engine tick as the overall measurement. A burst can occur
                // less than 1% of the time, so the overall P99 can omit every submission.
                if (tick % interval == 0) submissions[tick / interval] = samples[tick];
            }
            before = State.read(engine);
        }
        var heals = sim.heals();
        double restored = heals.stream().mapToDouble(SkillSimulation.Heal::restored).sum();
        return new Result(ticks, attempts, accepted, sim.hits().size(), heals.size(), restored, sim.errors().size(),
                Timing.measure(samples), submissions.length, Timing.measure(submissions),
                sim.motionWorld().steps(), sim.motionWorld().distance(),
                impactTicks, Timing.measure(Arrays.copyOf(impacts, impactTicks)),
                counter.calls, counter.arguments, before, State.read(engine));
    }
}
