package dev.tickstage.skill.core;

import dev.tickstage.skill.core.geometry.AreaTarget;
import dev.tickstage.skill.core.combat.DamagePipeline;
import java.util.HashSet;
import dev.tickstage.skill.core.variable.Variables;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.AbstractList;
import java.util.List;
import java.util.RandomAccess;

final class ReleasePlan extends AbstractList<Action> implements RandomAccess {
    private final List<Action> actions;
    final List<ExtensionSignature> extensions;
    final Set<String> locators;
    final Set<String> explicitAttributes, builtinAttributes, casterResources, resources;

    static final class Dependencies {
        final Map<String, ExtensionSignature> contracts = new LinkedHashMap<>();
        final Set<String> locators = new HashSet<>();
        final Set<String> explicit = new HashSet<>();
        final Set<String> implicit = new HashSet<>();
        final Set<String> casterResources = new HashSet<>();

        final Set<String> resources = new HashSet<>();

        boolean variables, mobPlayers, resolving, needsParty;

        void selection(AreaTarget target, Condition where) {
            needsParty |= !target.hostile();
            if (where == null) return;
            where.variables().forEach(key -> variable(key, false));
            explicit.addAll(where.attributes());
            resources.addAll(where.resources());
        }
        boolean owner;
        void variable(Variables.Key key, boolean objectReaction) {
            if (!objectReaction && key.scope() == Variables.Scope.OBJECT)
                throw new IllegalArgumentException("Object variable outside object context: " + key.name());
            if (key.scope() == Variables.Scope.ZONE && !resolving)
                throw new IllegalArgumentException("zone.count requires zone.onResolve.members");
            variables = true;
            owner |= key.scope() == Variables.Scope.OWNER;
        }

        void formula(Formula value, boolean objectReaction) {
            value.variables().forEach(key -> variable(key, objectReaction));
            explicit.addAll(value.attributes());
            resources.addAll(value.resources());
        }

        void damage(Action.Damage hit) {
            if (hit == null) return;
            formula(hit.amount(), false);
            implicit.addAll(DamagePipeline.builtinAttributes(hit.type()));
        }
    }
    final int shots, zones;
    final boolean variables, owner, mobPlayers;
    final Action objectAction;
    final boolean needsParty, hasMotion;

    ReleasePlan(List<Action> source, Set<String> costs) {
        actions = List.copyOf(source);
        var dependencies = Skill.inspect(actions);
        locators = Set.copyOf(dependencies.locators);
        variables = dependencies.variables;
        mobPlayers = dependencies.mobPlayers;
        owner = dependencies.owner;
        int first = 0;
        while (first < actions.size() && actions.get(first) instanceof Action.Write) first++;
        objectAction = first < actions.size() ? actions.get(first) : null;
        for (int i = first + 1; i < actions.size(); i++)
            if (actions.get(i) instanceof Action.Spawn || actions.get(i) instanceof Action.Command)
                throw new IllegalArgumentException("Only one spawn or command, before non-variable actions");
        extensions = List.copyOf(dependencies.contracts.values());
        explicitAttributes = Set.copyOf(dependencies.explicit);
        casterResources = Set.copyOf(dependencies.casterResources);
        dependencies.resources.addAll(costs);
        resources = Set.copyOf(dependencies.resources);
        dependencies.explicit.addAll(dependencies.implicit);
        builtinAttributes = dependencies.implicit.isEmpty() ? explicitAttributes : Set.copyOf(dependencies.explicit);
        int shots = 0, areas = 0;
        boolean hasMotion = false;
        for (var action : actions) {
            if (action instanceof Action.Zone) areas++;
            if (action instanceof Action.Motion) hasMotion = true;
            if (action instanceof Action.Projectile shot) {
                shots++;
                areas += shot.reservedZones();
            }
            if (action instanceof Action.Repeat repeat) {
                for (var item : repeat.effects())
                    if (item instanceof Action.Projectile shot) {
                        shots += repeat.count();
                        areas += shot.reservedZones() * repeat.count();
                    }
            }
        }
        this.shots = shots;
        this.zones = areas;
        this.needsParty = dependencies.needsParty;
        this.hasMotion = hasMotion;
    }

    @Override public Action get(int index) { return actions.get(index); }
    @Override public int size() { return actions.size(); }
}
