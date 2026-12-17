package dev.tickstage.skill.core.zone;

import dev.tickstage.skill.core.Action;
import dev.tickstage.skill.core.Skill;
import dev.tickstage.skill.core.geometry.AreaShape;
import dev.tickstage.skill.core.geometry.AreaAnchor;
import dev.tickstage.skill.core.geometry.AreaTarget;

import java.util.List;

/** Membership is sampled at creation, every interval, and at expiration. */
public record ZoneSpec(AreaShape shape, AreaAnchor anchor, int limit, boolean sight,
                       int durationTicks, int intervalTicks, List<Action> onEnter, List<Action> onPulse,
                       List<Action> onExit, List<Action> onExpire, String key, AreaTarget target, Action.Fx fx) {
    public static final String BOUNDARY = "tickstage:boundary";

    public ZoneSpec(AreaShape shape, AreaAnchor anchor, int limit, boolean sight,
                    int durationTicks, int intervalTicks, List<Action> onEnter, List<Action> onPulse,
                    List<Action> onExit, List<Action> onExpire, String key, AreaTarget target) {
        this(shape, anchor, limit, sight, durationTicks, intervalTicks, onEnter, onPulse, onExit, onExpire,
                key, target, null);
    }

    public ZoneSpec(AreaShape shape, boolean atCaster, int limit, boolean sight,
                    int durationTicks, int intervalTicks, List<Action> onEnter, List<Action> onPulse,
                    List<Action> onExit, List<Action> onExpire, String key) {
        this(shape, atCaster, limit, sight, durationTicks, intervalTicks, onEnter, onPulse, onExit, onExpire,
                key, AreaTarget.ENEMIES);
    }

    public ZoneSpec(AreaShape shape, boolean atCaster, int limit, boolean sight,
                    int durationTicks, int intervalTicks, List<Action> onEnter, List<Action> onPulse,
                    List<Action> onExit, List<Action> onExpire) {
        this(shape, atCaster, limit, sight, durationTicks, intervalTicks, onEnter, onPulse, onExit, onExpire, null);
    }

    public ZoneSpec(AreaShape shape, boolean atCaster, int limit, boolean sight,
                    int durationTicks, int intervalTicks, List<Action> onEnter, List<Action> onPulse,
                    List<Action> onExit, List<Action> onExpire, String key, AreaTarget target) {
        this(shape, atCaster ? AreaAnchor.CASTER : AreaAnchor.TARGET, limit, sight, durationTicks, intervalTicks,
                onEnter, onPulse, onExit, onExpire, key, target);
    }

    public boolean atCaster() { return anchor == AreaAnchor.CASTER; }

    public ZoneSpec {
        java.util.Objects.requireNonNull(anchor);
        if (fx != null) {
            var expected = switch (anchor) {
                case CASTER -> Action.Fx.Anchor.CASTER;
                case TARGET -> Action.Fx.Anchor.TARGET;
                case POINT -> Action.Fx.Anchor.POINT;
            };
            if (fx.at() != expected) throw new IllegalArgumentException("Zone FX must use its zone anchor");
            if (fx.id().equals("lightning_arc") || fx.id().equals("tickstage:guard_ring"))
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
        if (onEnter.isEmpty() && onPulse.isEmpty() && onExit.isEmpty() && onExpire.isEmpty())
            throw new IllegalArgumentException("Expected at least one zone effect");
    }

    private static List<Action> effects(List<Action> actions) {
        return actions.isEmpty() ? List.of() : Action.immediate(actions, false);
    }
}
