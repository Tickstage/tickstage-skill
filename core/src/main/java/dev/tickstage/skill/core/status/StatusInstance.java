package dev.tickstage.skill.core.status;

import java.util.UUID;

/** Snapshot for a single application or refresh. Identity is its validity token. */
public record StatusInstance(UUID source, UUID target, StatusDefinition definition, int stacks, long expiresAt) {}
