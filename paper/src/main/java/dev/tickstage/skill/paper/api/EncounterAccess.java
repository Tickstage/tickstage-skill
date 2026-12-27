package dev.tickstage.skill.paper.api;

import org.bukkit.entity.Player;
import org.bukkit.entity.LivingEntity;

public interface EncounterAccess {
    String phase(Player player, String boss);
    boolean canSummon(Player player, String boss, String template);
    void summon(Player player, String boss, String template);
    Boolean permitsDamage(LivingEntity source, LivingEntity target);
}
