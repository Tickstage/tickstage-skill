package dev.tickstage.skill.paper;

import dev.tickstage.skill.compiler.BindingCompiler.Operation;
import dev.tickstage.skill.core.Skill;
import dev.tickstage.skill.core.SkillEngine;
import dev.tickstage.skill.core.control.Control;
import java.util.*;
import java.util.function.Predicate;
import java.util.stream.Collectors;

final class SkillLoadout {
    static final String KEYS = "RZXCVBGHYUJK";
    private static final int[] COLORS = {0xff69dfff, 0xffffb44f, 0xffac8aff, 0xff67efad, 0xffff7791};

    // A configured hotbar follows the item in hand. Unbound catalogs use public /cast skills.
    static List<Skill> select(SkillCatalog catalog, String material, Predicate<Skill> unlocked) {
        var bindings = catalog.bindings();
        var ids = bindings.values().stream().anyMatch(b -> b.operation() == Operation.SKILL)
                ? bindings.entries().entrySet().stream()
                    .filter(e -> e.getKey().material().equals(material) && e.getValue().operation() == Operation.SKILL)
                    .sorted(Comparator.comparing(e -> e.getKey().trigger()))
                    .map(e -> e.getValue().skill()).distinct()
                : catalog.skills().keySet().stream().sorted();
        return ids.map(catalog.skills()::get).filter(Objects::nonNull).filter(unlocked).limit(KEYS.length()).toList();
    }

    static List<Skill> contextual(java.util.Collection<Skill> skills, Predicate<Skill> allowed) {
        var slots = new TreeMap<Integer,Skill>();
        for (var skill : skills) {
            var ctx = skill.preparation().context();
            if (ctx == null || !allowed.test(skill)) continue;
            slots.merge(ctx.slot(), skill, (a,b) -> {
                boolean baseA = a.preparation().context().phase().isEmpty();
                boolean baseB = b.preparation().context().phase().isEmpty();
                if (baseA != baseB) return baseA ? b : a;
                return a.id().compareTo(b.id()) <= 0 ? a : b;
            });
        }
        return List.copyOf(slots.values());
    }

    // Compare deadlines rather than ticking counters. The client animates between snapshots.
    record Slot(String id, String label, int total, long readyAt, String hint, boolean available, boolean charge, int progress, int window) {
        Slot(String id, String label, int total, long readyAt, String hint, boolean available, boolean charge) {
            this(id,label,total,readyAt,hint,available,charge,-1,40);
        }
        int remaining(long now) { return (int) Math.clamp(readyAt - now, 0L, total); }
        int color(int index) { return COLORS[index % COLORS.length]; }
    }

    static Slot describe(SkillEngine engine, UUID player, Skill skill) {
        long remaining = engine.cooldownRemaining(player, skill.id());
        boolean available = remaining == 0 && engine.activeSkillId(player) == null
                && engine.recoveryRemaining(player) == 0 && !engine.controlled(player, Control.STUN)
                && !engine.controlled(player, Control.SILENCE);
        String hint = skill.cost().isEmpty() ? (available ? "Ready" : "—") : skill.cost().entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .map(e -> java.math.BigDecimal.valueOf(e.getValue()).stripTrailingZeros().toPlainString()
                        + " " + e.getKey()).collect(Collectors.joining(" + "));
        try {
            for (var cost : skill.cost().entrySet())
                if (!(engine.balance(player, cost.getKey()) >= cost.getValue())) available = false;
        } catch (RuntimeException | LinkageError unavailable) { available = false; }
        var charge = skill.charge();
        long held = charge != null && engine.preparing(player, skill.id()) ? engine.chargeTicks(player) : -1;
        int progress = held < 0 ? -1 : (int)Math.min(64, held * 64 / charge.maxTicks());
        if (progress >= 0) hint = (held * 100 / charge.maxTicks()) + "%";
        return new Slot(skill.id(), text(skill.name()), skill.cooldownTicks(),
                remaining == 0 ? 0 : engine.currentTick() + remaining, text(hint), available, charge != null,
                progress, charge == null ? 40 : Math.min(1200, 40 + charge.maxTicks() + skill.windupTicks()));
    }

    static String text(String value) {
        int bytes = 0;
        for (int i = 0; i < value.length();) {
            int cp = value.codePointAt(i);
            bytes += cp < 128 ? 1 : cp < 2048 ? 2 : cp < 65536 ? 3 : 4;
            if (bytes > 128) return value.substring(0, i);
            i += Character.charCount(cp);
        }
        return value;
    }
}
