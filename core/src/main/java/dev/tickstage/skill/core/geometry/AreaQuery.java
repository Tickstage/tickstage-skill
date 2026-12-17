package dev.tickstage.skill.core.geometry;

import dev.tickstage.skill.core.projectile.Vec3;

import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiPredicate;

public interface AreaQuery {
    /** Direction is caster to aim, even if the volume and line of sight start at aim. */
    List<UUID> enemies(UUID caster, UUID center, UUID aim, AreaShape shape, int limit, boolean sight);

    /** Retain only the nearest eligible actors. Avoid tracing rays for candidates that cannot win. */
    final class Nearest {
        private record Candidate(UUID id, double distanceSquared) {}
        private static final Comparator<Candidate> ORDER = Comparator
                .comparingDouble(Candidate::distanceSquared).thenComparing(Candidate::id);

        private final Vec3 origin;
        private final Vec3 direction;
        private final AreaShape shape;
        private final int limit;
        private final BiPredicate<Vec3, Vec3> visible;
        private final PriorityQueue<Candidate> best = new PriorityQueue<>(ORDER.reversed());
        private final Set<UUID> selected = new HashSet<>();

        public Nearest(Vec3 origin, Vec3 direction, AreaShape shape, int limit, BiPredicate<Vec3, Vec3> visible) {
            if (limit < 1 || limit > 64) throw new IllegalArgumentException("Expected 1..64 targets");
            this.origin = origin;
            this.direction = direction;
            this.shape = shape;
            this.limit = limit;
            this.visible = visible;
        }

        public void offer(UUID id, Vec3 point) {
            if (selected.contains(id) || !shape.contains(origin, direction, point)) return;
            Vec3 delta = point.subtract(origin);
            var candidate = new Candidate(id, delta.dot(delta));
            if (best.size() == limit && ORDER.compare(candidate, best.element()) >= 0) return;
            if (visible != null && !visible.test(origin, point)) return;
            if (best.size() == limit) selected.remove(best.remove().id());
            best.add(candidate);
            selected.add(id);
        }

        public List<UUID> result() {
            return best.stream().sorted(ORDER).map(Candidate::id).toList();
        }
    }
}
