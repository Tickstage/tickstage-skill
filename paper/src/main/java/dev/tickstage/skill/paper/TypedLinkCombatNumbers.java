package dev.tickstage.skill.paper;

import dev.tickstage.skill.core.DamageRequest;
import dev.tickstage.skill.core.DamageResult;
import dev.tickstage.link.api.DamageNumberSpec;
import dev.tickstage.link.api.DamageNumberSpec.Style;
import dev.tickstage.link.api.LinkOverlayService;
import java.util.*;
import java.util.concurrent.ThreadLocalRandom;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;

record TypedLinkCombatNumbers(LinkOverlayService overlays) implements LinkBridge.Numbers {
    private static final java.util.regex.Pattern ICE = java.util.regex.Pattern.compile("(^|[.:_-])ice");

    static Style style(DamageRequest request) {
        if (request.critical()) return Style.CRIT;
        String id = request.type() + ":" + request.skillId();
        if (id.contains("crit") || id.contains("heavy")) return Style.CRIT;
        if (id.contains("fire") || id.contains("burn") || id.contains("solar") || id.contains("flare")) return Style.FIRE;
        if (id.contains("frost") || ICE.matcher(id).find() || id.contains("cold")) return Style.FROST;
        if (id.contains("arcane") || id.contains("void") || id.contains("magic") || id.contains("star")) return Style.ARCANE;
        return Style.PHYSICAL;
    }

    static String text(Style style, double amount) {
        if (!(amount > 0) || !Double.isFinite(amount)) return "";
        String value = java.math.BigDecimal.valueOf(amount)
                .setScale(amount < .05 ? 3 : 1, java.math.RoundingMode.HALF_UP).stripTrailingZeros().toPlainString();
        if (value.equals("0")) value = "<0.001";
        return switch (style) {
            case HEAL -> "+" + value;
            case CRIT -> value + "!";
            default -> "-" + value;
        };
    }

    @Override public void damage(LivingEntity target, DamageRequest request, DamageResult result, double absorbed) {
        if (result.outcome() == DamageResult.Outcome.CANCELLED || result.outcome() == DamageResult.Outcome.IMMUNE) return;
        // A shield-only native hit has no health-loss receipt.
        if (absorbed > 0) emit(target, Style.SHIELD, absorbed);
        if (result.healthLost() > 0) emit(target, style(request), result.healthLost());
    }

    @Override public void heal(LivingEntity target, double amount) {
        if (amount > 0) emit(target, Style.HEAL, amount);
    }

    private void emit(LivingEntity target, Style style, double amount) {
        try {
            var at = target.getLocation();
            var viewers = new ArrayList<Player>();
            for (var viewer : at.getNearbyPlayers(36)) {
                if (viewer.getLocation().distanceSquared(at) > 36 * 36 || !viewer.canSee(target)
                        || !overlays.canRenderOverlays(viewer)) continue;
                if (viewer.equals(target)) {
                    // The player's own head is behind the first-person camera.
                    var eye = viewer.getEyeLocation();
                    var front = eye.getDirection();
                    var side = front.clone().setY(0).rotateAroundY(Math.PI / 2).multiply(.85);
                    var pos = eye.add(front.multiply(3)).add(side);
                    send(pos.getX(), pos.getY(), pos.getZ(), style, amount, List.of(viewer));
                } else viewers.add(viewer);
            }
            if (viewers.isEmpty()) return;
            var rng = ThreadLocalRandom.current();
            double x = at.getX() + rng.nextDouble(-.32, .32);
            double y = at.getY() + target.getHeight() + 1.2 + rng.nextDouble(.18);
            if (style == Style.SHIELD) y += .65;
            send(x, y, at.getZ() + rng.nextDouble(-.28, .28), style, amount, viewers);
        } catch (RuntimeException | LinkageError ignored) {
            // Cosmetic delivery must never fail a committed hit.
        }
    }

    private void send(double x, double y, double z, Style style, double amount, List<Player> viewers) {
        float drift = ThreadLocalRandom.current().nextFloat(-.028f, .028f);
        var number = new DamageNumberSpec(x, y, z, text(style, amount), style, 0, 1f, 25, drift, .08f, 0f);
        overlays.spawnDamageNumber(number, viewers);
    }
}
