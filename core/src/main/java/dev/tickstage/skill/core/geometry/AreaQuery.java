package dev.tickstage.skill.core.geometry;

import dev.tickstage.skill.core.Condition;
import dev.tickstage.skill.core.projectile.Aim;
import dev.tickstage.skill.core.projectile.Vec3;

import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiPredicate;
import java.util.function.Predicate;

public interface AreaQuery {
    List<UUID> select(Search search);

    default boolean allied(UUID caster, UUID target) { return false; }

    enum Sort { NEAREST, FARTHEST, LOWEST_HEALTH }

    record Selection(Sort sort, Condition where) {
        public static final Selection DEFAULT = new Selection(Sort.NEAREST, null);
        public Selection { java.util.Objects.requireNonNull(sort); }
    }

    record Search(UUID caster, UUID center, UUID primary, Aim aim, GroundPoint point, AreaShape shape,
                  int limit, boolean sight, AreaTarget target, Sort sort, Predicate<UUID> filter) {}

    final class Nearest {
        private static final int VISIBILITY_BATCH = 256;
        private record Candidate(UUID id, Vec3 point, double rank, double distanceSquared) {}
        private final Sort sort;
        private static final Comparator<Candidate> ORDER = Comparator
                .comparingDouble(Candidate::rank).thenComparingDouble(Candidate::distanceSquared).thenComparing(Candidate::id);

        private final Vec3 origin;
        private final Vec3 direction;
        private final AreaShape shape;
        private final int limit;
        private final BiPredicate<Vec3, Vec3> visible;
        private final PriorityQueue<Candidate> best = new PriorityQueue<>(ORDER.reversed());
        private final PriorityQueue<Candidate> pending;
        private final Set<UUID> selected = new HashSet<>();

        public Nearest(Vec3 origin, Vec3 direction, AreaShape shape, int limit, BiPredicate<Vec3, Vec3> visible) {
            this(origin, direction, shape, limit, visible, Sort.NEAREST);
        }

        public Nearest(Vec3 origin, Vec3 direction, AreaShape shape, int limit, BiPredicate<Vec3, Vec3> visible, Sort sort) {
            this.sort = sort;
            if (limit < 1 || limit > 64) throw new IllegalArgumentException("Expected 1..64 targets");
            this.origin = origin;
            this.direction = direction;
            this.shape = shape;
            this.limit = limit;
            this.visible = visible;
            this.pending = visible == null ? null : new PriorityQueue<>(ORDER);
        }

        public void offer(UUID id, Vec3 point) {
            offer(id, point, 0);
        }

        public void offer(UUID id, Vec3 point, double healthFraction) {
            if (selected.contains(id) || !shape.contains(origin, direction, point)) return;
            Vec3 delta = point.subtract(origin);
            double distance = delta.dot(delta);
            double rank = switch (sort) {
                case NEAREST -> distance;
                case FARTHEST -> -distance;
                case LOWEST_HEALTH -> healthFraction;
            };
            var candidate = new Candidate(id, point, rank, distance);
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
