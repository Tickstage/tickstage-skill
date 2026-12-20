package dev.tickstage.skill.paper;

import dev.tickstage.skill.compiler.SkillCompiler;
import dev.tickstage.skill.core.*;
import dev.tickstage.skill.core.combat.Attributes;
import dev.tickstage.skill.core.combat.DamagePipeline;
import dev.tickstage.skill.core.geometry.*;
import dev.tickstage.skill.core.projectile.Aim;
import dev.tickstage.skill.core.projectile.Vec3;
import dev.tickstage.skill.paper.api.TickstageSkillApi;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.*;

class RecipientPermitTest implements CombatWorld, AreaQuery {
    private final UUID owner = UUID.randomUUID();
    private final UUID denied = UUID.randomUUID(), revoked = UUID.randomUUID(), allowed = UUID.randomUUID();
    private final UUID failed = UUID.randomUUID(), offline = UUID.randomUUID();
    private final GroundPoint center = new GroundPoint(UUID.randomUUID(), new Vec3(0, 0, 0), 0);
    private final DamageWatch watch = new DamageWatch();
    private final List<UUID> submitted = new ArrayList<>();
    private final Set<UUID> resolved = new HashSet<>();

    @Test void rechecksEachSelectedRecipientAfterResolutionForBothTrackedEntrypoints() throws Exception {
        for (String name : List.of("quake_slam", "sunder_cone")) try (var engine = new SkillEngine(this)) {
            resolved.clear();
            submitted.clear();
            var yaml = Files.readString(Path.of("../examples/warden/skills", name + ".yml"));
            var skill = new SkillCompiler().compile(name, yaml);
            TickstageSkillApi api = new PaperSkillService(engine, () -> Map.of(skill.id(), skill), () -> true,
                    new CastMetrics(engine, 4), watch);
            var checks = new HashMap<UUID, Integer>();
            Predicate<UUID> permit = id -> {
                checks.merge(id, 1, Integer::sum);
                if (id.equals(failed)) throw new IllegalStateException();
                if (id.equals(offline) && resolved.contains(id)) throw new NoClassDefFoundError();
                return !id.equals(denied) && (!id.equals(revoked) || !resolved.contains(id));
            };
            var cast = skill.pointTarget() ? api.castAtTracked(owner, center, skill.id(), 1, () -> true, permit)
                    : api.castTracked(owner, null, skill.id(), 1, () -> true, permit);
            assertEquals(TickstageSkillApi.Result.ACCEPTED, cast.result());
            for (int i = 0; i < skill.windupTicks(); i++) engine.tick();
            assertEquals(Map.of(denied, 1, failed, 1, revoked, 2, offline, 2, allowed, 2), checks);
            assertEquals(List.of(allowed), submitted);
            assertEquals(CastStatus.Phase.ENDED, api.status(cast.handle()).phase());
            var entries = api.damageHistory(cast.handle()).entries();
            assertEquals(3, entries.size());
            for (var entry : entries.subList(0, 2)) {
                assertEquals(0, entry.submitted());
                assertEquals(DamageResult.Outcome.CANCELLED, entry.result().outcome());
            }
            assertEquals(DamageResult.Outcome.APPLIED, entries.getLast().result().outcome());
        }
    }

    @Test void periodicMobHitsRetainTargetModeAndRecheckRevocationAfterCastEnds() throws Exception {
        var dot = new dev.tickstage.skill.core.status.StatusDefinition("burn", 12, 1,
                dev.tickstage.skill.core.status.StatusDefinition.Refresh.RESET, List.of(), 2,
                new Action.Damage(Formula.compile("3"), "magic"), null);
        String yaml = Files.readString(Path.of("../examples/warden/skills/quake_slam.yml"))
                .replace("damage: {type: magic, amount: 6}", "status: burn");
        var skill = new SkillCompiler(Map.of("burn", dot)).compile("quake", yaml);
        try (var engine = new SkillEngine(this)) {
            var permit = new HashSet<>(Set.of(allowed));
            assertEquals(CastResult.ACCEPTED, engine.castAtChecked(owner, center, skill, 1, () -> true, permit::contains));
            var handle = engine.lastCast(owner);
            assertEquals(24, handle.windupTicks());
            for (int i = 0; i < 26; i++) engine.tick();
            assertEquals(1, engine.status(handle).residuals());
            assertEquals(List.of(allowed), submitted);
            permit.clear();
            engine.tick();
            engine.tick();
            assertEquals(List.of(allowed), submitted);
            assertEquals(0, engine.status(handle).residuals());
        }
    }

    public boolean active(UUID actor) { return true; }
    public boolean canTarget(UUID caster, UUID from, UUID target, double range) { return false; }
    public Optional<UUID> nearestEnemy(UUID caster, UUID from, double radius, Set<UUID> excluded) { return Optional.empty(); }
    public double attribute(UUID actor, String key) { return fail(); }
    public void fx(String id, UUID from, UUID target) { fail(); }
    public boolean canReachGround(UUID caster, GroundPoint point, double range) { return center.equals(point); }
    public boolean pointActive(UUID caster, GroundPoint point) { return center.equals(point); }
    public Optional<Aim> aim(UUID caster) { return Optional.of(new Aim(center.position(), new Vec3(1, 0, 0))); }
    public AreaQuery areas() { return this; }
    public List<UUID> select(Search search) {
        assertEquals(AreaTarget.MOB_PLAYERS, search.target());
        return List.of(denied, failed, revoked, offline, allowed);
    }
    public DamagePipeline damagePipeline(Attributes attributes) {
        return new DamagePipeline(request -> {
            resolved.add(request.target());
            return request.amount() * .5;
        }, this::damage, watch);
    }
    public DamageResult damage(DamageRequest hit) {
        assertTrue(hit.mobPlayers());
        submitted.add(hit.target());
        return new DamageResult(DamageResult.Outcome.APPLIED, hit.amount());
    }
}
