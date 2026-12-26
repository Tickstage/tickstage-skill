package dev.tickstage.skill.paper;

import dev.tickstage.skill.core.geometry.AreaShape;
import dev.tickstage.skill.core.projectile.Vec3;
import org.bukkit.Location;
import org.bukkit.entity.Player;

interface LinkVfxBridge {
    LinkVfxBridge NONE = new LinkVfxBridge() {};
    enum Shape { SECTOR, BOX, RING, CIRCLE }
    interface Mark { void cancel(); }

    record Projection(Shape shape, float yaw, float radius, float width, float depth, float angle) {
        static Projection of(AreaShape shape, Vec3 direction, boolean zone) {
            return switch (shape) {
                case AreaShape.Sector s -> new Projection(Shape.SECTOR, yaw(direction), (float) s.radius(),
                        0, 0, (float) s.angleDegrees());
                case AreaShape.Box b -> new Projection(Shape.BOX, 0, 0, (float) b.width(), (float) b.depth(), 0);
                case AreaShape.Sphere s -> circle(s.radius(), zone);
                case AreaShape.Cylinder c -> circle(c.radius(), zone);
                default -> null;
            };
        }

        private static Projection circle(double radius, boolean zone) {
            return new Projection(zone ? Shape.RING : Shape.CIRCLE, 0, (float) radius,
                    zone ? (float) Math.min(.42, radius * .2) : 0, 0, 360);
        }

        private static float yaw(Vec3 direction) {
            return direction == null ? 0 : (float) Math.toDegrees(Math.atan2(-direction.x(), direction.z()));
        }
    }

    default Mark reconcile(Mark previous, Player player, Location at, Projection p, boolean hostile,
                           int duration, int elapsed, int anchor) {
        if (previous != null) previous.cancel();
        return null;
    }

    default boolean burst(Player player, Location at, int main, int accent, float spread, int count) { return false; }
    default void impact(Player player, Location at, Projection p, int main, int accent, boolean close) {}
}
