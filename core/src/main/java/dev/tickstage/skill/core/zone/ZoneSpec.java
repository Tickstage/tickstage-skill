package dev.tickstage.skill.core.zone;

import dev.tickstage.skill.core.Action;
import dev.tickstage.skill.core.Skill;
import dev.tickstage.skill.core.geometry.AreaShape;
import dev.tickstage.skill.core.geometry.AreaAnchor;
import dev.tickstage.skill.core.geometry.AreaTarget;
import dev.tickstage.skill.core.geometry.AreaQuery.Selection;

import java.util.List;

public record ZoneSpec(AreaShape shape, AreaAnchor anchor, int limit, boolean sight,
                       int durationTicks, int intervalTicks, List<Action> onEnter, List<Action> onPulse,
                       List<Action> onExit, List<Action> onExpire, String key, AreaTarget target, Action.Fx fx, Resolution onResolve,
                       Selection selection) {

    public record Resolution(int min, List<Action> members, Action.Area otherwise) {
        public Resolution {
            if (min < 1 || min > 64) throw new IllegalArgumentException("Expected 1..64 members");
            members = Action.immediate(members, false);
        }
    }

    public boolean atCaster() { return anchor == AreaAnchor.CASTER; }

    public ZoneSpec {
        java.util.Objects.requireNonNull(anchor);
        java.util.Objects.requireNonNull(selection);
        if (fx != null) {
            var expected = switch (anchor) {
                case CASTER -> Action.Fx.Anchor.CASTER;
                case TARGET -> Action.Fx.Anchor.TARGET;
                case POINT -> Action.Fx.Anchor.POINT;
            };
            if (fx.at() != expected) throw new IllegalArgumentException("Zone FX must use its zone anchor");
            if (Action.Fx.instant(fx.id()))
                throw new IllegalArgumentException("Use tickstage:boundary or a Studio effect for zone FX");
        }
        if (key != null) Skill.checkId(key);
        if (!(shape instanceof AreaShape.Sphere || shape instanceof AreaShape.Cylinder || shape instanceof AreaShape.Box))
            throw new IllegalArgumentException("Zones require a sphere, cylinder or axis-aligned box");
        if (limit < 1 || limit > 64) throw new IllegalArgumentException("Expected 1..64 targets");
        if (durationTicks < 1 || durationTicks > 72000 || intervalTicks < 1 || intervalTicks > 72000)
            throw new IllegalArgumentException("Expected duration and interval in 1..72000 ticks");
        onEnter = effects(onEnter);
        onPulse = effects(onPulse);
        onExit = effects(onExit);
        onExpire = effects(onExpire);
        target.validate(onEnter);
        target.validate(onPulse);
        target.validate(onExit);
        target.validate(onExpire);
        if (onResolve != null) {
            if (onResolve.min() > limit) throw new IllegalArgumentException("Resolution minimum exceeds zone limit");
            target.validate(onResolve.members());
            var fallback = onResolve.otherwise();
            if (fallback != null && (fallback.target() != target || fallback.anchor() != anchor
                    || !(fallback.shape() instanceof AreaShape.Sphere || fallback.shape() instanceof AreaShape.Cylinder
                    || fallback.shape() instanceof AreaShape.Box)))
                throw new IllegalArgumentException("Resolution otherwise must use zone anchor and target with a non-directional shape");
        }
        if (onResolve == null && onEnter.isEmpty() && onPulse.isEmpty() && onExit.isEmpty() && onExpire.isEmpty())
            throw new IllegalArgumentException("Expected at least one zone effect");
    }

    private static List<Action> effects(List<Action> actions) {
        return actions.isEmpty() ? List.of() : Action.immediate(actions, false);
    }
}
