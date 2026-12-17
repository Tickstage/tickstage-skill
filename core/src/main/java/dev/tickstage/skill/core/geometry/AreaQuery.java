package dev.tickstage.skill.core.geometry;

import dev.tickstage.skill.core.projectile.Aim;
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

    /** Use the same sampled pose for the volume and its sight rays. No entity is required at the aim point. */
    default List<UUID> aimed(UUID caster, Aim aim, AreaShape shape, int limit, boolean sight, AreaTarget target) {
        throw new UnsupportedOperationException("Missing directed area queries");
    }

    /** Fixed point anchors have no actor at their center and use direction-independent shapes. */
    default List<UUID> atPoint(UUID caster, GroundPoint point, AreaShape shape, int limit, boolean sight, AreaTarget target) {
        throw new UnsupportedOperationException("Missing ground area queries");
    }

    /** Existing hosts have no implicit allies. A host supporting parties must also implement allied(). */
    default List<UUID> allies(UUID caster, UUID center, UUID aim, AreaShape shape, int limit, boolean sight,
                              boolean includeSelf) {
        return List.of();
    }

    /** True for a currently eligible ally, including the caster if eligible. */
    default boolean allied(UUID caster, UUID target) { return false; }

    /** Retain only the nearest eligible actors. Avoid tracing rays for candidates that cannot win. */
    final class Nearest {
        // Limit transient storage even when a world query spans thousands of entities.
        private static final int VISIBILITY_BATCH = 256;
        private record Candidate(UUID id, Vec3 point, double distanceSquared) {}
        private static final Comparator<Candidate> ORDER = Comparator
                .comparingDouble(Candidate::distanceSquared).thenComparing(Candidate::id);

        private final Vec3 origin;
        private final Vec3 direction;
        private final AreaShape shape;
        private final int limit;
        private final BiPredicate<Vec3, Vec3> visible;
        private final PriorityQueue<Candidate> best = new PriorityQueue<>(ORDER.reversed());
        private final PriorityQueue<Candidate> pending;
        private final Set<UUID> selected = new HashSet<>();

        public Nearest(Vec3 origin, Vec3 direction, AreaShape shape, int limit, BiPredicate<Vec3, Vec3> visible) {
            if (limit < 1 || limit > 64) throw new IllegalArgumentException("Expected 1..64 targets");
            this.origin = origin;
            this.direction = direction;
            this.shape = shape;
            this.limit = limit;
            this.visible = visible;
            this.pending = visible == null ? null : new PriorityQueue<>(ORDER);
        }

        public void offer(UUID id, Vec3 point) {
            if (selected.contains(id) || !shape.contains(origin, direction, point)) return;
            Vec3 delta = point.subtract(origin);
            var candidate = new Candidate(id, point, delta.dot(delta));
            if (cannotWin(candidate)) return;
            if (pending == null) {
                select(candidate);
            } else {
                pending.add(candidate);
                if (pending.size() == VISIBILITY_BATCH) checkVisibility();
            }
        }

        private boolean cannotWin(Candidate candidate) {
            return best.size() == limit && ORDER.compare(candidate, best.element()) >= 0;
        }

        private void select(Candidate candidate) {
            if (best.size() == limit) selected.remove(best.remove().id());
            best.add(candidate);
            selected.add(candidate.id());
        }

        // Process the nearest candidates first. Once the next one cannot enter the visible
        // top K, none of the remaining candidates in this batch needs a block ray trace.
        private void checkVisibility() {
            while (!pending.isEmpty()) {
                var candidate = pending.remove();
                if (cannotWin(candidate)) {
                    pending.clear();
                    break;
                }
                if (!selected.contains(candidate.id()) && visible.test(origin, candidate.point())) select(candidate);
            }
        }

        public List<UUID> result() {
            if (pending != null) checkVisibility();
            return best.stream().sorted(ORDER).map(Candidate::id).toList();
        }
    }
}
