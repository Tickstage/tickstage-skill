package dev.tickstage.skill.core;

import dev.tickstage.skill.core.geometry.AreaTarget;
import java.util.AbstractList;
import java.util.List;
import java.util.RandomAccess;

/** Immutable release list. Compute admission requirements once, without retaining old catalog versions. */
final class ReleasePlan extends AbstractList<Action> implements RandomAccess {
    private final List<Action> actions;
    final List<ExtensionSignature> extensions;
    final int shots, zones;
    final boolean needsParty, hasMotion;

    ReleasePlan(List<Action> source) {
        actions = List.copyOf(source);
        extensions = Skill.inspect(actions);
        int shots = 0, areas = 0;
        boolean needsParty = false;
        boolean hasMotion = false;
        for (var action : actions) {
            if (action instanceof Action.Zone zone) {
                areas++;
                needsParty |= zone.spec().target() != AreaTarget.ENEMIES;
            }
            if (action instanceof Action.Area area) needsParty |= area.target() != AreaTarget.ENEMIES;
            if (action instanceof Action.Motion) hasMotion = true;
            if (action instanceof Action.Projectile) shots++;
            if (action instanceof Action.Repeat repeat) {
                for (var item : repeat.effects())
                    if (item instanceof Action.Projectile) shots += repeat.count();
            }
        }
        this.shots = shots;
        this.zones = areas;
        this.needsParty = needsParty;
        this.hasMotion = hasMotion;
    }

    @Override public Action get(int index) { return actions.get(index); }
    @Override public int size() { return actions.size(); }
}
