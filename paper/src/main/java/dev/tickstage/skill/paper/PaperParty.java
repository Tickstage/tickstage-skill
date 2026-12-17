package dev.tickstage.skill.paper;

import org.bukkit.GameMode;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;

import java.util.function.Predicate;

/** Resolve membership once per area query. Never retain a team across casts or ticks. */
@FunctionalInterface
interface PaperParty {
    Predicate<Player> members(Player caster);

    default boolean available() { return true; }

    static Predicate<Player> scoreboard(Player caster) {
        var manager = caster.getServer().getScoreboardManager();
        var team = manager == null ? null : manager.getMainScoreboard().getEntityTeam(caster);
        return team == null ? ignored -> false : team::hasEntity;
    }

    static boolean eligible(LivingEntity entity) {
        if (!(entity instanceof Player player) || !player.isValid() || player.isDead() || !player.isOnline()) return false;
        var mode = player.getGameMode();
        return mode == GameMode.SURVIVAL || mode == GameMode.ADVENTURE;
    }

    /** The caller has already checked the caster. Team membership never grants cross-world access. */
    static boolean allows(LivingEntity caster, LivingEntity target, Predicate<Player> members, boolean includeSelf) {
        if (!eligible(target) || caster.getWorld() != target.getWorld()) return false;
        if (caster.getUniqueId().equals(target.getUniqueId())) return includeSelf;
        return members.test((Player) target);
    }
}
