package dev.tickstage.skill.core;

public record SkillContext(String material, String weapon, String boss, String phase, int slot, String summon) {
    public SkillContext {
        if (slot < 0 || slot >= 12 || material.isEmpty() && weapon.isEmpty() && boss.isEmpty()
                || !phase.isEmpty() && boss.isEmpty() || !summon.isEmpty() && boss.isEmpty())
            throw new IllegalArgumentException("Invalid skill context");
        for (String key : java.util.List.of(weapon, boss, phase, summon)) if (!key.isEmpty()) Skill.checkId(key);
        if (!material.matches("[A-Z0-9_]*")) throw new IllegalArgumentException("Invalid material");
    }

    public boolean matches(String type, String key, String encounterPhase) {
        return (material.isEmpty() || material.equals(type)) && (weapon.isEmpty() || weapon.equals(key))
                && (boss.isEmpty() || !encounterPhase.isEmpty() && (phase.isEmpty() || phase.equals(encounterPhase)));
    }
}
