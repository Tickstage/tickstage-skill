package dev.tickstage.skill.paper;

import dev.tickstage.skill.core.DamageRequest;
import dev.tickstage.skill.core.DamageResult;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.*;
import java.util.concurrent.ThreadLocalRandom;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;

/** Optional M6a extension. An older Link can still provide the skill bar. */
final class LinkCombatNumbers {
    private final Object service;
    private final Method capable, spawn;
    private final Constructor<?> spec;
    private final Map<String, Object> styles = new HashMap<>();

    static LinkCombatNumbers bind(Class<?> type, Object api) {
        try { return new LinkCombatNumbers(type, api); }
        catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) { return null; }
    }

    private LinkCombatNumbers(Class<?> type, Object api) throws ReflectiveOperationException {
        var overlays = type.getMethod("overlays");
        service = overlays.invoke(api);
        var contract = overlays.getReturnType();
        var number = type.getClassLoader().loadClass(type.getPackageName() + ".DamageNumberSpec");
        var style = type.getClassLoader().loadClass(number.getName() + "$Style");
        for (var value : style.getEnumConstants()) styles.put(((Enum<?>) value).name(), value);
        spec = number.getConstructor(double.class, double.class, double.class, String.class, style,
                int.class, float.class, int.class, float.class, float.class, float.class);
        capable = contract.getMethod("canRenderOverlays", Player.class);
        spawn = contract.getMethod("spawnDamageNumber", number, Collection.class);
    }

    private static final java.util.regex.Pattern ICE = java.util.regex.Pattern.compile("(^|[.:_-])ice");

    static String style(DamageRequest request) {
        if (request.critical()) return "CRIT";
        String id = request.type() + ":" + request.skillId();
        if (id.contains("crit") || id.contains("heavy")) return "CRIT";
        if (id.contains("fire") || id.contains("burn") || id.contains("solar") || id.contains("flare")) return "FIRE";
        if (id.contains("frost") || ICE.matcher(id).find() || id.contains("cold")) return "FROST";
        if (id.contains("arcane") || id.contains("void") || id.contains("magic") || id.contains("star")) return "ARCANE";
        return "PHYSICAL";
    }

    static String text(String style, double amount) {
        if (!(amount > 0) || !Double.isFinite(amount)) return "";
        String value = java.math.BigDecimal.valueOf(amount)
                .setScale(amount < .05 ? 3 : 1, java.math.RoundingMode.HALF_UP).stripTrailingZeros().toPlainString();
        if (value.equals("0")) value = "<0.001";
        return switch (style) {
            case "HEAL" -> "+" + value;
            case "CRIT" -> value + "!";
            default -> "-" + value;
        };
    }

    void damage(LivingEntity target, DamageRequest request, DamageResult result, double absorbed) {
        if (result.outcome() == DamageResult.Outcome.CANCELLED || result.outcome() == DamageResult.Outcome.IMMUNE) return;
        // A shield-only native hit has no health-loss receipt.
        if (absorbed > 0) emit(target, "SHIELD", absorbed);
        if (result.healthLost() > 0) emit(target, style(request), result.healthLost());
    }

    void heal(LivingEntity target, double amount) {
        if (amount > 0) emit(target, "HEAL", amount);
    }

    private void emit(LivingEntity target, String style, double amount) {
        try {
            var at = target.getLocation();
            var viewers = new ArrayList<Player>();
            for (var viewer : at.getNearbyPlayers(36)) {
                if (viewer.getLocation().distanceSquared(at) > 36 * 36 || !viewer.canSee(target)
                        || !(boolean) capable.invoke(service, viewer)) continue;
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
            if (style.equals("SHIELD")) y += .65;
            send(x, y, at.getZ() + rng.nextDouble(-.28, .28), style, amount, viewers);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
            // Cosmetic delivery must never fail a committed hit.
        }
    }

    private void send(double x, double y, double z, String style, double amount, List<Player> viewers)
            throws ReflectiveOperationException {
        float drift = ThreadLocalRandom.current().nextFloat(-.028f, .028f);
        var number = spec.newInstance(x, y, z, text(style, amount), styles.get(style), 0, 1f, 25, drift, .08f, 0f);
        spawn.invoke(service, number, viewers);
    }
}
