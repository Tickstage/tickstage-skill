package dev.tickstage.skill.embedded.fx.bukkit;

import org.bukkit.Location;
import org.bukkit.entity.Entity;
import dev.tickstage.skill.embedded.fx.runtime.Anchor;
import dev.tickstage.skill.embedded.fx.runtime.AnchorPose;

final class EntityAnchor implements Anchor {
    private final Entity entity;
    private final String key;

    EntityAnchor(Entity entity) {
        this.entity = entity;
        this.key = entity.getUniqueId().toString();
    }

    static AnchorPose poseOf(Location l) {
        return new AnchorPose(l.getWorld().getName(), l.getX(), l.getY(), l.getZ(), l.getYaw());
    }

    @Override
    public AnchorPose pose() {
        if (!entity.isValid() || entity.isDead()) {
            return null;
        }
        return poseOf(entity.getLocation());
    }

    @Override
    public boolean moves() {
        return true;
    }

    @Override
    public String key() {
        return key;
    }
}
