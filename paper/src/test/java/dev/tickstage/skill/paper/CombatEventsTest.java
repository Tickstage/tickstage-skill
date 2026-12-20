package dev.tickstage.skill.paper;

import dev.tickstage.skill.core.*;
import dev.tickstage.skill.core.combat.Attributes;
import dev.tickstage.skill.core.combat.DamagePipeline;
import dev.tickstage.skill.core.object.ObjectEvent;
import dev.tickstage.skill.core.object.ObjectSpec;
import dev.tickstage.skill.core.projectile.Vec3;
import dev.tickstage.skill.core.resource.ResourcePool;
import dev.tickstage.skill.paper.api.TickstageSkillApi.DamageEntry;
import dev.tickstage.skill.paper.api.TickstageSkillApi.Subscription;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static dev.tickstage.skill.paper.api.TickstageSkillApi.Result.*;
import static org.junit.jupiter.api.Assertions.*;

class CombatEventsTest {
    private final DamageWatch watch = new DamageWatch();
    private final UUID actor = UUID.randomUUID(), other = UUID.randomUUID();
    private final Skill hit = SkillFixture.enemy("bolt", "Bolt", 8, List.of(new Action.Damage(Formula.compile("4"), "physical")));
    private final Skill deploy = new Skill("ward", "Ward", 8, new Skill.Preparation(0, true, null, null), 0,
                List.of(new Action.Spawn(new ObjectSpec("sparks", 2, "idle", Map.of()), 1)), Map.of(), Skill.Target.SELF, 0, 1);
    private final SkillEngine engine = new SkillEngine(new CombatWorld() {
        public boolean active(UUID id) { return true; }
        public boolean canTarget(UUID a, UUID b, UUID c, double d) { return true; }
        public Optional<UUID> nearestEnemy(UUID a, UUID b, double d, Set<UUID> excluded) { return Optional.empty(); }
        public double attribute(UUID id, String key) { return fail(); }
        public void fx(String id, UUID from, UUID to) {}
        public DamagePipeline damagePipeline(Attributes attributes) {
            return new DamagePipeline(request -> request.amount() / 2, this::damage, watch);
        }
        public DamageResult damage(DamageRequest request) {
            var result = new DamageResult(DamageResult.Outcome.APPLIED, 1);
            watch.delegated(request, result);
            return result;
        }
    }, new ResourcePool(Map.of()), CombatLimits.DEFAULT, watch::contact);
    private boolean primary = true;
    private final PaperSkillService api = new PaperSkillService(engine, () -> Map.of("bolt", hit, "ward", deploy),
            () -> primary, new CastMetrics(engine, 8), watch);
    private final DamageRequest attempt = new DamageRequest(actor, other, "bolt", 4, "physical", 75, 22);
    private final ObjectEvent contact = new ObjectEvent(41, 22, actor, "sparks", ObjectEvent.Kind.HIT, "return",
            null, 75, new Vec3(1, 2, 3));

    @AfterEach void close() { api.close(); engine.close(); }

    @Test void untrackedAndTrackedCastsRespectOwnerInterestAndPreserveOriginalValues() {
        var all = new ArrayList<DamageEntry>();
        var selected = new ArrayList<DamageEntry>();
        var one = api.subscribeDamage(actor, selected::add);
        var global = api.subscribeDamage(all::add);
        assertEquals(ACCEPTED, api.cast(actor, other, "bolt"));
        var first = all.getFirst();
        assertEquals(4, first.request().amount());
        assertEquals(2, first.submitted());
        assertEquals(1, first.result().healthLost());
        assertEquals("外部服务回执", first.detail());
        assertTrue(api.damageHistory(engine.lastCast(actor)).expired());
        watch.start(other);
        assertEquals(ACCEPTED, api.cast(other, actor, "bolt"));
        watch.clear();
        var tracked = api.castTracked(actor, other, "bolt", 1);
        assertEquals(3, all.size());
        assertEquals(List.of(first, all.getLast()), selected);
        assertSame(api.damageHistory(tracked.handle()).entries().getFirst(), all.getLast());
        one.close();
        one.close();
        watch.completed(attempt, 2, DamageResult.unknown());
        assertEquals(2, selected.size());
        assertSame(attempt, all.getLast().request());
        assertTrue(Double.isNaN(all.getLast().result().healthLost()));
        global.close();
        assertFalse(watch.events.damage.interested(actor));
    }

    @Test void objectSubscriptionTracksIndependentLifetimesEvenWithoutDisplays() {
        var owned = new ArrayList<ObjectEvent>();
        var all = new ArrayList<ObjectEvent>();
        api.subscribeObjects(actor, owned::add);
        api.subscribeObjects(all::add);
        var launch = api.castTracked(actor, null, "ward", 1);
        assertEquals(ACCEPTED, launch.result());
        assertEquals(ACCEPTED, api.cast(other, "ward"));
        engine.tick();
        engine.tick();
        assertEquals(4, all.size());
        assertEquals(List.of(ObjectEvent.Kind.SPAWNED, ObjectEvent.Kind.EXPIRED),
                owned.stream().map(ObjectEvent::kind).toList());
        for (var event : owned) {
            assertEquals(launch.handle().id(), event.castId());
            assertEquals(owned.getFirst().objectId(), event.objectId());
            assertNull(event.position());
        }
        watch.contact(contact);
        assertEquals(new Vec3(1, 2, 3), owned.getLast().position());
    }

    @Test void readsAreSafeWhileWritesAreRejectedEvenOutsideEngineDispatch() {
        var handle = api.castTracked(actor, null, "ward", 1).handle();
        var checks = new ArrayList<String>();
        Runnable verify = () -> {
            assertEquals(1, api.status(handle).objects());
            assertEquals(BUSY, api.cast(actor, other, "bolt"));
            assertEquals(BUSY, api.castAtTracked(actor, null, "ward", 1).result());
            assertEquals(BUSY, api.release(actor));
            assertFalse(api.interrupt(actor));
            assertFalse(api.cancel(actor));
            assertFalse(api.endZone(actor, "trap", true));
            assertFalse(api.clearCast(handle));
            assertEquals(0, api.clearOwned(actor));
            checks.add("checked");
        };
        api.subscribeObjects(e -> verify.run());
        var token = api.subscribeDamage(e -> verify.run());
        watch.contact(contact);
        watch.completed(attempt, 0, new DamageResult(DamageResult.Outcome.IMMUNE, 0));
        assertEquals(List.of("checked", "checked"), checks);
        token.close();
        assertEquals(ACCEPTED, api.cast(actor, other, "bolt"));
    }

    @Test void nestedEventsAreFifoAndListenerFailuresAndUnsubscribeAreIsolated() {
        var order = new ArrayList<String>();
        var cancel = new Subscription[1];
        api.subscribeObjects(e -> {
            order.add("a");
            watch.completed(attempt, 0, new DamageResult(DamageResult.Outcome.CANCELLED, 0));
            api.subscribeDamage(d -> order.add("late"));
            cancel[0].close();
            throw new IllegalStateException("listener failure");
        });
        cancel[0] = api.subscribeObjects(e -> order.add("removed"));
        api.subscribeObjects(e -> order.add("b"));
        api.subscribeDamage(e -> {
            assertEquals(0, e.submitted());
            assertEquals(DamageResult.Outcome.CANCELLED, e.result().outcome());
            order.add("c");
        });
        watch.contact(contact);
        assertEquals(List.of("a", "b", "c"), order);
        assertFalse(watch.events.delivering());
    }

    @Test void closureDropsAllListenersAndRejectsOffThreadAccess() {
        var token = api.subscribeDamage(d -> fail());
        api.subscribeObjects(e -> fail());
        primary = false;
        assertThrows(IllegalStateException.class, token::close);
        assertThrows(IllegalStateException.class, () -> api.subscribeDamage(e -> {}));
        assertThrows(IllegalStateException.class, () -> api.subscribeObjects(e -> {}));
        primary = true;
        api.close();
        token.close();
        watch.contact(contact);
        watch.completed(attempt, 2, DamageResult.unknown());
        assertFalse(watch.events.objects.interested(actor));
        assertFalse(watch.events.damage.interested(actor));
        assertThrows(IllegalStateException.class, () -> api.subscribeObjects(e -> {}));
        assertThrows(IllegalStateException.class, () -> api.subscribeDamage(e -> {}));
    }
}
