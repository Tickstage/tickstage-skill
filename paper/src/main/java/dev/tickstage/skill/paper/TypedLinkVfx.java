package dev.tickstage.skill.paper;

import dev.tickstage.link.api.*;
import java.util.List;
import org.bukkit.Location;
import org.bukkit.entity.Player;

record TypedLinkVfx(LinkVfxService fx, LinkCameraService camera) implements LinkVfxBridge {
    private record NativeMark(TypedLinkVfx owner, DecalHandle handle) implements Mark {
        @Override public void cancel() {
            try { handle.cancel(); }
            catch (RuntimeException | LinkageError unavailable) {
                // Handles are also bounded by the remaining lifetime on the client.
            }
        }
    }

    @Override public Mark reconcile(Mark previous, Player player, Location at, Projection p, boolean hostile,
                                    int duration, int elapsed, int anchor) {
        try {
            if (fx.canRenderSpatialFx(player)) {
                if (previous instanceof NativeMark mark && mark.owner == this && mark.handle.active()) return mark;
                if (previous != null) previous.cancel();
                var shape = switch (p.shape()) {
                    case SECTOR -> DecalSpec.Shape.SECTOR;
                    case BOX -> DecalSpec.Shape.BOX;
                    case RING -> DecalSpec.Shape.RING;
                    case CIRCLE -> DecalSpec.Shape.CIRCLE;
                };
                var spec = new DecalSpec(shape, at.getX(), at.getY(), at.getZ(), p.yaw(), p.radius(),
                        p.width(), p.depth(), p.angle(), duration, elapsed, hostile ? 0x69ff2310 : 0x660082ff,
                        hostile ? 0xbaff4a0b : 0xac00caff, hostile ? 0xffffc454 : 0xff88ffff, "", anchor);
                var handle = fx.spawnDecal(spec, List.of(player));
                return handle.active() ? new NativeMark(this, handle) : null;
            }
        } catch (RuntimeException | LinkageError unavailable) {
            // Null means this viewer must receive the vanilla outline.
        }
        if (previous != null) previous.cancel();
        return null;
    }

    @Override public boolean burst(Player player, Location at, int main, int accent, float spread, int count) {
        try {
            if (!fx.canRenderParticles(player)) return false;
            var spec = new ParticleSpec(at.getX(), at.getY() + .85, at.getZ(),
                    spread, .36f, spread, 0f, .14f, 0f, .26f, count, 19, .37f, .025f,
                    0xff000000 | accent, 0xde000000 | main, .012f, .94f, .15f, true, true, "");
            return fx.emitParticles(spec, List.of(player)) == 1;
        } catch (RuntimeException | LinkageError unavailable) {
            return false;
        }
    }

    @Override public void impact(Player player, Location at, Projection p, int main, int accent, boolean close) {
        float radius = p.radius() > 0 ? p.radius() : Math.min(p.width(), p.depth()) / 2;
        try {
            if (fx.canRenderSpatialFx(player)) {
                float half = p.angle() == 0 ? 180 : p.angle() / 2;
                var spec = new RibbonSpec(RibbonSpec.Mode.ARC_SLASH, at.getX(), at.getY() + 1.65, at.getZ(),
                        p.yaw(), List.of(), radius * .78f, -half, half, -1, .12f, 1.15f,
                        0xff000000 | main, 0xff000000 | accent, 16, 9, true, "");
                fx.spawnRibbon(spec, List.of(player));
            }
        } catch (RuntimeException | LinkageError unavailable) {
            // Camera and particles remain independent of spatial effects.
        }
        try {
            if (close && radius >= 3 && camera.canRenderCamera(player))
                camera.shake(List.of(player), .65f, 9, 7.5f);
        } catch (RuntimeException | LinkageError unavailable) {
            // Camera feedback is optional.
        }
    }
}
