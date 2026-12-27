package dev.tickstage.skill.paper;

import org.bukkit.GameMode;
import org.bukkit.entity.Enemy;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;

import java.util.function.Predicate;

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

    boolean allowed(LivingEntity caster, LivingEntity target) {
        if (!usable(target) || caster.equals(target) || caster.getWorld() != target.getWorld()
                || target.isInvulnerable()) return false;
        if (org.bukkit.Bukkit.getServer() != null) {
            var access = org.bukkit.Bukkit.getServicesManager().load(dev.tickstage.skill.paper.api.EncounterAccess.class);
            if (access != null && Boolean.FALSE.equals(access.permitsDamage(caster,target))) return false;
        }
        if (target instanceof Player player) {
            GameMode mode = player.getGameMode();
            if (mode != GameMode.SURVIVAL && mode != GameMode.ADVENTURE) return false;
            if (caster instanceof Player source)
                return player.getWorld().getPVP() && source.hasPermission(TickstageSkillPlugin.ADMIN);
            return this == PLAYERS && caster instanceof Enemy;
        }
        return target instanceof Enemy;
    }
}
