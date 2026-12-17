package dev.tickstage.skill.compiler;

import dev.tickstage.skill.core.Action;
import org.yaml.snakeyaml.nodes.Tag;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/** Lowers absolute timeline offsets to the release sequence's relative delays. */
final class TimelineCompiler {
    private TimelineCompiler() {}

    private record Event(int tick, List<Action> effects) {}

    static Map<String, Integer> marks(YamlValue value) {
        if (value == null || Tag.NULL.equals(value.node().getTag())) return Map.of();
        var marks = new LinkedHashMap<String, Integer>();
        value.fields(SkillCompiler::identifier).values().forEach((name, duration) ->
                marks.put(name, SkillCompiler.ticks(duration, 0)));
        return Map.copyOf(marks);
    }

    static List<Action> compile(YamlValue sequence, Map<String, Integer> marks,
                                Function<YamlValue, List<Action>> effects) {
        var events = new ArrayList<Event>();
        for (var entry : sequence.sequence(64)) {
            var fields = entry.fields("at", "effects");
            int tick = resolve(fields.require("at"), marks);
            var body = fields.require("effects");
            var actions = List.copyOf(effects.apply(body));
            if (actions.isEmpty()) throw body.error("expected non-empty effects");
            for (Action action : actions) {
                if (action instanceof Action.Delay || action instanceof Action.Repeat || action instanceof Action.Chain)
                    throw body.error("delay, repeat and chain are not allowed in timeline events");
            }
            events.add(new Event(tick, actions));
        }

        // List.sort preserves declaration order for events at the same tick.
        events.sort(Comparator.comparingInt(Event::tick));
        var result = new ArrayList<Action>();
        int previous = 0;
        for (var event : events) {
            if (event.tick > previous) result.add(new Action.Delay(event.tick - previous));
            result.addAll(event.effects);
            previous = event.tick;
        }
        return List.copyOf(result);
    }

    private static int resolve(YamlValue at, Map<String, Integer> marks) {
        if (Character.isDigit(at.string().charAt(0))) return SkillCompiler.ticks(at, 0);
        String name = SkillCompiler.identifier(at);
        Integer tick = marks.get(name);
        if (tick == null) throw at.error("unknown timeline mark: " + name);
        return tick;
    }
}
