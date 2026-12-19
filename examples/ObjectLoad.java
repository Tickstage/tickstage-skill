import com.google.gson.GsonBuilder;
import dev.tickstage.skill.core.CastResult;
import dev.tickstage.skill.core.CombatLimits;
import dev.tickstage.skill.core.Skill;
import dev.tickstage.skill.core.object.ObjectEvent;
import dev.tickstage.skill.offline.OfflinePack;
import dev.tickstage.skill.simulation.SkillSimulation;

import java.io.OutputStream;
import java.io.PrintStream;
import java.lang.management.ManagementFactory;
import java.util.*;

/** Standalone, bounded offline workload. See ObjectLoad.md for timing boundaries. */
class ObjectLoad {
    static final int TICKS = 200, SWORDS = 12, ROUNDS = 3;
    static final CombatLimits BASE = CombatLimits.DEFAULT;
    static final CombatLimits EXPANDED = new CombatLimits(BASE.casts(), BASE.projectiles(), BASE.zones(),
            BASE.objects(), BASE.objectsPerOwner(), BASE.objectWorkPerTick(), 2400);
    static final Runtime VM = Runtime.getRuntime();
    static final List<java.lang.management.GarbageCollectorMXBean> GC = ManagementFactory.getGarbageCollectorMXBeans();

    record Load(Skill summon, Skill line, Skill attack, Skill recall) {
        static Load load(String directory) {
            var packs = new ArrayList<OfflinePack>();
            try (var quiet = new PrintStream(OutputStream.nullOutputStream())) {
                if (OfflinePack.compile(new String[]{"--pack", directory}, quiet, System.err, packs::add) != 0)
                    throw new IllegalArgumentException("Cannot compile Swords pack");
            }
            var skills = packs.getFirst().skills();
            return new Load(required(skills, "summon"), required(skills, "line"),
                    required(skills, "attack"), required(skills, "recall"));
        }
        static Skill required(Map<String, Skill> skills, String name) {
            String id = "blades:" + name + "_swords";
            return Objects.requireNonNull(skills.get(id), "Missing skill " + id);
        }
    }

    record Timing(int samples, double p50, double p95, double p99, double max, int over50ms) {
        static Timing of(long[] values) {
            var sorted = values.clone();
            Arrays.sort(sorted);
            return new Timing(sorted.length, at(sorted, 50), at(sorted, 95), at(sorted, 99), at(sorted, 100),
                    (int)Arrays.stream(sorted).filter(t -> t > 50_000_000).count());
        }
        static double at(long[] sorted, int percentile) {
            return sorted[(sorted.length * percentile + 99) / 100 - 1] / 1_000_000d;
        }
    }
    record Memory(long heapUsedBytes, long gcCount, long gcTimeMs) {
        static Memory sample() {
            long count = 0, time = 0;
            for (var gc : GC) {
                count += Math.max(0, gc.getCollectionCount());
                time += Math.max(0, gc.getCollectionTime());
            }
            return new Memory(usedHeap(), count, time);
        }
    }

    record Round(int accepted, int rejected, int peakObjects, int hits, int arrivals,
                 int expired, int residualObjects, int pendingTasks, int recordedEvents, long sampledHeapPeakBytes,
                 Timing tickMs) {}
    record Result(String mode, int players, int movingLimit, int requestedObjects, int acceptedPerRound,
                  int rejectedPerRound, int peakObjects, int totalHits, int totalArrivals, int totalExpired,
                  Timing tickMs, Timing attackTickMs, long gcCount, long gcTimeMs, long heapStartBytes,
                  long sampledHeapPeakBytes, long heapEndBytes, List<Round> rounds) {}
    record Report(String schema, String workload, String java, String os, String arch, int jvmProcessors,
                  long maxHeapBytes, List<String> gc, int ticksPerRound, int swordsPerPlayer,
                  int measuredRounds, List<Integer> warmupPlayers, List<Result> results) {}

    static long usedHeap() { return VM.totalMemory() - VM.freeMemory(); }
    static void require(boolean ok, String message) {
        if (!ok) throw new IllegalStateException(message);
    }

    static Round run(Load load, int players, CombatLimits limits, long[] times, int offset) {
        try (var sim = new SkillSimulation(Map.of(), limits)) {
            var engine = sim.engine();
            var owners = new UUID[players];
            var targets = new UUID[players];
            var admitted = new boolean[players];
            for (int i = 0; i < players; i++) {
                double lane = i * 12d;
                owners[i] = sim.spawn("blue", 100, 0, 0, lane);
                targets[i] = sim.spawn("red", 100, 12, 0, lane);
                sim.setHitbox(targets[i], .6, 1.8);
            }
            int accepted = 0, rejected = 0, peak = 0;
            long heapPeak = usedHeap();
            for (int tick = 0; tick < TICKS; tick++) {
                long start = System.nanoTime();
                for (int i = 0; i < players; i++) {
                    UUID owner = owners[i];
                    double lane = i * 12d;
                    sim.move(targets[i], 12, 0, lane + 1.6 * Math.sin(.055 * tick + i * .23));
                    sim.move(owner, Math.min(tick, 25) * .055, 0, lane);
                    if (tick == 0) {
                        var result = engine.cast(owner, null, load.summon());
                        if (result == CastResult.ACCEPTED) {
                            admitted[i] = true;
                            accepted++;
                        } else if (result == CastResult.CAPACITY) rejected++;
                        else throw new IllegalStateException("Unexpected admission result " + result);
                    }
                    if (!admitted[i]) continue;
                    Skill skill = switch (tick) {
                        case 10 -> load.line();
                        case 25, 100 -> load.attack();
                        case 106 -> load.recall();
                        default -> null;
                    };
                    if (skill != null && engine.cast(owner, skill == load.attack() ? targets[i] : null, skill)
                            != CastResult.ACCEPTED) throw new IllegalStateException("Rejected " + skill.id());
                }
                sim.advance(1);
                times[offset + tick] = System.nanoTime() - start;
                int live = engine.activeObjects();
                peak = Math.max(live, peak);
                heapPeak = Math.max(heapPeak, usedHeap());
                require(live == (tick + 1 == TICKS ? 0 : SWORDS * accepted), "Unexpected object lifetime or overlap");
                if (tick == 94 || tick == 149) {
                    for (int i = 0; i < players; i++) {
                        var group = engine.objects(owners[i], "blades:swords");
                        require(group.size() == (admitted[i] ? SWORDS : 0), "Unexpected object ownership");
                        for (var obj : group) require(obj.state().equals("orbit"), "Failed to return to orbit");
                        require(sim.health(targets[i]) == (admitted[i] ? 52 : 100), "Wrong target health");
                    }
                }
            }
            require(accepted == Math.min(players, limits.movingObjects() / SWORDS), "Admission mismatch");
            require(engine.capacityRejections() == rejected, "Rejection counter mismatch");
            require(sim.errors().isEmpty(), "Simulation errors");
            int arrivals = 0, expired = 0;
            for (var event : sim.objectEvents()) {
                if (event.kind() == ObjectEvent.Kind.ARRIVED) arrivals++;
                if (event.kind() == ObjectEvent.Kind.EXPIRED) expired++;
            }
            var hits = sim.hits();
            require(hits.size() == peak && arrivals == 2 * peak && expired == peak, "Hit/arrival/expiry mismatch");
            for (var hit : hits) require(hit.tick() < 95 && hit.healthLost() == 4d, "Unexpected hit after recall");
            for (int i = 0; i < players; i++) {
                sim.remove(owners[i]);
                sim.remove(targets[i]);
            }
            require(engine.activeObjects() == 0 && engine.pendingTasks() == 0 && engine.activeCasts() == 0,
                    "Objects, tasks or casts left after removal");
            return new Round(accepted, rejected, peak, hits.size(), arrivals, expired, engine.activeObjects(),
                    engine.pendingTasks(), sim.recordedEvents(), Math.max(heapPeak, usedHeap()),
                    Timing.of(Arrays.copyOfRange(times, offset, offset + TICKS)));
        }
    }

    static Result measure(Load load, int players, CombatLimits limits) {
        var rounds = new ArrayList<Round>();
        var times = new long[ROUNDS * TICKS];
        var attack = new long[ROUNDS * 60];
        var start = Memory.sample();
        for (int r = 0; r < ROUNDS; r++) {
            rounds.add(run(load, players, limits, times, r * TICKS));
            System.arraycopy(times, r * TICKS + 25, attack, r * 60, 60);
        }
        var end = Memory.sample();
        var first = rounds.getFirst();
        return new Result(limits == BASE ? "default" : "expanded", players, limits.movingObjects(), players * SWORDS,
                first.accepted(), first.rejected(), first.peakObjects(), rounds.stream().mapToInt(Round::hits).sum(),
                rounds.stream().mapToInt(Round::arrivals).sum(), rounds.stream().mapToInt(Round::expired).sum(),
                Timing.of(times), Timing.of(attack), end.gcCount() - start.gcCount(), end.gcTimeMs() - start.gcTimeMs(),
                start.heapUsedBytes(), rounds.stream().mapToLong(Round::sampledHeapPeakBytes).max().orElseThrow(),
                end.heapUsedBytes(), rounds);
    }

    public static void main(String[] args) {
        if (args.length != 1) throw new IllegalArgumentException("Usage: ObjectLoad.java <Swords plugins/TickstageSkill>");
        var load = Load.load(args[0]);
        var warmup = List.of(50, 100, 200);
        for (int count : warmup) run(load, count, EXPANDED, new long[TICKS], 0);
        var results = new ArrayList<Result>();
        for (int count : warmup) {
            results.add(measure(load, count, BASE));
            results.add(measure(load, count, EXPANDED));
        }
        var report = new Report("tickstage.object-load.v1", "SkillSimulation, offline, no Paper or rendering",
                System.getProperty("java.version"), System.getProperty("os.name"), System.getProperty("os.arch"),
                VM.availableProcessors(), VM.maxMemory(), GC.stream().map(g -> g.getName()).toList(),
                TICKS, SWORDS, ROUNDS, warmup, results);
        System.out.println(new GsonBuilder().setPrettyPrinting().create().toJson(report));
    }
}
