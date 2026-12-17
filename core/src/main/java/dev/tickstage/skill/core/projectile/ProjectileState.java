package dev.tickstage.skill.core.projectile;

import java.util.UUID;

public record ProjectileState(long id, UUID owner, UUID target, Vec3 position, Vec3 direction,
                              int ageTicks, double distance) {}
