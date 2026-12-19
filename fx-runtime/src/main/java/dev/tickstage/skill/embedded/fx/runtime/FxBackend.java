package dev.tickstage.skill.embedded.fx.runtime;

import dev.tickstage.skill.embedded.fx.format.Op;
import dev.tickstage.skill.embedded.fx.format.Playback;
import dev.tickstage.skill.embedded.fx.format.Transform;

public interface FxBackend {
    interface Handle {}

    Handle spawn(EffectInstance owner, Playback.EntitySpec spec, String model, Transform initial, AnchorPose pose, boolean followYaw);

    void setModel(Handle h, String model);

    void setTransform(Handle h, Transform target, int duration);

    void moveTo(Handle h, AnchorPose pose, boolean followYaw);

    boolean isAlive(Handle h);

    void remove(Handle h);

    void particle(AnchorPose pose, Op.Particle op, double[] world);

    void sound(AnchorPose pose, Op.Sound op, double[] world);
}
