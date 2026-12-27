package dev.tickstage.skill.core;

import dev.tickstage.skill.core.geometry.AreaAnchor;
import dev.tickstage.skill.core.control.Control;
import dev.tickstage.skill.core.combat.Modifier;
import dev.tickstage.skill.core.status.StatusDefinition;
import dev.tickstage.skill.core.resource.ResourcePort;
import dev.tickstage.skill.core.geometry.AreaShape;
import dev.tickstage.skill.core.geometry.AreaQuery;
import dev.tickstage.skill.core.geometry.AreaTarget;
import dev.tickstage.skill.core.geometry.GroundPoint;
import dev.tickstage.skill.core.resource.ResourcePool;
import dev.tickstage.skill.core.resource.ResourceDefinition;
import dev.tickstage.skill.core.projectile.Aim;
import dev.tickstage.skill.core.projectile.Vec3;
import dev.tickstage.skill.core.projectile.ProjectileWorld;
import dev.tickstage.skill.core.projectile.Collision;
import dev.tickstage.skill.core.projectile.ProjectileSpec;
import dev.tickstage.skill.core.motion.MotionSpec;
import dev.tickstage.skill.core.motion.MotionWorld;
import dev.tickstage.skill.core.object.ObjectSpec;
import dev.tickstage.skill.core.zone.ZoneSpec;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static dev.tickstage.skill.core.CastResult.*;
import static org.junit.jupiter.api.Assertions.*;

class SkillEngineTest {
    private static final UUID A = new UUID(0, 1), B = new UUID(0, 2), C = new UUID(0, 3), D = new UUID(0, 4);
    private static final Action.Fx FLASH = new Action.Fx("flash");
    private static final Action.Damage HIT = new Action.Damage(Formula.compile("3"), "magic");
    private final World world = new World();
    private final SkillEngine engine = new SkillEngine(world);

    private Skill skill(int windup, int cooldown, Action... actions) {
        return new Skill("spark", "Spark", 5, new Skill.Preparation(windup, true, null, null), cooldown,
            List.of(actions), java.util.Map.of(), Skill.Target.ENEMY, 0, 1);
    }

    @Test void simultaneousWarningsCloseIndependentlyBeforeImpactAndOnRetirement() {
        var live = new HashSet<UUID>();
        var closed = new ArrayList<UUID>();
        var host = new World() {
            @Override public AreaVisual warning(UUID caster, GroundPoint point, Aim aim, AreaShape shape, int ticks) {
                assertEquals(6, ticks);
                assertTrue(live.add(caster));
                return new AreaVisual() {
                    public void refresh() { assertTrue(live.contains(caster)); }
                    public void close() { assertTrue(live.remove(caster)); closed.add(caster); }
                };
            }

            @Override public void areaImpact(UUID caster, UUID center, UUID target, GroundPoint point, Aim aim, Action.Area area) {
                assertFalse(live.contains(caster));
                throw new IllegalStateException("Optional renderer unavailable");
            }
        };
        host.canAim = true;
        var shape = new AreaShape.Sector(6, 4, 90);
        var area = new Action.Area(shape, AreaAnchor.CASTER, 8, false, List.of(HIT),
                AreaTarget.MOB_PLAYERS, AreaQuery.Selection.DEFAULT);
        var windup = new Skill("arc", "Arc", 6, new Skill.Preparation(6, true, null, null), 0,
                List.of(area), Map.of(), Skill.Target.AIM, 0, 1);
        var timeline = new Skill("delay", "Delay", 6, new Skill.Preparation(0, true, null, null), 0,
                List.of(new Action.Telegraph(shape, AreaAnchor.CASTER), new Action.Delay(6), area),
                Map.of(), Skill.Target.AIM, 0, 1);
        try (var control = new SkillEngine(host)) {
            assertEquals(ACCEPTED, control.cast(A, null, windup));
            assertEquals(ACCEPTED, control.cast(C, null, timeline));
            assertEquals(Set.of(A, C), live);
            control.tick();
            assertTrue(control.interrupt(A));
            assertEquals(Set.of(C), live);
            for (int i = 1; i < 6; i++) control.tick();
            assertEquals(1, host.hits.size());
            assertEquals(List.of(A, C), closed);
            assertEquals(ACCEPTED, control.cast(C, null, timeline));
            assertEquals(ACCEPTED, control.cast(A, null, windup));
            control.retireSkills(Set.of("delay"));
            assertEquals(Set.of(A), live);
        }
        assertEquals(List.of(A, C, C, A), closed);
        assertTrue(live.isEmpty());
    }

    @Test void timelineFollowsAdmissionAndInterruptWithoutRepeatingDamage() {
        var started=new ArrayList<Long>();
        var timelineStops=new ArrayList<Long>();
        var host=new World() {
            @Override public Runnable startTimeline(String id,CastHandle handle,UUID target) {
                assertEquals("strike",id);
                started.add(handle.id());
                return ()->timelineStops.add(handle.id());
            }
        };
        var skill=new Skill("spark","Spark",5,new Skill.Preparation(3,true,null,null,null,"strike"),
                30,List.of(HIT),Map.of(),Skill.Target.ENEMY,0,1);
        try (var control=new SkillEngine(host)) {
            assertEquals(ACCEPTED,control.cast(A,B,skill));
            assertTrue(control.interrupt(A));
            assertFalse(control.interrupt(A));
            for (int i=0;i<4;i++) control.tick();
            assertTrue(host.hits.isEmpty());
            assertEquals(started,timelineStops);
            assertEquals(ACCEPTED,control.cast(A,B,skill));
            for (int i=0;i<4;i++) control.tick();
            assertEquals(COOLDOWN,control.cast(A,B,skill));
            assertEquals(2,started.size());
            assertEquals(1,timelineStops.size());
            assertEquals(1,host.hits.size());
        }
    }

    @Test void markerWarningLastsUntilHitAndClosesBeforeDamage() {
        var closed = new ArrayList<Integer>();
        var host = new World() {
            int tick;
            @Override public CombatAnimation combatAnimation(UUID caster, String clip) {
                return new CombatAnimation() {
                    public int releaseTick() { return 3; }
                    public int hitTick() { return 6; }
                    public int endTick() { return 9; }
                    public boolean start() { return true; }
                    public boolean active() { return true; }
                    public void close() {}
                };
            }
            @Override public AreaVisual warning(UUID caster, GroundPoint point, Aim aim, AreaShape shape, int ticks) {
                assertEquals(6, ticks);
                return new AreaVisual() {
                    public void refresh() {}
                    public void close() { closed.add(tick); }
                };
            }
            @Override public void areaImpact(UUID caster, UUID center, UUID target, GroundPoint point, Aim aim, Action.Area area) {
                assertEquals(List.of(6), closed);
            }
        };
        host.canAim = true;
        var area = new Action.Area(new AreaShape.Sector(6, 4, 90), AreaAnchor.CASTER, 8, false, List.of(HIT),
                AreaTarget.MOB_PLAYERS, AreaQuery.Selection.DEFAULT);
        var skill = new Skill("arc", "Arc", 6, new Skill.Preparation(0, true, null, null, "strike"), 0,
                List.of(area), Map.of(), Skill.Target.AIM, 0, 1);
        try (var control = new SkillEngine(host)) {
            assertEquals(ACCEPTED, control.cast(A, null, skill));
            for (host.tick = 1; host.tick <= 9; host.tick++) control.tick();
            assertEquals(1, host.hits.size());
            assertEquals(List.of(6), closed);
        }
    }

    @Test void projectileUsesOnlyReachableNearbyModelSockets() {
        var base = new Vec3(0,0,0);
        var socket = new Vec3(0,1,0);
        for (String name : List.of("heart","missing","blocked","remote")) {
            var starts = new ArrayList<Vec3>();
            World host = new World() {
                public Optional<Vec3> locator(UUID actor, String key) {
                    assertEquals(A,actor);
                    assertEquals(name,key);
                    return switch (key) {
                        case "missing" -> Optional.empty();
                        case "remote" -> Optional.of(new Vec3(0,50,0));
                        default -> Optional.of(socket);
                    };
                }
                @Override public ProjectileWorld projectileWorld() {
                    return new ProjectileWorld() {
                        public boolean active(UUID actor) { return true; }
                        public Optional<Vec3> position(UUID actor) {
                            return Optional.of(actor.equals(A) ? base : new Vec3(5,0,0));
                        }
                        public boolean obstructed(UUID owner, Vec3 from, Vec3 to, double r) {
                            return name.equals("blocked") && to.equals(socket);
                        }
                        public Optional<Collision> trace(UUID actor, Vec3 from, Vec3 to, double r, Set<UUID> skip) {
                            return Optional.empty();
                        }
                        public void trail(UUID owner, Vec3 from, Vec3 to) { starts.add(from); }
                    };
                }
            };
            try (var control = new SkillEngine(host)) {
                var shot = new Action.Projectile(new ProjectileSpec(10, 16, 40, 0, 0, 0), List.of(HIT), 0, 0, false, name, null, null, 0, false);
                if (name.equals("missing")) {
                    assertEquals(MODEL_UNAVAILABLE, control.cast(A, B, skill(0, 0, shot)));
                    assertEquals(0, control.activeProjectiles());
                    continue;
                }
                assertEquals(ACCEPTED, control.cast(A, B, skill(0, 0, shot)));
                control.tick();
                assertEquals(name.equals("heart") ? socket : base, starts.getFirst());
            }
        }
    }

    @Test void revokedAccessStopsWindupAndManualOrAutomaticChargeWithoutSpending() {
        var pools = new ResourcePool(Map.of("mana", new ResourceDefinition(20, 20, 0)));
        try (var guarded = new SkillEngine(world, pools)) {
            var allowed = new java.util.concurrent.atomic.AtomicBoolean();
            var charged = new Skill("bolt", "Bolt", 5, new Skill.Preparation(1, true, new Charge(0, 1, 2), null), 10,
                List.of(HIT), Map.of("mana", 10d), Skill.Target.ENEMY, 1, 1);
            assertEquals(NOT_AUTHORIZED, guarded.castChecked(A, B, charged, 1, allowed::get));
            assertEquals(NOT_AUTHORIZED, guarded.castChecked(A, B, charged, 1, () -> { throw new IllegalStateException(); }));
            for (int stage = 0; stage < 3; stage++) {
                allowed.set(true);
                assertEquals(ACCEPTED, guarded.castChecked(A, B, charged, 1, allowed::get));
                if (stage > 0) guarded.tick();
                allowed.set(false);
                if (stage == 1) assertEquals(NOT_AUTHORIZED, guarded.release(A));
                else guarded.tick();
                assertEquals(20, guarded.balance(A, "mana"));
                assertEquals(0, guarded.cooldownRemaining(A, "bolt"));
                assertEquals(0, guarded.recoveryRemaining(A));
                assertEquals(0, guarded.pendingTasks());
                assertEquals(0, guarded.activeCasts());
                assertTrue(world.hits.isEmpty());
            }
        }
    }

    @Test void releasedSequenceKeepsItsOriginalAuthorization() {
        var checks = new java.util.concurrent.atomic.AtomicInteger();
        assertEquals(ACCEPTED, engine.castChecked(A, B, skill(0, 0, HIT, new Action.Delay(1), HIT), 1,
                () -> checks.incrementAndGet() == 1));
        engine.tick();
        assertEquals(1, checks.get());
        assertEquals(2, world.hits.size());
        idle();
    }

    private void idle() {
        assertEquals(0, engine.activeCasts());
        assertEquals(0, engine.pendingTasks());
    }

    @Test void resourceOutageCannotLeavePartialRewardsOrChargeAfterWindup() {
        class Account implements ResourcePort {
            boolean available;
            int calls;
            public boolean available() { return available; }
            public double amount(UUID actor, String key, long tick) { return fail(); }
            public boolean canPay(UUID actor, Map<String, Double> cost, long tick) { calls++; return true; }
            public boolean pay(UUID actor, Map<String, Double> cost, long tick) { return fail(); }
            public double add(UUID actor, String key, double delta, long tick) { return fail(); }
        }
        var account = new Account();
        try (var guarded = new SkillEngine(world, account)) {
            var reward = skill(0, 5, HIT, new Action.Resource("rage", 1, true));
            assertEquals(RESOURCE_UNAVAILABLE, guarded.cast(A, B, reward));
            assertEquals(0, guarded.cooldownRemaining(A, reward.id()));
            account.available = true;
            var paid = new Skill("paid", "Paid", 5, new Skill.Preparation(1, true, null, null), 10,
                List.of(HIT), Map.of("mana", 5d), Skill.Target.ENEMY, 0, 1);
            assertEquals(ACCEPTED, guarded.cast(A, B, paid));
            account.available = false;
            guarded.tick();
            assertEquals(1, account.calls);
            assertEquals(0, guarded.cooldownRemaining(A, "paid"));
            assertEquals(0, guarded.activeCasts());
            assertTrue(world.hits.isEmpty());
        }
    }

    @Test void validatesBothBeforeWindupAndAtRelease() {
        Skill skill = skill(1, 5, HIT);
        world.dead.add(A);
        assertEquals(INVALID_CASTER, engine.cast(A, B, skill));
        world.dead.clear();
        world.dead.add(B);
        assertEquals(INVALID_TARGET, engine.cast(A, B, skill));
        world.dead.clear();
        world.distance = 6;
        assertEquals(INVALID_TARGET, engine.cast(A, B, skill));
        idle();
        world.distance = 5;
        assertEquals(ACCEPTED, engine.cast(A, B, skill));
        assertEquals(BUSY, engine.cast(A, C, skill));
        assertEquals(0, engine.cooldownRemaining(A, "spark"));
        world.distance = 6;
        engine.tick();
        assertTrue(world.hits.isEmpty());
        assertEquals(0, engine.cooldownRemaining(A, "spark"));
        idle();
    }

    @Test void countOnlyActualReleasesEvenForMultiTickEffects() {
        var spell = skill(1, 2, HIT, new Action.Delay(2), HIT);
        assertEquals(ACCEPTED, engine.cast(A, B, spell));
        assertTrue(engine.interrupt(A));
        assertEquals(0, engine.releases());
        assertEquals(ACCEPTED, engine.cast(A, B, spell));
        assertEquals(0, engine.releases());
        engine.tick();
        assertEquals(1, engine.releases());
        engine.tick();
        engine.tick();
        assertEquals(2, world.hits.size());
        assertEquals(1, engine.releases());
    }

    @Test void unloadRetiresOnlyTheSelectedSkillProgramsAcrossActorsAndDetachedEffects() {
        var ids = Set.of("first:linked", "first:delay");
        var activeFx = new HashSet<UUID>();
        World host = new World() {
            @Override public UUID releasedFx(Action.Fx effect, UUID caster, UUID from, UUID target) {
                UUID key = UUID.randomUUID();
                activeFx.add(key);
                return key;
            }
            @Override public boolean fxActive(UUID key) { return activeFx.contains(key); }
            @Override public void stopPreparationFx(UUID key) { activeFx.remove(key); }
            @Override public ProjectileWorld projectileWorld() {
                return new ProjectileWorld() {
                    public boolean active(UUID actor) { return true; }
                    public Optional<Vec3> position(UUID actor) {
                        return Optional.of(new Vec3(actor.getLeastSignificantBits(), 0, 0));
                    }
                    public Optional<Collision> trace(UUID actor, Vec3 from, Vec3 to, double r, Set<UUID> skip) {
                        return Optional.empty();
                    }
                };
            }
            @Override public MotionWorld motionWorld() {
                return new MotionWorld() {
                    public Optional<Frame> frame(UUID actor, UUID victim, MotionSpec.Kind kind) {
                        return Optional.of(new Frame(A, new Vec3(0,0,0), new Vec3(4,0,0), .2));
                    }
                    public boolean move(UUID mover, UUID world, Vec3 delta) { return true; }
                };
            }
        };
        try (var control = new SkillEngine(host)) {
            var spell = linkedSkill("first");
            assertEquals(ACCEPTED, control.cast(A, B, spell));
            var first = control.lastCast(A);
            assertEquals(ACCEPTED, control.cast(C, D, spell));
            assertEquals(ACCEPTED, control.cast(A, C, linkedSkill("second")));
            var survivor = control.lastCast(A);
            assertEquals(3, control.activeMotions());
            assertEquals(3, control.activeStatuses());
            assertEquals(3, activeFx.size());
            var delayed = new Skill("first:delay", "Pending", 8, new Skill.Preparation(4, false, null, null), 0,
                List.of(HIT), java.util.Map.of(), Skill.Target.ENEMY, 0, 1);
            assertEquals(ACCEPTED, control.cast(A, B, delayed));
            assertEquals(ACCEPTED, control.cast(C, D, skill(3, 0, HIT)));
            assertEquals(13, control.clearSkills(ids));
            assertEquals(0, control.clearSkills(ids));
            assertEquals(1, control.pendingTasks());
            assertEquals(CastStatus.Phase.CANCELLED, control.status(control.lastCast(A)).phase());
            assertEquals(6, control.cooldownRemaining(A, "first:linked"));
            assertEquals(0, control.status(first).objects());
            assertEquals(1, control.status(survivor).objects());
            assertEquals(1, control.activeObjects());
            assertEquals(1, control.activeMotions());
            assertEquals(1, control.activeStatuses());
            assertEquals(1, control.activeProjectiles());
            assertEquals(1, control.activeZones());
            assertEquals(1, control.status(survivor).effects());
            assertEquals(1, activeFx.size());
            assertFalse(control.hasZone(A, "first:zone"));
            assertTrue(control.hasZone(A, "second:zone"));
            for (int i = 0; i < 6; i++) control.tick();
            assertEquals(1, host.hits.size());
            assertEquals(6, control.clearSkills(Set.of("second:linked")));
            assertTrue(activeFx.isEmpty());
            assertTrue(host.errors.isEmpty(), host.errors.toString());
        }
    }

    private Skill linkedSkill(String namespace) {
        var status = new StatusDefinition(namespace + ":mark", 40, 1, StatusDefinition.Refresh.RESET,
                List.of(), 0, null, null);
        return new Skill(namespace + ":linked", "Linked", 8, new Skill.Preparation(0, true, null, null), 6,
            List.of(
                new Action.Spawn(new ObjectSpec(namespace + ":group", 40, "idle", Map.of()), 1),
                new Action.Status(status, 1, false),
                new Action.Motion(new MotionSpec(MotionSpec.Kind.PULL, 1, 20, MotionSpec.Easing.LINEAR)),
                new Action.Zone(new ZoneSpec(new AreaShape.Sphere(3), AreaAnchor.TARGET, 3, false, 40, 10,
                List.of(), List.of(), List.of(), List.of(HIT),
                namespace + ":zone", AreaTarget.ENEMIES, null, null, AreaQuery.Selection.DEFAULT)),
                new Action.Projectile(new ProjectileSpec(1, 16, 40, 0, 0, 0), List.of(HIT)), FLASH), java.util.Map.of(), Skill.Target.ENEMY, 0, 1);
    }

    @Test void packRetirementDuringACallbackFailsBeforeTouchingLiveCasts() {
        assertEquals(ACCEPTED, engine.cast(C, D, skill(3, 0, HIT)));
        world.afterHit = () -> assertThrows(IllegalStateException.class, () -> engine.clearSkills(Set.of("spark")));
        assertEquals(ACCEPTED, engine.cast(A, B, skill(0, 0, HIT)));
        assertEquals(1, engine.activeCasts());
        assertEquals(1, engine.clearSkills(Set.of("spark")));
        assertEquals(0, engine.pendingTasks());
    }

    @Test void castAndOwnerCleanupRespectOtherSourcesAndLatestRefresh() {
        var mark = new StatusDefinition("mark", 20, 2, StatusDefinition.Refresh.RESET, List.of(), 0, null, null);
        var apply = new Action.Status(mark, 1, false);
        assertEquals(ACCEPTED, engine.cast(A, B, skill(0, 0, apply)));
        var old = engine.lastCast(A);
        assertEquals(ACCEPTED, engine.cast(A, B, skill(0, 5, apply)));
        assertEquals(ACCEPTED, engine.cast(C, B, skill(0, 0, apply)));
        assertFalse(engine.clearCast(old));
        assertEquals(2, engine.stacks(A, B, "mark"));
        assertEquals(1, engine.resetEncounter(A));
        assertEquals(0, engine.cooldownRemaining(A, "spark"));
        assertEquals(1, engine.stacks(C, B, "mark"));
        assertTrue(engine.clearCast(engine.lastCast(C)));
        assertEquals(0, engine.activeStatuses());
    }

    @Test void sameStatusRefreshTransfersCleanupToLatestSourceSkill() {
        var status = new StatusDefinition("shared", 20, 2, StatusDefinition.Refresh.RESET,
                List.of(), 0, null, null, Set.of(Control.ROOT));
        var apply = new Action.Status(status, 1, false);
        assertEquals(ACCEPTED, engine.cast(A, B, skill(0, 0, apply)));
        assertEquals(ACCEPTED, engine.cast(A, B, new Skill("other", "Other", 5, new Skill.Preparation(0, true, null, null), 0,
                List.of(apply), java.util.Map.of(), Skill.Target.ENEMY, 0, 1)));
        assertEquals(0, engine.clearSkills(Set.of("spark")));
        assertEquals(2, engine.stacks(A, B, "shared"));
        assertTrue(engine.controlled(B, Control.ROOT));
        assertEquals(1, engine.clearSkills(Set.of("other")));
        assertFalse(engine.controlled(B, Control.ROOT));
    }

    @Test void independentPlaybackIsStoppedOnlyForItsOwnCast() {
        var activeFx = new HashSet<UUID>();
        World host = new World() {
            @Override public UUID releasedFx(Action.Fx effect, UUID caster, UUID from, UUID target) {
                UUID key = UUID.randomUUID();
                activeFx.add(key);
                return key;
            }
            @Override public boolean fxActive(UUID key) { return activeFx.contains(key); }
            @Override public void stopPreparationFx(UUID key) { activeFx.remove(key); }
        };
        try (var control = new SkillEngine(host)) {
            var flash = skill(0, 0, new Action.Fx("flash"));
            assertEquals(ACCEPTED, control.cast(A, B, flash));
            var first = control.lastCast(A);
            assertEquals(ACCEPTED, control.cast(A, B, flash));
            var second = control.lastCast(A);
            assertEquals(2, activeFx.size());
            assertEquals(1, control.status(first).effects());
            assertNull(engine.status(first));
            assertFalse(engine.clearCast(first));
            assertTrue(control.clearCast(first));
            assertFalse(control.clearCast(first));
            assertEquals(1, control.status(second).effects());
            assertEquals(1, control.clearOwned(A));
            assertTrue(activeFx.isEmpty());
        }
    }

    @Test void handleReportsRevocationAndInterruptionWithoutReusingIdentity() {
        var spell = skill(2, 0, HIT);
        assertEquals(ACCEPTED, engine.castChecked(A, B, spell, 1, () -> engine.currentTick() == 0));
        var first = engine.lastCast(A);
        assertEquals(CastStatus.Phase.PREPARING, engine.status(first).phase());
        engine.tick(); engine.tick();
        assertEquals(CastStatus.Phase.FAILED, engine.status(first).phase());
        assertEquals(NOT_AUTHORIZED, engine.status(first).result());
        assertEquals(-1, engine.status(first).releasedAt());
        assertEquals(2, engine.status(first).endedAt());
        assertEquals(ACCEPTED, engine.cast(A, B, spell));
        var second = engine.lastCast(A);
        assertTrue(engine.interrupt(A));
        assertNotEquals(first.id(), second.id());
        assertEquals(CastStatus.Phase.INTERRUPTED, engine.status(second).phase());
        assertEquals(NOT_AUTHORIZED, engine.status(first).result());
    }

    @Test void cooldownStartsOnReleaseAndExpiresAtExactTick() {
        Skill skill = skill(2, 2, HIT);
        engine.cast(A, B, skill);
        engine.tick();
        assertTrue(world.hits.isEmpty());
        assertEquals(0, engine.cooldownRemaining(A, "spark"));
        engine.tick();
        idle();
        assertEquals(List.of(new DamageRequest(A, B, "spark", 3, "magic", engine.lastCast(A).id(), 0)), world.hits);
        assertEquals(2, engine.cooldownRemaining(A, "spark"));
        assertEquals(COOLDOWN, engine.cast(A, C, skill(0, 0, HIT)));
        assertEquals(ACCEPTED, engine.cast(C, B, skill));
        engine.tick();
        assertEquals(1, engine.cooldownRemaining(A, "spark"));
        engine.tick();
        assertEquals(0, engine.cooldownRemaining(A, "spark"));
        assertEquals(ACCEPTED, engine.cast(A, B, skill));
    }

    @Test void interruptBeforeReleaseCostsNothingAndInterruptAfterReleaseKeepsCooldown() {
        Skill skill = skill(1, 5, HIT, new Action.Delay(2), HIT);
        engine.cast(A, B, skill);
        assertTrue(engine.interrupt(A));
        assertFalse(engine.interrupt(A));
        idle();
        assertEquals(ACCEPTED, engine.cast(A, B, skill));
        engine.tick();
        assertEquals(1, engine.pendingTasks());
        assertTrue(engine.interrupt(A));
        idle();
        assertEquals(5, engine.cooldownRemaining(A, "spark"));
        engine.tick();
        engine.tick();
        assertEquals(1, world.hits.size());
    }

    @Test void forcedCancelPreservesCooldownAndForgetRemovesItEvenForUninterruptibleSkills() {
        Skill skill = new Skill("spark", "Spark", 5, new Skill.Preparation(0, false, null, null), 2,
                List.of(HIT, new Action.Delay(5), HIT), java.util.Map.of(), Skill.Target.ENEMY, 0, 1);
        engine.cast(A, B, skill);
        engine.cast(C, B, skill);
        assertFalse(engine.interrupt(A));
        engine.cancel(A);
        assertEquals(COOLDOWN, engine.cast(A, B, skill));
        engine.forget(A);
        assertEquals(ACCEPTED, engine.cast(A, B, skill(0, 4, HIT)));
        engine.forget(C);
        idle();
        engine.tick();
        engine.tick();
        assertEquals(2, engine.cooldownRemaining(A, "spark"));
        assertEquals(0, engine.cooldownRemaining(C, "spark"));
    }

    @Test void repeatAndDelayResumeAtExactTicksWithoutAnExtraInterval() {
        var repeat = new Action.Repeat(3, 2, List.of(FLASH, HIT));
        engine.cast(A, B, skill(0, 0, repeat, FLASH, new Action.Delay(1), repeat));
        assertEquals(1, world.hits.size());
        for (int i = 1; i <= 9; i++) {
            assertEquals(1, engine.pendingTasks());
            engine.tick();
        }
        assertEquals(List.of(0L, 2L, 4L, 4L, 5L, 7L, 9L), world.fxTicks);
        assertEquals(6, world.hits.size());
        idle();
    }

    @Test void chainExcludesPriorTargetsUsesPreviousOriginAndRestoresOriginalTarget() {
        var damage = new Action.Damage(Formula.compile("caster.power * 10 + target.power"), "magic");
        var chain = new Action.Chain(3, 4, 1, List.of(FLASH, damage));
        engine.cast(A, B, skill(0, 0, chain, FLASH));
        engine.tick();
        engine.tick();
        assertEquals(List.of(A, B, C, A), world.origins);
        assertEquals(List.of(B, C, D, B), world.targets);
        assertEquals(List.of(0L, 1L, 2L, 2L), world.fxTicks);
        assertEquals(List.of(Set.of(A, B), Set.of(A, B, C)), world.exclusions);
        assertEquals(List.of(B, C, D), world.hits.stream().map(DamageRequest::target).toList());
        assertTrue(world.hits.stream().allMatch(hit -> hit.caster().equals(A)));
        assertEquals(List.of(12.0, 13.0, 14.0), world.hits.stream().map(DamageRequest::amount).toList());
        idle();
    }

    @Test void deadPreviousHopStopsTheChainBeforeFindingAnotherTarget() {
        engine.cast(A, B, skill(0, 0, new Action.Chain(3, 4, 1, List.of(FLASH, HIT))));
        engine.tick();
        world.dead.add(C);
        engine.tick();
        assertEquals(List.of(B, C), world.targets);
        assertEquals(1, world.exclusions.size());
        idle();
    }

    @Test void chainStopsSearchingIfNoMoreTargets() {
        world.dead.addAll(List.of(C, D));
        engine.cast(A, B, skill(0, 0, new Action.Chain(3, 4, 1, List.of(HIT)), FLASH));
        engine.tick();
        assertEquals(List.of(1L), world.fxTicks);
        idle();
    }

    @Test void lethalHitStopsRemainingEffectsAndLaterCastsOnSameTick() {
        world.afterHit = () -> world.dead.add(B);
        engine.cast(A, B, skill(1, 0, new Action.Repeat(2, 1, List.of(HIT, FLASH)), HIT));
        engine.cast(C, B, skill(1, 5, HIT));
        engine.tick();
        assertEquals(1, world.hits.size());
        assertEquals(A, world.hits.getFirst().caster());
        assertTrue(world.fxTicks.isEmpty());
        assertEquals(0, engine.cooldownRemaining(C, "spark"));
        idle();
    }

    @Test void sameTickOrderFollowsSchedulingOrderAcrossWindupsAndContinuations() {
        engine.cast(A, B, skill(0, 0, new Action.Delay(1), FLASH, new Action.Delay(1), FLASH));
        engine.cast(C, B, skill(2, 0, FLASH));
        engine.cast(D, B, skill(1, 0, FLASH));
        engine.tick();
        engine.tick();
        assertEquals(List.of(A, D, C, A), world.origins);
        idle();
    }

    @Test void renderingFailureDoesNotSuppressDamageOrFurtherHops() {
        world.failFx = true;
        engine.cast(A, B, skill(0, 0, new Action.Chain(2, 4, 1, List.of(FLASH, HIT))));
        engine.tick();
        assertEquals(List.of("fx", "fx"), world.errors);
        assertEquals(List.of(B, C), world.hits.stream().map(DamageRequest::target).toList());
        idle();
    }

    @Test void unknownOutcomeCannotTriggerHealingFollowupsOrRetry() {
        var drain = new Action.Damage(Formula.compile("10"), "magic", 0.3, List.of(FLASH));
        assertEquals(ACCEPTED, engine.cast(A, B, skill(0, 0, drain)));
        assertEquals(1, world.hits.size());
        assertTrue(world.targets.isEmpty());
        assertTrue(world.errors.isEmpty());
        idle();
    }

    @Test void actorProfilesAreCheckedBeforeAdmissionAndPaymentIncludingManualAndAutomaticRelease() {
        var profiles = new World() {
            UUID loading;
            @Override public boolean combatAvailable(Skill skill, UUID caster, UUID target) {
                assertEquals(A, caster);
                assertEquals(B, target);
                return !caster.equals(loading) && !target.equals(loading);
            }
        };
        var pools = new ResourcePool(Map.of("mana", new ResourceDefinition(20, 20, 0)));
        var spell = new Skill("bolt", "Bolt", 5, new Skill.Preparation(1, true, null, null), 10,
                List.of(HIT), Map.of("mana", 10d), Skill.Target.ENEMY, 0, 1);
        var charged = new Skill("charge", "Charge", 5, new Skill.Preparation(1, true, new Charge(0, 1, 2), null), 10,
                List.of(HIT), Map.of("mana", 10d), Skill.Target.ENEMY, 3, 1);
        try (var guarded = new SkillEngine(profiles, pools)) {
            profiles.loading = A;
            assertEquals(COMBAT_UNAVAILABLE, guarded.cast(A, B, spell));
            profiles.loading = B;
            assertEquals(COMBAT_UNAVAILABLE, guarded.cast(A, B, spell));
            profiles.loading = null;
            assertEquals(ACCEPTED, guarded.cast(A, B, spell));
            profiles.loading = B;
            guarded.tick();
            assertEquals(0, guarded.cooldownRemaining(A, spell.id()));
            assertEquals(20, guarded.balance(A, "mana"));

            for (boolean manual : new boolean[]{true, false}) {
                profiles.loading = null;
                assertEquals(ACCEPTED, guarded.cast(A, B, charged));
                guarded.tick();
                assertEquals(0, guarded.chargeTicks(A));
                profiles.loading = manual ? A : B;
                if (manual) assertEquals(COMBAT_UNAVAILABLE, guarded.release(A));
                else guarded.tick();
                assertEquals(20, guarded.balance(A, "mana"));
                assertEquals(0, guarded.cooldownRemaining(A, charged.id()));
                assertEquals(0, guarded.recoveryRemaining(A));
                assertEquals(0, guarded.activeCasts());
                assertEquals(0, guarded.pendingTasks());
                assertTrue(profiles.hits.isEmpty());
            }
            profiles.loading = null;
            assertEquals(ACCEPTED, guarded.cast(A, B, spell));
            guarded.tick();
            assertEquals(10, guarded.balance(A, "mana"));
            assertEquals(1, profiles.hits.size());
        }
    }

    @Test void profileChecksReceiveSelfOrNullForSkillsWithoutAnExternalTarget() {
        record Check(Skill skill, UUID caster, UUID target) {}
        var checks = new ArrayList<Check>();
        var profiles = new World() {
            @Override public boolean combatAvailable(Skill skill, UUID caster, UUID target) {
                checks.add(new Check(skill, caster, target));
                return false;
            }
            @Override public boolean canReachGround(UUID caster, GroundPoint point, double range) { return true; }
        };
        profiles.canAim = true;
        var preparation = new Skill.Preparation(0, true, null, null);
        var sweep = new Action.Area(new AreaShape.Sector(4, 3, 90), AreaAnchor.CASTER, 4, true, List.of(HIT), AreaTarget.ENEMIES, AreaQuery.Selection.DEFAULT);
        var aimed = new Skill("sweep", "Sweep", 4, preparation, 5, List.of(sweep), Map.of(), Skill.Target.AIM, 1, 1);
        var ground = new Skill("ward", "Ward", 4, preparation, 5,
                List.of(new Action.Fx("ring", Action.Fx.Anchor.POINT)), Map.of(), Skill.Target.POINT, 1, 1);
        var self = new Skill("self", "Self", 4, preparation, 5, List.of(FLASH), Map.of(), Skill.Target.SELF, 1, 1);
        try (var guarded = new SkillEngine(profiles)) {
            assertEquals(COMBAT_UNAVAILABLE, guarded.cast(A, null, self));
            assertEquals(COMBAT_UNAVAILABLE, guarded.cast(B, null, aimed));
            assertEquals(COMBAT_UNAVAILABLE, guarded.castAt(C, new GroundPoint(D, new Vec3(1, 0, 0), 0), ground, 1));
            assertEquals(List.of(new Check(self, A, A), new Check(aimed, B, null), new Check(ground, C, null)), checks);
        }
    }

    @Test void providerLossDuringWindupDoesNotChargeOrTriggerCooldown() {
        var account = new ResourcePool(java.util.Map.of("mana",
                new ResourceDefinition(20, 20, 0)));
        var guarded = new SkillEngine(world, account);
        var spell = new Skill("bolt", "Bolt", 8, new Skill.Preparation(1, true, null, null), 12,
                List.of(HIT), java.util.Map.of("mana", 10d), Skill.Target.ENEMY, 0, 1);
        assertEquals(ACCEPTED, guarded.cast(A, B, spell));
        world.available = false;
        guarded.tick();
        assertEquals(COMBAT_UNAVAILABLE, guarded.cast(A, B, spell));
        assertEquals(0, guarded.cooldownRemaining(A, spell.id()));
        assertEquals(20, guarded.balance(A, "mana"));
        assertTrue(world.hits.isEmpty());
    }

    @Test void sourceOutageOnlyBlocksDependentCastsAndRechecksAtRelease() {
        var account = new ResourcePool(Map.of("mana", new ResourceDefinition(20, 20, 0)));
        var hit = new Action.Damage(Formula.compile("caster.gear"), "magic");
        var spell = new Skill("bolt", "Bolt", 8, new Skill.Preparation(1, true, null, null), 12,
                List.of(hit), Map.of("mana", 10d), Skill.Target.ENEMY, 0, 1);
        try (var guarded = new SkillEngine(world, account)) {
            assertEquals(ACCEPTED, guarded.cast(A, B, spell));
            world.missing = "gear";
            guarded.tick();
            assertEquals(COMBAT_UNAVAILABLE, guarded.cast(A, B, spell));
            assertEquals(0, guarded.cooldownRemaining(A, spell.id()));
            assertEquals(20, guarded.balance(A, "mana"));
            assertEquals(ACCEPTED, guarded.cast(A, B, skill(0, 0, HIT)));
            assertEquals(1, world.hits.size());
            world.missing = "physical_defense";
            assertEquals(ACCEPTED, guarded.cast(A, B, spell));
            world.missing = "magic_defense";
            guarded.tick();
            assertEquals(20, guarded.balance(A, "mana"));
            assertEquals(0, guarded.activeCasts());
            assertEquals(0, guarded.pendingTasks());
        }
    }

    @Test void detachingDuringDamageResolutionPreventsTheCommit() {
        world.duringResolution = () -> engine.detach(B);
        assertEquals(ACCEPTED, engine.cast(A, B, skill(0, 0, HIT, FLASH)));
        assertTrue(world.hits.isEmpty());
        assertTrue(world.targets.isEmpty());
        world.duringResolution = () -> {};
        assertEquals(ACCEPTED, engine.cast(A, B, skill(0, 0, HIT)));
        assertEquals(1, world.hits.size());
        idle();
    }

    @Test void zeroDamageDoesNotFireWorldDamageCallback() {
        var damage = new Action.Damage(Formula.compile("0"), "magic");
        engine.cast(A, B, skill(0, 0, damage, FLASH));
        assertTrue(world.hits.isEmpty());
        assertEquals(List.of(B), world.targets);
        idle();
    }

    @Test void callbackMayCancelOtherDueWorkAndItselfWithoutRecursiveDispatch() {
        world.afterHit = () -> {
            engine.tick();
            assertEquals(1, engine.currentTick());
            assertEquals(BUSY, engine.cast(A, B, skill(0, 0, HIT)));
            engine.forget(A);
            engine.interrupt(C);
        };
        engine.cast(A, B, skill(1, 5, HIT, new Action.Delay(1), FLASH));
        engine.cast(C, B, skill(1, 0, FLASH));
        engine.tick();
        assertEquals(0, engine.cooldownRemaining(A, "spark"));
        assertTrue(world.fxTicks.isEmpty());
        idle();
    }

    @Test void exceptionInActionAndErrorHandlerDoesNotBlockNextCaster() {
        world.afterHit = () -> { throw new IllegalStateException("damage"); };
        engine.cast(A, B, skill(1, 5, HIT, FLASH));
        engine.cast(C, B, skill(1, 0, FLASH));
        engine.tick();
        assertEquals(List.of("damage"), world.errors);
        assertEquals(List.of(C), world.origins);
        assertEquals(5, engine.cooldownRemaining(A, "spark"));
        idle();
    }

    @Test void closeInsideCallbackIsTerminalAndIdempotent() {
        world.afterHit = engine::close;
        engine.cast(A, B, skill(1, 5, HIT, FLASH));
        engine.cast(C, B, skill(1, 0, FLASH));
        engine.tick();
        engine.close();
        engine.tick();
        assertEquals(CLOSED, engine.cast(A, B, skill(0, 0, HIT)));
        assertEquals(1, engine.currentTick());
        assertEquals(0, engine.cooldownRemaining(A, "spark"));
        assertTrue(world.fxTicks.isEmpty());
        idle();
    }

    @Test void delayedFxDispatchesTheOriginalAssetEvenAfterANewCastUsesTheSameId() {
        record Asset(String id, int revision) implements Action.Fx.Asset {}
        var old = new Asset("spark", 1);
        var next = new Asset("spark", 2);
        assertEquals(ACCEPTED, engine.cast(A, B, skill(2, 0, new Action.Fx("spark", Action.Fx.Anchor.TARGET, old))));
        assertEquals(ACCEPTED, engine.cast(C, D, skill(0, 0, new Action.Fx("spark", Action.Fx.Anchor.CASTER, next))));
        engine.tick();
        engine.tick();
        assertEquals(List.of(next, old), world.assets);
        assertEquals(List.of(C, B), world.targets);
        assertThrows(IllegalArgumentException.class, () -> new Action.Fx("other", Action.Fx.Anchor.TARGET, old));
    }

    private Skill charging() {
        return new Skill("prepare", "Prepare", 5, new Skill.Preparation(2, true,
                new Charge(1, 3, 2), new Action.Fx("circle", Action.Fx.Anchor.CASTER)),
                10, List.of(HIT), Map.of(), Skill.Target.ENEMY, 0, 1);
    }

    @Test void onePreparationEffectSpansWindupAndChargeAndStopsBeforeRelease() {
        assertEquals(ACCEPTED, engine.cast(A, B, charging()));
        assertEquals(List.of(A), world.preparations);
        engine.tick();
        engine.tick();
        assertEquals(TOO_EARLY, engine.release(A));
        assertTrue(world.stopped.isEmpty());
        engine.tick();
        world.afterHit = () -> assertEquals(List.of(A), world.stopped);
        assertEquals(ACCEPTED, engine.release(A));
        assertEquals(List.of(A), world.preparations);
        assertEquals(List.of(A), world.stopped);
        assertEquals(1, world.hits.size());
        idle();
    }

    @Test void interruptionDuringSpawnAndStopDoesNotLeakOrCommit() {
        world.afterStart = () -> engine.cancel(A);
        assertEquals(INVALID_CASTER, engine.cast(A, B, charging()));
        assertEquals(List.of(A), world.stopped);
        idle();
        world.afterStart = () -> {};
        world.afterStop = () -> engine.cancel(A);
        assertEquals(ACCEPTED, engine.cast(A, B, charging()));
        for (int i = 0; i < 5; i++) engine.tick();
        assertEquals(List.of(A, A), world.stopped);
        assertEquals(0, engine.cooldownRemaining(A, "prepare"));
        assertTrue(world.hits.isEmpty());
        idle();
    }

    @Test void interruptCallbackCannotResurrectAnExpiredStatusModifier() {
        var preparation = new Skill.Preparation(4, true, null, new Action.Fx("ready", Action.Fx.Anchor.CASTER));
        var charging = new Skill("charge", "Charge", 8, preparation, 0, List.of(HIT), Map.of(), Skill.Target.ENEMY, 0, 1);
        assertEquals(ACCEPTED, engine.cast(B, A, charging));
        var stun = new StatusDefinition("stun", 6, 1, StatusDefinition.Refresh.RESET,
                List.of(new Modifier("attack", -4, 1)), 0, null, null, Set.of(Control.STUN));
        var before = engine.attributes().get(B, "attack");
        world.afterStop = () -> engine.detach(A);
        assertEquals(ACCEPTED, engine.cast(A, B, skill(0, 0, new Action.Status(stun, 1, false))));
        assertEquals(0, engine.activeStatuses());
        assertEquals(0, engine.activeControls());
        assertEquals(before, engine.attributes().get(B, "attack"));
        idle();
    }

    @Test void directDetachCannotRecastFromAnEffectRemovalCallback() {
        assertEquals(ACCEPTED, engine.cast(A, B, charging()));
        world.afterStop = () -> {
            assertEquals(BUSY, engine.cast(A, B, charging()));
            assertEquals(BUSY, engine.cast(C, D, skill(0, 0, HIT)));
            engine.tick();
        };
        engine.detach(A);
        idle();
        assertTrue(world.hits.isEmpty());
        assertEquals(0, engine.currentTick());
        assertEquals(ACCEPTED, engine.cast(C, D, skill(0, 0, HIT)));
    }

    @Test void targetLossDisconnectAndShutdownStopEachOwnedEffectOnce() {
        engine.cast(A, B, charging());
        world.dead.add(B);
        engine.tick();
        engine.tick();
        assertEquals(List.of(A), world.stopped);
        world.dead.clear();
        engine.cast(A, B, charging());
        engine.detach(A);
        engine.cast(C, B, charging());
        world.afterStop = engine::close;
        engine.close();
        assertEquals(List.of(A, A, C), world.stopped);
        idle();
    }

    @Test void preparationVisualFailuresNeverBlockCombat() {
        world.afterStart = () -> { throw new IllegalStateException("start"); };
        engine.cast(A, B, charging());
        world.afterStart = () -> {};
        world.afterStop = () -> { throw new IllegalStateException("stop"); };
        engine.cast(C, B, charging());
        for (int i = 0; i < 5; i++) engine.tick();
        assertEquals(List.of("start", "stop"), world.errors);
        assertEquals(2, world.hits.size());
        idle();
    }

    @Test void partyOutageIsRecheckedAtReleaseWithoutBlockingOtherSkills() {
        var pools = new ResourcePool(Map.of("mana",
                new ResourceDefinition(10, 10, 0)));
        var area = new Action.Area(new AreaShape.Sphere(4), AreaAnchor.CASTER, 5, true, List.of(FLASH), AreaTarget.PARTY, AreaQuery.Selection.DEFAULT);
        var aid = new Skill("aid", "Aid", 5, new Skill.Preparation(2, true, null, null), 6,
                List.of(area), Map.of("mana", 3d), Skill.Target.SELF, 0, 1);
        try (var guarded = new SkillEngine(world, pools)) {
            assertEquals(PARTY_UNAVAILABLE, guarded.cast(A, null, aid));
            world.partyAvailable = true;
            assertEquals(ACCEPTED, guarded.cast(A, null, aid));
            world.partyAvailable = false;
            guarded.tick();
            guarded.tick();
            assertEquals(10, guarded.balance(A, "mana"));
            assertEquals(0, guarded.cooldownRemaining(A, aid.id()));
            assertEquals(0, guarded.activeCasts());
            assertEquals(ACCEPTED, guarded.cast(A, B, skill(0, 0, HIT)));
        }
    }

    @Test void anAreaOnlyHostCanFireAnAimedSweepWithoutAPhysicsBackend() {
        var sweep = new Action.Area(new AreaShape.Sector(4, 3, 90), AreaAnchor.CASTER, 4, true, List.of(HIT), AreaTarget.ENEMIES, AreaQuery.Selection.DEFAULT);
        var skill = new Skill("sweep", "Sweep", 4, new Skill.Preparation(1, true, null, null),
                5, List.of(sweep, sweep), Map.of(), Skill.Target.AIM, 1, 1);
        assertEquals(INVALID_TARGET, engine.cast(A, null, skill));
        world.canAim = true;
        assertEquals(ACCEPTED, engine.cast(A, null, skill));
        world.canAim = false;
        engine.tick();
        assertEquals(0, engine.cooldownRemaining(A, "sweep"));
        assertEquals(0, world.hits.size());
        world.canAim = true;
        int before = world.aimReads;
        assertEquals(ACCEPTED, engine.cast(A, null, skill));
        engine.tick();
        assertEquals(2, world.aimReads - before);
        assertEquals(2, world.hits.size());
        idle();
    }

    private class World implements CombatWorld {
        int aimReads;
        boolean canAim;
        @Override public Optional<Aim> aim(UUID actor) {
            aimReads++;
            return canAim ? Optional.of(new Aim(new Vec3(0, 0, 0), new Vec3(1, 0, 0))) : Optional.empty();
        }

        boolean partyAvailable;
        @Override public AreaQuery areas() {
            return new AreaQuery() {
                public List<UUID> select(Search s) { return s.aim() == null ? List.of() : List.of(B); }
                public boolean allied(UUID caster, UUID target) { return partyAvailable; }
            };
        }
        final List<UUID> preparations = new ArrayList<>(), stopped = new ArrayList<>();
        Runnable afterStart = () -> {}, afterStop = () -> {};
        @Override public UUID startPreparationFx(Action.Fx effect, UUID caster, UUID anchor) {
            preparations.add(anchor);
            afterStart.run();
            return caster;
        }
        @Override public void stopPreparationFx(UUID instance) {
            stopped.add(instance);
            afterStop.run();
        }

        final List<Action.Fx.Asset> assets = new ArrayList<>();
        @Override public void fx(Action.Fx effect, UUID from, UUID target) {
            if (effect.asset() != null) assets.add(effect.asset());
            CombatWorld.super.fx(effect, from, target);
        }

        final Set<UUID> dead = new HashSet<>();
        final List<DamageRequest> hits = new ArrayList<>();
        final List<Long> fxTicks = new ArrayList<>();
        final List<UUID> origins = new ArrayList<>(), targets = new ArrayList<>();
        final List<Set<UUID>> exclusions = new ArrayList<>();
        final List<String> errors = new ArrayList<>();
        boolean available = true;
        public boolean combatAvailable() { return available; }
        String missing;
        @Override public boolean combatAvailable(Skill skill) {
            return CombatWorld.super.combatAvailable(skill)
                    && (missing == null || !skill.requiredAttributes(true).contains(missing));
        }
        double distance;
        boolean failFx;
        Runnable afterHit = () -> {};
        Runnable duringResolution = () -> {};

        @Override public dev.tickstage.skill.core.combat.DamagePipeline damagePipeline(
                dev.tickstage.skill.core.combat.Attributes attributes) {
            return new dev.tickstage.skill.core.combat.DamagePipeline(request -> {
                duringResolution.run();
                return request.amount();
            }, this::damage);
        }

        public boolean active(UUID actor) { return !dead.contains(actor); }
        public boolean canTarget(UUID caster, UUID from, UUID target, double range) { return distance <= range; }
        public Optional<UUID> nearestEnemy(UUID caster, UUID from, double radius, Set<UUID> excluded) {
            assertEquals(4, radius);
            assertEquals(targets.isEmpty() ? B : targets.getLast(), from);
            exclusions.add(Set.copyOf(excluded));
            return List.of(A, B, C, D).stream().filter(this::active).filter(id -> !excluded.contains(id)).findFirst();
        }
        public double attribute(UUID actor, String key) { return actor.getLeastSignificantBits(); }
        public DamageResult damage(DamageRequest request) {
            hits.add(request);
            afterHit.run();
            return DamageResult.unknown();
        }
        public void fx(String id, UUID from, UUID target) {
            fxTicks.add(engine.currentTick());
            origins.add(from);
            targets.add(target);
            if (failFx) throw new IllegalStateException("fx");
        }
        public void onError(UUID caster, String skillId, RuntimeException error) {
            errors.add(error.getMessage());
            throw new IllegalStateException("logger");
        }
    }
}
