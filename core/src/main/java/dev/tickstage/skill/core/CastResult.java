package dev.tickstage.skill.core;

/** Acceptance does not guarantee release, a hit or committed damage. */
public enum CastResult { ACCEPTED, BUSY, COOLDOWN, INSUFFICIENT_RESOURCE, RESOURCE_ERROR, COMBAT_UNAVAILABLE, INVALID_CASTER, INVALID_TARGET, CLOSED }
