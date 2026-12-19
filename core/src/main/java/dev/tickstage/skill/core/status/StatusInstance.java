package dev.tickstage.skill.core.status;

import java.util.UUID;

public record StatusInstance(UUID source, UUID target, StatusDefinition definition, int stacks, long expiresAt, long castId) {
    public StatusInstance(UUID source, UUID target, StatusDefinition definition, int stacks, long expiresAt) {
        this(source, target, definition, stacks, expiresAt, 0);
    }
}
