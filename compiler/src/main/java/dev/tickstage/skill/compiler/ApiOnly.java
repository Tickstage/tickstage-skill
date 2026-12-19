package dev.tickstage.skill.compiler;

import dev.tickstage.skill.core.Action;
import dev.tickstage.skill.core.Skill;
import dev.tickstage.skill.core.combo.Combo;
import dev.tickstage.skill.core.passive.Passive;
import java.util.Collection;
import java.util.HashSet;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/** Shared validation before publishing a server catalog or an offline pack. */
public final class ApiOnly {
    private ApiOnly() {}

    public static Set<String> parse(String source, String yaml) {
        var field = AttributeSources.section(AttributeSources.root(source, yaml), "api-only-skills");
        if (field == null) return Set.of();
        if (field.node() instanceof org.yaml.snakeyaml.nodes.SequenceNode seq && seq.getValue().isEmpty()) return Set.of();
        var ids = new HashSet<String>();
        for (var entry : field.sequence(Integer.MAX_VALUE)) ids.add(SkillCompiler.identifier(entry));
        return Set.copyOf(ids);
    }

    public static void validate(Set<String> exclusive, Map<String, Skill> skills, Collection<Combo> combos,
                                Collection<Passive> passives, Collection<BindingCompiler.Binding> bindings) {
        validate(exclusive, skills, combos, passives, bindings, new StateDomains());
    }

    public static void validate(Set<String> exclusive, Map<String, Skill> skills, Collection<Combo> combos,
                                Collection<Passive> passives, Collection<BindingCompiler.Binding> bindings,
                                StateDomains history) {
        if (exclusive.isEmpty()) return;
        for (String id : exclusive)
            if (!skills.containsKey(id)) throw new IllegalArgumentException("api-only-skills: unknown skill " + id);
        for (var combo : combos) for (var step : combo.steps())
            check(exclusive, step.skillId(), "combo " + combo.id());
        for (var passive : passives) check(exclusive, passive.skillId(), "passive " + passive.id());
        for (var binding : bindings) if (binding.operation() == BindingCompiler.Operation.SKILL)
            check(exclusive, binding.skill(), "binding");
        history.validateAndRemember(skills.values(), exclusive);
    }

    /** Live objects and owner frames can outlast any number of reloads. Track only their keys,
     * never old catalogs. A failed validation cannot reserve a key for a later generation. */
    public static final class StateDomains {
        private record Key(String type, String id) {}
        private final Map<Key, Boolean> known = new HashMap<>();

        private synchronized void validateAndRemember(Collection<Skill> skills, Set<String> exclusive) {
            var pending = new HashMap<Key, Boolean>();
            for (var skill : skills) {
                boolean api = exclusive.contains(skill.id());
                if (skill.usesOwnerVariables()) {
                    int colon = skill.id().indexOf(':');
                    String namespace = colon < 0 ? "" : skill.id().substring(0, colon);
                    claim(pending, new Key("owner namespace", namespace), api, skill.id());
                }
                for (var action : skill.release()) {
                    if (action instanceof Action.Zone zone && zone.spec().key() != null)
                        claim(pending, new Key("zone key", zone.spec().key()), api, skill.id());
                    if (action instanceof Action.EndZone end)
                        claim(pending, new Key("zone key", end.key()), api, skill.id());
                    if (action instanceof Action.Spawn spawn)
                        claim(pending, new Key("object group", spawn.spec().group()), api, skill.id());
                    if (action instanceof Action.Command command)
                        claim(pending, new Key("object group", command.group()), api, skill.id());
                }
            }
            known.putAll(pending);
        }

        private void claim(Map<Key, Boolean> pending, Key key, boolean api, String skill) {
            if (known.getOrDefault(key, api) != api || pending.getOrDefault(key, api) != api)
                throw new IllegalArgumentException("api-only-skills: " + skill + " cannot share "
                        + key.type() + " '" + key.id() + "' across API and player skills");
            pending.put(key, api);
        }
    }

    private static void check(Set<String> exclusive, String id, String source) {
        if (exclusive.contains(id)) throw new IllegalArgumentException(source + " references api-only-skills: " + id);
    }
}
