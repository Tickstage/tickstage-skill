package dev.tickstage.skill.preview;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.tickstage.skill.core.CastResult;
import dev.tickstage.skill.core.object.ObjectEngine.Pose;
import dev.tickstage.skill.core.object.ObjectSnapshot;
import dev.tickstage.skill.core.projectile.Vec3;
import dev.tickstage.skill.core.projectile.Aabb;
import dev.tickstage.skill.offline.OfflinePack;
import dev.tickstage.skill.simulation.SkillSimulation;

import java.io.ByteArrayOutputStream;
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
import java.util.UUID;

import static dev.tickstage.skill.preview.ScenarioInput.*;

/** Runs a bounded, ordered input script against the normal pack compiler and combat engine. */
final class Scenario {
    private static final int MAX_OBJECTS = 512;
    private static final int MAX_EVENTS = 16_384;
    private static final int MAX_CHECKS = 4096;
    private static final Set<String> FLAGS = Set.of("--scenario", "--format", "--pack", "--effects", "--pack-sha1", "--config");
    private record Check(int tick, String actor, String field, Object expected, Object actual, boolean ok) {}
    private record Report(String schema, boolean ok, int ticks, List<Check> checks, List<JsonObject> events,
                          List<String> errors) {}

    private final List<Check> checks = new ArrayList<>();
    private final List<JsonObject> events = new ArrayList<>();
    private final List<String> errors = new ArrayList<>();
    private final Map<String, UUID> ids = new HashMap<>();
    private final Map<UUID, String> names = new HashMap<>();
    // Normalize process-wide handles to scenario-local IDs for deterministic replay files.
    private final Map<Long, Integer> casts = new HashMap<>();
    private final Map<UUID, Integer> hits = new HashMap<>();
    private int tick, hitIndex, objectIndex, obstacles;
    private boolean failed;
    private final SkillSimulation sim;
    private final OfflinePack pack;

    private final ScenarioMovie movie;

    private Scenario(OfflinePack pack, SkillSimulation sim, ScenarioMovie movie) {
        this.movie = movie;
        this.pack = pack;
        this.sim = sim;
    }

    static int run(String[] args, PrintStream out) {
        Report report;
        int code;
        String page = null;
        try {
            var options = new HashSet<String>();
            var packArgs = new ArrayList<String>();
            Path file = null;
            boolean html = false;
            for (int i = 0; i < args.length; i += 2) {
                String flag = args[i];
                if (!FLAGS.contains(flag) || !options.add(flag) || i + 1 == args.length
                        || args[i + 1].isBlank() || args[i + 1].startsWith("--"))
                    throw new IllegalArgumentException("Invalid scenario option " + flag);
                if (flag.equals("--scenario")) file = Path.of(args[i + 1]);
                else if (flag.equals("--format")) {
                    html = switch (args[i + 1]) {
                        case "html" -> true;
                        case "json" -> false;
                        default -> throw new IllegalArgumentException("Expected --format json or html");
                    };
                } else { packArgs.add(flag); packArgs.add(args[i + 1]); }
            }
            if (file == null || !options.contains("--pack"))
                throw new IllegalArgumentException("Expected --pack and --scenario");
            var script = read(file);
            var packs = new ArrayList<OfflinePack>();
            var diagnostics = new ByteArrayOutputStream();
            try (var quiet = new PrintStream(OutputStream.nullOutputStream());
                 var err = new PrintStream(diagnostics, true, StandardCharsets.UTF_8)) {
                if (OfflinePack.compile(packArgs.toArray(String[]::new), quiet, err, packs::add) != 0)
                    throw new IllegalArgumentException(diagnostics.toString(StandardCharsets.UTF_8).strip());
            }
            var pack = packs.getFirst();
            try (var world = new SkillSimulation(pack.resources())) {
                var movie = html ? new ScenarioMovie() : null;
                report = new Scenario(pack, world, movie).execute(script);
                if (html) page = movie.html(report);
            }
            code = report.ok() ? 0 : 1;
        } catch (IOException | RuntimeException invalid) {
            var message = invalid.getMessage() == null ? invalid.getClass().getSimpleName() : invalid.getMessage();
            report = new Report("tickstage.scenario.v1", false, 0, List.of(), List.of(),
                    List.of(message.substring(0, Math.min(message.length(), 4096))));
            code = 2;
        }
        out.writeBytes((page == null ? new Gson().toJson(report) : page).getBytes(StandardCharsets.UTF_8));
        out.println();
        return out.checkError() ? 1 : code;
    }

    private Report execute(JsonObject script) {
        int limit = integer(script, "ticks", 0, 1200);
        for (var entry : array(script, "actors", 1, 64)) spawn(entry);
        var steps = array(script, "steps", 1, 512);
        for (int i = 0; i < steps.size(); i++) {
            try {
                var step = fields(steps.get(i), "step", "tick", "cast", "move", "obstacle", "assert");
                int at = integer(step, "tick", tick, limit);
                if (step.size() != 2) throw new IllegalArgumentException("Each step requires one action");
                if (!advance(at)) break;
                if (step.has("cast")) cast(step.get("cast"));
                else if (step.has("move")) move(step.get("move"));
                else if (step.has("obstacle")) obstacle(step.get("obstacle"));
                else verify(step.get("assert"));
                if (!withinBudget()) break;
                collect();
            } catch (IllegalArgumentException invalid) {
                throw new IllegalArgumentException("steps[" + i + "] " + invalid.getMessage(), invalid);
            }
        }
        if (errors.isEmpty()) advance(limit);
        if (checks.isEmpty() && errors.isEmpty()) throw new IllegalArgumentException("Expected at least one cast or assertion");
        if (movie != null) movie.record(tick, sim);
        return new Report("tickstage.scenario.v1", !failed && errors.isEmpty(), tick, checks, events, errors);
    }

    private boolean advance(int at) {
        if (at == tick) return true;
        while (tick < at) {
            // All actions at this tick have finished. Capture before the next tick mutates positions.
            if (movie != null) movie.record(tick, sim);
            sim.advance(1);
            tick++;
            if (!withinBudget()) return false;
        }
        collect();
        return true;
    }

    private boolean withinBudget() {
        if (sim.recordedEvents() > MAX_EVENTS || checks.size() > MAX_CHECKS || sim.engine().activeObjects() > MAX_OBJECTS)
            errors.add("Simulation budget exceeded at tick " + tick);
        if (!sim.errors().isEmpty()) {
            var e = sim.errors().getFirst();
            errors.add("tick " + e.tick() + " " + e.skillId() + ": " + e.cause().getMessage());
        }
        return errors.isEmpty();
    }

    private void spawn(JsonElement entry) {
        var spec = fields(entry, "actor", "id", "team", "health", "at", "hitbox", "attributes");
        String name = id(spec, "id");
        if (ids.containsKey(name)) throw new IllegalArgumentException("Duplicate actor " + name);
        var at = point(spec, "at");
        double health = spec.has("health") ? number(spec.get("health"), "health", 0, 1e9) : 100;
        UUID actor = sim.spawn(id(spec, "team"), health, at.x(), at.y(), at.z());
        ids.put(name, actor);
        names.put(actor, name);
        if (spec.has("hitbox")) {
            var box = array(spec, "hitbox", 2, 2);
            sim.setHitbox(actor, number(box.get(0), "width", 0, 64), number(box.get(1), "height", 0, 64));
        }
        if (movie != null) movie.actor(actor, spec, health);
        sim.setAttribute(actor, "attack", 10);
        sim.setAttribute(actor, "armor", 0);
        if (spec.has("attributes"))
            fields(spec.get("attributes"), "attributes").entrySet().forEach(e ->
                    sim.setAttribute(actor, e.getKey(), number(e.getValue(), e.getKey(), -1e9, 1e9)));
    }

    private UUID actor(JsonObject spec, String key) {
        String name = id(spec, key);
        var actor = ids.get(name);
        if (actor == null) throw new IllegalArgumentException("Unknown actor " + name);
        return actor;
    }

    private void cast(JsonElement entry) {
        var spec = fields(entry, "cast", "actor", "skill", "target", "level", "expect");
        var actor = actor(spec, "actor");
        var target = spec.has("target") ? actor(spec, "target") : null;
        String key = id(spec, "skill");
        var skill = pack.skills().get(key);
        if (skill == null) throw new IllegalArgumentException("Unknown skill " + key);
        if (!skill.extensions().isEmpty()) throw new IllegalArgumentException("Unsupported external action in " + key);
        int level = spec.has("level") ? integer(spec, "level", 1, skill.maxLevel()) : 1;
        var expected = spec.has("expect") ? CastResult.valueOf(id(spec, "expect")) : CastResult.ACCEPTED;
        var result = sim.engine().cast(actor, target, skill, level);
        if (movie != null && result == CastResult.ACCEPTED) movie.track(actor, skill);
        var e = event(tick, "cast", actor);
        e.addProperty("skill", key);
        if (result == CastResult.ACCEPTED) {
            int id = casts.size() + 1;
            casts.put(sim.engine().lastCast(actor).id(), id);
            e.addProperty("castId", id);
        }
        if (target != null) e.addProperty("target", names.get(target));
        e.addProperty("level", level);
        e.addProperty("result", result.name());
        check(actor, "cast." + key, expected.name(), result.name());
    }

    private void move(JsonElement entry) {
        var spec = fields(entry, "move", "actor", "to");
        var actor = actor(spec, "actor");
        var to = point(spec, "to");
        sim.move(actor, to.x(), to.y(), to.z());
        event(tick, "move", actor).add("to", spec.get("to"));
    }

    private void obstacle(JsonElement entry) {
        if (++obstacles > 64) throw new IllegalArgumentException("At most 64 obstacles");
        var spec = fields(entry, "obstacle", "min", "max");
        sim.projectileWorld().addObstacle(new Aabb(point(spec, "min"), point(spec, "max")));
        var e = event(tick, "obstacle", null);
        e.add("min", spec.get("min"));
        e.add("max", spec.get("max"));
    }

    private void verify(JsonElement entry) {
        var spec = fields(entry, "assert", "actor", "group", "objects", "state", "hits", "health", "resources",
                "minSpacing", "aim");
        var actor = actor(spec, "actor");
        int before = checks.size();
        if (spec.has("hits")) check(actor, "hits", integer(spec, "hits", 0, MAX_EVENTS), hits.getOrDefault(actor, 0));
        if (spec.has("health")) check(actor, "health", number(spec.get("health"), "health", 0, 1e9), sim.health(actor));
        if (spec.has("resources")) {
            for (var e : fields(spec.get("resources"), "resources").entrySet()) {
                if (!pack.resources().containsKey(e.getKey())) throw new IllegalArgumentException("Unknown resource " + e.getKey());
                check(actor, "resources." + e.getKey(), number(e.getValue(), e.getKey(), 0, 1e9), sim.engine().balance(actor, e.getKey()));
            }
        }
        boolean geometry = spec.has("minSpacing") || spec.has("aim");
        if (spec.has("objects") || spec.has("state") || geometry) {
            String group = id(spec, "group");
            List<ObjectSnapshot> objects = sim.engine().objects(actor, group);
            if (spec.has("objects")) check(actor, group + ".objects", integer(spec, "objects", 0, MAX_OBJECTS), objects.size());
            if (spec.has("state")) {
                var states = objects.stream().map(ObjectSnapshot::state).distinct().sorted().toList();
                check(actor, group + ".state", id(spec, "state"), states.size() == 1 ? states.getFirst() : states);
            }
            if (geometry) verifyGeometry(spec, actor, group, objects.size());
        } else if (spec.has("group")) throw new IllegalArgumentException("group needs objects, state, minSpacing or aim");
        if (before == checks.size()) throw new IllegalArgumentException("Empty assertion");
    }

    private void verifyGeometry(JsonObject spec, UUID owner, String group, int count) {
        var poses = sim.engine().movingObjects(MAX_OBJECTS).stream()
                .filter(p -> p.owner().equals(owner) && p.group().equals(group)).toList();
        // A partial set would silently ignore logical objects without a motion component.
        boolean complete = poses.size() == count;
        if (spec.has("minSpacing")) {
            double minimum = number(spec.get("minSpacing"), "minSpacing", 0, 1e9);
            String field = group + ".minSpacing";
            if (!complete || count < 2) {
                check(owner, field, minimum, complete ? "need at least two objects" : "missing pose", false);
            } else {
                double actual = minimumSpacing(poses);
                check(owner, field, minimum, actual, actual + 1e-8 >= minimum);
            }
        }
        if (spec.has("aim")) {
            var aim = fields(spec.get("aim"), "aim", "target", "maxAngle");
            UUID target = actor(aim, "target");
            double maximum = number(aim.get("maxAngle"), "maxAngle", 0, 180);
            String field = group + ".aim." + names.get(target) + ".maxAngle";
            if (!complete || count == 0) {
                check(owner, field, maximum, complete ? "empty group" : "missing pose", false);
            } else {
                double actual = maximumAngle(poses, sim.position(target));
                check(owner, field, maximum, Double.isNaN(actual) ? "undefined direction" : actual,
                        actual <= maximum + 1e-8);
            }
        }
    }

    private static double minimumSpacing(List<Pose> poses) {
        double squared = Double.POSITIVE_INFINITY;
        for (int i = 1; i < poses.size(); i++) {
            for (int j = 0; j < i; j++) {
                var delta = poses.get(i).position().subtract(poses.get(j).position());
                squared = Math.min(squared, delta.dot(delta));
            }
        }
        return Math.sqrt(squared);
    }

    private static double maximumAngle(List<Pose> poses, Vec3 target) {
        double worst = 0;
        for (var pose : poses) {
            var delta = target.subtract(pose.position());
            if (delta.length() == 0 || pose.forward().length() == 0) return Double.NaN;
            var a = pose.forward().normalize();
            var b = delta.normalize();
            // The half-angle formula stays accurate for both parallel and opposite headings.
            worst = Math.max(worst, 2 * Math.toDegrees(Math.atan2(a.subtract(b).length(), a.add(b).length())));
        }
        return worst;
    }

    private void check(UUID actor, String field, Object expected, Object actual) {
        boolean ok = expected instanceof Number a && actual instanceof Number b
                ? Math.abs(a.doubleValue() - b.doubleValue()) <= 1e-8 : expected.equals(actual);
        check(actor, field, expected, actual, ok);
    }

    private void check(UUID actor, String field, Object expected, Object actual, boolean ok) {
        checks.add(new Check(tick, names.get(actor), field, expected, actual, ok));
        failed |= !ok;
    }

    private JsonObject event(long at, String type, UUID actor) {
        var e = new JsonObject();
        e.addProperty("tick", at);
        e.addProperty("type", type);
        if (actor != null) e.addProperty("actor", names.get(actor));
        events.add(e);
        return e;
    }

    // Both streams retain engine order. At equal ticks, list object transitions before damage.
    private void collect() {
        var objects = sim.objectEvents();
        var damage = sim.hits();
        while (objectIndex < objects.size() || hitIndex < damage.size()) {
            if (objectIndex < objects.size() && (hitIndex == damage.size()
                    || objects.get(objectIndex).tick() <= damage.get(hitIndex).tick())) {
                var o = objects.get(objectIndex++);
                var e = event(o.tick(), "object", o.owner());
                e.addProperty("id", o.objectId());
                e.addProperty("castId", casts.getOrDefault(o.castId(), 0));
                e.addProperty("kind", o.kind().name());
                e.addProperty("group", o.group());
                e.addProperty("state", o.state());
                if (o.verb() != null) e.addProperty("verb", o.verb());
            } else {
                var hit = damage.get(hitIndex++);
                var r = hit.request();
                hits.merge(r.caster(), 1, Integer::sum);
                var e = event(hit.tick(), "hit", r.caster());
                e.addProperty("skill", r.skillId());
                e.addProperty("target", names.get(r.target()));
                e.addProperty("damage", hit.healthLost());
                e.addProperty("castId", casts.getOrDefault(r.castId(), 0));
                if (r.objectId() > 0) e.addProperty("objectId", r.objectId());
            }
        }
    }
}
