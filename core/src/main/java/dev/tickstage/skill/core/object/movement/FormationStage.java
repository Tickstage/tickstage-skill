package dev.tickstage.skill.core.object.movement;

import java.util.Objects;

public record FormationStage(int tick, FormationSpec formation) {
    public FormationStage {
        if (tick < 1 || tick > 72000) throw new IllegalArgumentException("Expected stage tick in [1,72000]");
        Objects.requireNonNull(formation, "A stage requires a formation");
    }
}
