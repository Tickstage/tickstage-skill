package dev.tickstage.skill.paper;

import org.bukkit.GameMode;
import org.bukkit.entity.Enemy;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;

import java.util.function.Predicate;

/** Reusable entity-index filters. Explicit player targets have a separate permission check. */
enum PaperTargets implements Predicate<Entity> {
    MONSTERS, PLAYERS;

    static PaperTargets automatic(LivingEntity caster, boolean enemyCastersTargetPlayers) {
        return enemyCastersTargetPlayers && caster instanceof Enemy ? PLAYERS : MONSTERS;
    }

    @Override
    public boolean test(Entity candidate) {
        return this == PLAYERS ? candidate instanceof Player : candidate instanceof Enemy && !(candidate instanceof Player);
    }

    static boolean usable(LivingEntity entity) {
        return entity != null && entity.isValid() && !entity.isDead() && (!(entity instanceof Player player)
                || (player.isOnline() && player.getGameMode() != GameMode.SPECTATOR));
    }

    /** All callers pass a live caster. Recheck every target at selection and damage submission. */
    static boolean allowed(LivingEntity caster, LivingEntity target) {
        if (!usable(target) || caster.equals(target) || caster.getWorld() != target.getWorld()
                || target.isInvulnerable()) return false;
        if (target instanceof Player player) {
            GameMode mode = player.getGameMode();
            return (mode == GameMode.SURVIVAL || mode == GameMode.ADVENTURE) && player.getWorld().getPVP()
                    && (!(caster instanceof Player source) || source.hasPermission(TickstageSkillPlugin.ADMIN));
        }
        return target instanceof Enemy;
    }
}
