package dev.tickstage.skill.core;

/** One clip on a single model instance. Frame numbers include the clip's start delay. */
public interface CombatAnimation extends AutoCloseable {
    int releaseTick();
    int hitTick();
    int endTick();
    boolean start();
    boolean active();
    @Override void close();
}
