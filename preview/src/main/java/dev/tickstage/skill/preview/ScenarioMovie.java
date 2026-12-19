package dev.tickstage.skill.preview;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import dev.tickstage.skill.core.Action;
import dev.tickstage.skill.core.Skill;
import dev.tickstage.skill.core.projectile.Vec3;
import dev.tickstage.skill.simulation.SkillSimulation;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Only allocated in HTML mode. Positions are sampled after each tick's last input. */
final class ScenarioMovie {
    private record Actor(String id, String team, double health, double width, double height) {}
    private record Group(UUID owner, String key) {}
    private record Pose(Vec3 position, double health) {}
    private record Item(long id, String state, Vec3 position, Double collision) {}
    private record Frame(int tick, List<Pose> actors, List<Item> objects) {}
    private record Data(Object report, List<Actor> actors, List<Frame> frames) {}

    private final Map<UUID, Actor> actors = new LinkedHashMap<>();
    private final Map<Group, Double> groups = new LinkedHashMap<>();
    private final List<Frame> frames = new ArrayList<>();
    private int samples;

    void actor(UUID id, JsonObject spec, double health) {
        var box = spec.getAsJsonArray("hitbox");
        actors.put(id, new Actor(spec.get("id").getAsString(), spec.get("team").getAsString(), health,
                box == null ? 0 : box.get(0).getAsDouble(), box == null ? 0 : box.get(1).getAsDouble()));
    }

    void track(UUID actor, Skill skill) {
        for (var action : skill.release()) {
            if (!(action instanceof Action.Spawn spawn)) continue;
            var spec = spawn.spec();
            // A shared group can contain several specs. Never invent a collision box if ambiguous.
            double radius = spec.motion() == null ? -1 : spec.motion().collision();
            groups.merge(new Group(actor, spec.group()), radius, (old, next) -> old.equals(next) ? old : -1d);
        }
    }

    void record(int tick, SkillSimulation sim) {
        var poses = new ArrayList<Pose>(actors.size());
        for (UUID actor : actors.keySet()) poses.add(new Pose(sim.position(actor), sim.health(actor)));
        var items = new ArrayList<Item>();
        if (sim.engine().activeObjects() > 0) {
            groups.forEach((group, radius) -> {
                for (var object : sim.engine().objects(group.owner(), group.key()))
                    items.add(new Item(object.objectId(), object.state(), object.position(), radius < 0 ? null : radius));
            });
        }
        samples += poses.size() + items.size();
        if (samples > 120_000) throw new IllegalArgumentException("Scenario HTML exceeds 120000 samples; reduce ticks");
        frames.add(new Frame(tick, poses, items));
    }

    String html(Object report) throws IOException {
        String template;
        try (var input = ScenarioMovie.class.getResourceAsStream("scenario.html")) {
            if (input == null) throw new IOException("Missing scenario.html");
            template = new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
        // Keep Gson's default HTML escaping, even inside a non-executable script element.
        String json = new Gson().toJson(new Data(report, List.copyOf(actors.values()), frames));
        if (json.getBytes(StandardCharsets.UTF_8).length > 32 * 1024 * 1024)
            throw new IllegalArgumentException("Scenario HTML exceeds 32 MiB; reduce ticks");
        return template.replace("__SCENARIO_DATA__", json);
    }
}
