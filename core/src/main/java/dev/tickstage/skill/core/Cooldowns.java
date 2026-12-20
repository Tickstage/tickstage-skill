package dev.tickstage.skill.core;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

final class Cooldowns {
    private record Key(UUID caster, String skillId) {}

    private final Map<UUID, Map<String, Long>> byCaster = new HashMap<>();
    private final Map<Long, Set<Key>> expiring = new HashMap<>();

    long remaining(UUID caster, String skillId, long now) {
        var skills = byCaster.get(caster);
        return skills == null ? 0 : Math.max(0, skills.getOrDefault(skillId, now) - now);
    }

    void start(UUID caster, String skillId, long now, long duration) {
        if (duration == 0) return;
        long end = now + duration;
        byCaster.computeIfAbsent(caster, ignored -> new HashMap<>()).put(skillId, end);
        expiring.computeIfAbsent(end, ignored -> new HashSet<>()).add(new Key(caster, skillId));
    }

    void expire(long now) {
        var due = expiring.remove(now);
        if (due == null) return;
        for (Key key : due) {
            var skills = byCaster.get(key.caster());
            skills.remove(key.skillId());
            if (skills.isEmpty()) byCaster.remove(key.caster());
        }
    }

    void forget(UUID caster) {
        var skills = byCaster.remove(caster);
        if (skills == null) return;
        skills.forEach((id, end) -> {
            var bucket = expiring.get(end);
            bucket.remove(new Key(caster, id));
            if (bucket.isEmpty()) expiring.remove(end);
        });
    }

    void retire(Set<String> ids) {
        byCaster.forEach((caster, skills) -> skills.entrySet().removeIf(entry -> {
            if (!ids.contains(entry.getKey())) return false;
            var bucket = expiring.get(entry.getValue());
            bucket.remove(new Key(caster, entry.getKey()));
            if (bucket.isEmpty()) expiring.remove(entry.getValue());
            return true;
        }));
        byCaster.values().removeIf(Map::isEmpty);
    }

    void clear() {
        byCaster.clear();
        expiring.clear();
    }
}
