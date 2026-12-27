package dev.tickstage.skill.paper;

import dev.tickstage.skill.core.Action;
import dev.tickstage.skill.core.Skill;
import dev.tickstage.skill.core.projectile.Aim;
import dev.tickstage.skill.core.projectile.Vec3;
import dev.tickstage.skill.core.CombatWorld;
import dev.tickstage.skill.core.DamageRequest;
import dev.tickstage.skill.core.DamageResult;
import dev.tickstage.skill.core.ExtensionCall;
import dev.tickstage.skill.core.ExtensionSignature;
import dev.tickstage.skill.core.geometry.GroundPoint;
import dev.tickstage.skill.core.geometry.AreaShape;
import dev.tickstage.skill.core.zone.ZoneSpec;
import dev.tickstage.skill.core.combat.Attributes;
import dev.tickstage.skill.core.combat.DamagePipeline;
import org.bukkit.FluidCollisionMode;
import org.bukkit.Location;
import org.bukkit.Server;
import org.bukkit.attribute.Attribute;
import org.bukkit.damage.DamageSource;
import org.bukkit.damage.DamageType;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import dev.tickstage.skill.embedded.fx.bukkit.EmbeddedFx;

import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;

final class PaperCombatWorld implements CombatWorld {
    static final Set<String> ATTRIBUTES = Set.of("attack", "max_health", "armor", "health");
    static boolean supports(String name) {
        return ATTRIBUTES.contains(name) || DamagePipeline.DEFAULTS.containsKey(name);
    }

    private final CombatBridge bridge;
    private final ExternalActions actions;
    private final Runnable syncControls;
    private static int skillDamageDepth;
    private LinkBridge link;

    @Override public Runnable startTimeline(String id,dev.tickstage.skill.core.CastHandle handle,UUID target) {
        return link==null ? null : link.play(id,handle,target);
    }

    void attachLink(LinkBridge link) { this.link = link; }

    private LinkBridge.Numbers numbers() { return link == null ? null : link.numbers(); }

    static boolean skillDamageActive() { return skillDamageDepth > 0; }

    @Override public void movementControlsChanged() { syncControls.run(); }

    private final PaperEffects effects;
    private final EmbeddedFx playback;
    private final Server server;
    private final Logger logger;
    private final PaperAreas areas;
    private final PaperProjectiles projectiles;
    private final ModelAccess models;
    private final boolean enemyCastersTargetPlayers;

    PaperCombatWorld(Server server, Logger logger, CombatBridge bridge, PaperEffects effects,
                     EmbeddedFx playback, Runnable syncControls) {
        this(server, logger, bridge, effects, playback, syncControls, false);
    }

    PaperCombatWorld(Server server, Logger logger, CombatBridge bridge, PaperEffects effects,
                     EmbeddedFx playback, Runnable syncControls, boolean enemyCastersTargetPlayers) {
        this(server, logger, bridge, effects, playback, syncControls, enemyCastersTargetPlayers, PaperParty::scoreboard);
    }

    PaperCombatWorld(Server server, Logger logger, CombatBridge bridge, PaperEffects effects,
                     EmbeddedFx playback, Runnable syncControls, boolean enemyCastersTargetPlayers, PaperParty party) {
        this(server, logger, bridge, effects, playback, syncControls, enemyCastersTargetPlayers, party, null);
    }

    PaperCombatWorld(Server server, Logger logger, CombatBridge bridge, PaperEffects effects,
                     EmbeddedFx playback, Runnable syncControls, boolean enemyCastersTargetPlayers, PaperParty party,
                     ExternalActions actions) {
        this.actions = actions;
        this.enemyCastersTargetPlayers = enemyCastersTargetPlayers;
        this.syncControls = syncControls;
        this.playback = playback;
        this.effects = effects;
        this.bridge = bridge;
        this.server = server;
        this.logger = logger;
        areas = new PaperAreas(this, party);
        projectiles = new PaperProjectiles(this, effects);
        models = new ModelAccess(server);
    }

    @Override
    public PaperMotion motionWorld() { return new PaperMotion(server, this); }

    @Override
    public PaperAreas areas() { return areas; }

    @Override
    public PaperProjectiles projectileWorld() { return projectiles; }

    static LivingEntity aim(LivingEntity caster, double range) {
        return aim(caster, range, false);
    }

    static LivingEntity aim(LivingEntity caster, double range, boolean enemyCastersTargetPlayers) {
        if (!PaperTargets.usable(caster)) return null;
        var targets = PaperTargets.automatic(caster, enemyCastersTargetPlayers);
        Location eye = caster.getEyeLocation();
        var hit = caster.getWorld().rayTrace(eye, eye.getDirection(), range,
                FluidCollisionMode.NEVER, true, 0.15,
                entity -> targets.test(entity) && targets.allowed(caster, (LivingEntity) entity));
        return hit != null && hit.getHitEntity() instanceof LivingEntity victim ? victim : null;
    }

    LivingEntity aimAlly(LivingEntity caster, double range) {
        if (!PaperParty.eligible(caster)) return null;
        var eye = caster.getEyeLocation();
        var hit = caster.getWorld().rayTrace(eye, eye.getDirection(), range, FluidCollisionMode.NEVER, true, 0.15,
                entity -> entity instanceof Player player && !caster.getUniqueId().equals(player.getUniqueId())
                        && areas.allied(caster.getUniqueId(), player.getUniqueId()));
        return hit != null && hit.getHitEntity() instanceof Player player ? player : null;
    }

    @Override
    public boolean canAssist(UUID caster, UUID target, double range) {
        if (caster.equals(target) || !areas.allied(caster, target)) return false;
        var source = living(caster);
        var recipient = living(target);
        return source != null && recipient != null && source.getWorld() == recipient.getWorld()
                && source.getLocation().distanceSquared(recipient.getLocation()) <= range * range
                && source.hasLineOfSight(recipient);
    }

    PaperTargets automatic(LivingEntity caster) {
        return PaperTargets.automatic(caster, enemyCastersTargetPlayers);
    }

    LivingEntity living(UUID id) {
        return server.getEntity(id) instanceof LivingEntity entity && PaperTargets.usable(entity) ? entity : null;
    }

    @Override
    public boolean active(UUID actor) {
        return living(actor) != null;
    }

    boolean validHit(LivingEntity caster, LivingEntity target) {
        if (caster == null) return false;
        var targets = automatic(caster);
        if (targets == PaperTargets.PLAYERS && !targets.test(target)) return false;
        return targets.allowed(caster, target);
    }

    private boolean validDamage(LivingEntity caster, LivingEntity target, DamageRequest request) {
        if (!request.mobPlayers()) return validHit(caster, target);
        return caster instanceof org.bukkit.entity.Enemy && target instanceof Player
                && PaperTargets.PLAYERS.allowed(caster, target);
    }

    @Override
    public boolean canTargetPlayer(UUID caster, UUID target, double range) {
        var source = living(caster);
        return source instanceof org.bukkit.entity.Enemy && living(target) instanceof Player victim
                && PaperTargets.PLAYERS.allowed(source, victim)
                && source.getLocation().distanceSquared(victim.getLocation()) <= range * range
                && source.hasLineOfSight(victim);
    }

    @Override
    public boolean canTarget(UUID caster, UUID from, UUID target, double range) {
        var source = living(caster);
        var origin = from.equals(caster) ? source : living(from);
        return origin != null && server.getEntity(target) instanceof LivingEntity victim
                && validHit(source, victim) && origin.getWorld() == victim.getWorld()
                && origin.getLocation().distanceSquared(victim.getLocation()) <= range * range
                && origin.hasLineOfSight(victim);
    }

    @Override
    public Optional<UUID> nearestEnemy(UUID caster, UUID from, double radius, Set<UUID> excluded) {
        var source = living(caster);
        var origin = from.equals(caster) ? source : living(from);
        if (origin == null || source == null || source.getWorld() != origin.getWorld()) return Optional.empty();
        Location center = origin.getLocation();
        UUID best = null;
        double distance = radius * radius;
        var targets = automatic(source);
        for (var enemy : origin.getWorld().getNearbyLivingEntities(center, radius, targets)) {
            UUID id = enemy.getUniqueId();
            if (excluded.contains(id) || !targets.allowed(source, enemy)) continue;
            double d = center.distanceSquared(enemy.getLocation());
            if (d > distance || (d == distance && best != null && id.compareTo(best) >= 0)) continue;
            if (!origin.hasLineOfSight(enemy)) continue;
            distance = d;
            best = id;
        }
        return Optional.ofNullable(best);
    }

    @Override public boolean extensionAvailable(ExtensionSignature signature) {
        return actions != null && actions.available(signature);
    }

    @Override public void extension(ExtensionCall call) {
        if (actions == null) return;
        var source = living(call.caster());
        if (source == null) return;
        if (!call.caster().equals(call.target()) && !validHit(source, living(call.target()))) return;
        skillDamageDepth++;
        try {
            actions.execute(call);
        } finally {
            skillDamageDepth--;
        }
    }

    @Override
    public boolean combatAvailable() { return bridge.available(); }

    @Override public boolean combatAvailable(Skill skill) { return bridge.available(skill); }

    @Override
    public boolean combatAvailable(Skill skill, UUID caster, UUID target) {
        return (!skill.targetsPlayersFromMob() || living(caster) instanceof org.bukkit.entity.Enemy)
                && bridge.available(skill, caster, target);
    }

    @Override
    public double attribute(UUID actor, String key) {
        return bridge.attribute(actor, key, this::localAttribute);
    }

    private double localAttribute(UUID actor, String key) {
        Double base = DamagePipeline.DEFAULTS.get(key);
        if (base != null) return base;
        var entity = living(actor);
        if (entity == null) throw new IllegalArgumentException("角色已失效");
        if (key.equals("health")) return entity.getHealth();
        Attribute attribute = switch (key) {
            case "attack" -> Attribute.ATTACK_DAMAGE;
            case "max_health" -> Attribute.MAX_HEALTH;
            case "armor" -> Attribute.ARMOR;
            default -> throw new IllegalArgumentException("未知属性 " + key);
        };
        var instance = entity.getAttribute(attribute);
        return instance == null ? 0 : instance.getValue();
    }

    @Override
    public DamagePipeline damagePipeline(Attributes attributes) {
        return bridge.pipeline(attributes, this::damage);
    }

    @Override
    public void heal(UUID source, UUID recipient, double amount) {
        var caster = living(source);
        var entity = living(recipient);
        if (caster == null || entity == null || caster.getWorld() != entity.getWorld()) return;
        if (!Double.isFinite(amount) || amount > Float.MAX_VALUE || amount <= 0)
            throw new IllegalArgumentException("治疗超出范围");
        var feedback = numbers();
        double before = feedback == null ? 0 : entity.getHealth();
        entity.heal(amount);
        if (feedback != null) feedback.heal(entity, entity.getHealth() - before);
    }

    @Override
    public DamageResult damage(DamageRequest request) {
        var caster = living(request.caster());
        if (!(server.getEntity(request.target()) instanceof LivingEntity victim) || !validDamage(caster, victim, request))
            return DamageResult.unknown();
        skillDamageDepth++;
        try {
            var feedback = numbers();
            double shield = feedback == null ? 0 : victim.getAbsorptionAmount();
            var result = commit(request, caster, victim);
            if (Boolean.getBoolean("tickstage.traceCombat")) Logger.getLogger("TickstageSkill").info("hit_check tick="
                    + org.bukkit.Bukkit.getCurrentTick()+" skill="+request.skillId()+" from="+request.caster()+" to="+request.target()
                    +" outcome="+result.outcome()+" amount="+(Double.isFinite(result.healthLost()) ? result.healthLost() : 0)+" crit="+request.critical());
            if (feedback != null) feedback.damage(victim, request, result, shield - victim.getAbsorptionAmount());
            return result;
        } finally {
            skillDamageDepth--;
        }
    }

    private DamageResult commit(DamageRequest request, LivingEntity caster, LivingEntity victim) {
        var watch = bridge.watch();
        if (bridge.delegated()) {
            var receipt = bridge.submit(request);
            watch.delegated(request, receipt);
            return receipt;
        }
        if (request.amount() > Float.MAX_VALUE) throw new IllegalArgumentException("伤害超过游戏数值范围");
        double before = victim.getHealth();
        var scope = watch.begin(request, victim);
        DamageResult raw = null;
        try {
            if (request.type().equals("magic")) {
                var source = DamageSource.builder(DamageType.MAGIC)
                        .withCausingEntity(caster).withDirectEntity(caster).build();
                victim.damage(request.amount(), source);
            } else {
                victim.damage(request.amount(), caster);
            }
            double loss = before - victim.getHealth();
            raw = loss > 0 ? new DamageResult(DamageResult.Outcome.APPLIED, loss) : DamageResult.unknown();
        } finally {
            raw = watch.end(scope, victim, raw);
        }
        return raw;
    }

    @Override public Optional<GroundPoint> impactPoint(UUID caster, Vec3 position) {
        var source = living(caster);
        if (source == null) return Optional.empty();
        var hit = new GroundPoint(source.getWorld().getUID(), position, source.getLocation().getYaw());
        return PaperGround.active(source, hit) ? Optional.of(hit) : Optional.empty();
    }

    @Override public Optional<GroundPoint> pickGround(UUID caster, double range) {
        return PaperGround.pick(living(caster), range);
    }

    @Override public boolean canReachGround(UUID caster, GroundPoint point, double range) {
        return PaperGround.reachable(living(caster), point, range);
    }

    @Override public boolean pointActive(UUID caster, GroundPoint point) {
        return PaperGround.active(living(caster), point);
    }

    private Location origin(UUID center, GroundPoint point, Aim aim) {
        var source = living(center);
        if (source == null || point != null && !PaperGround.active(source, point)) return null;
        if (point == null && aim == null) return source.getLocation();
        var pos = point == null ? aim.origin() : point.position();
        return new Location(source.getWorld(), pos.x(), pos.y() - (point == null ? source.getEyeHeight() : 0), pos.z());
    }

    @Override public AreaVisual warning(UUID caster, GroundPoint point, Aim aim, AreaShape shape, int ticks) {
        var center = origin(caster, point, aim);
        if (center == null) return null;
        return effects.outline(center, point == null && aim == null ? living(caster) : null,
                shape, aim == null ? new Vec3(0, 0, 1) : aim.direction(), ticks, true, false);
    }

    @Override public AreaVisual boundary(UUID caster, UUID center, GroundPoint point,
                                         ZoneSpec spec) {
        var at = origin(center, point, null);
        if (at == null) return null;
        return effects.outline(at, point == null ? living(center) : null, spec.shape(), null,
                spec.durationTicks(), spec.target().hostile(), true);
    }

    @Override public void areaImpact(UUID caster, UUID center, UUID target, GroundPoint point, Aim aim, Action.Area area) {
        if (!area.target().hostile() || area.effects().stream().noneMatch(Action.Damage.class::isInstance)) return;
        var at = origin(center, point, aim);
        if (at == null) return;
        var palette = area.shape() instanceof AreaShape.Sector ? ParticleShape.WIND : ParticleShape.SOLAR;
        for (var action : area.effects()) {
            if (action instanceof Action.Fx fx && ParticleShape.find(fx.id()) != null) {
                palette = ParticleShape.find(fx.id());
                break;
            }
        }
        Vec3 direction = aim == null ? null : aim.direction();
        if (direction == null && area.shape() instanceof AreaShape.Sector) {
            var from = living(caster);
            var to = living(target);
            if (from == null || to == null) return;
            var delta = to.getBoundingBox().getCenter().subtract(from.getBoundingBox().getCenter());
            direction = new Vec3(delta.getX(), 0, delta.getZ());
        }
        effects.impact(at, area.shape(), direction, palette);
    }

    @Override public dev.tickstage.skill.core.CombatAnimation combatAnimation(UUID caster, String clip) {
        return models.animation(caster, clip);
    }

    @Override public Optional<Vec3> locator(UUID caster, String name) {
        var at = models.socket(caster, name);
        return at == null ? Optional.empty() : Optional.of(new Vec3(at.getX(), at.getY(), at.getZ()));
    }

    private UUID socketFx(Action.Fx fx, UUID caster, boolean hold) {
        if (fx.asset() instanceof SkillFiles.StudioAsset asset)
            return playback.startMoving(asset.data(), caster, hold, () -> models.socket(caster, fx.locator()));
        var at = models.socket(caster, fx.locator());
        return at == null ? null : pointFx(fx, caster, new GroundPoint(at.getWorld().getUID(),
                new Vec3(at.getX(), at.getY(), at.getZ()), at.getYaw()), hold);
    }

    @Override public UUID flightFx(Action.Fx effect, UUID caster,
            java.util.function.Supplier<dev.tickstage.skill.core.projectile.ProjectileState> sample) {
        if (!(effect.asset() instanceof SkillFiles.StudioAsset asset)) return null;
        var owner = living(caster);
        if (owner == null) return null;
        var world = owner.getWorld();
        return playback.startMoving(asset.data(), caster, true, () -> {
            var state = sample.get();
            if (state == null || !owner.isValid() || owner.isDead() || owner.getWorld() != world) return null;
            var pos = state.position();
            var direction = state.direction();
            var at = new Location(world, pos.x(), pos.y(), pos.z(),
                    (float) Math.toDegrees(Math.atan2(-direction.x(), direction.z())), 0);
            return at.isChunkLoaded() ? at : null;
        });
    }

    @Override public UUID pointFx(Action.Fx effect, UUID caster, GroundPoint point, boolean hold) {
        var source = living(caster);
        if (!PaperGround.active(source, point)) return null;
        var pos = point.position();
        if (effect.asset() instanceof SkillFiles.StudioAsset asset)
            return playback.startAt(asset.data(), caster, point.world(), pos.x(), pos.y(), pos.z(), point.yaw(), hold);
        var shape = ParticleShape.find(effect.id());
        if (shape != null) {
            effects.shape(shape, new Location(source.getWorld(), pos.x(), pos.y(), pos.z()));
            return null;
        }
        switch (effect.id()) {
            case Action.Fx.LIGHTNING -> effects.lightning(source, point.above());
            case Action.Fx.CHIME -> source.getWorld().playSound(new Location(source.getWorld(), pos.x(), pos.y(), pos.z()),
                    org.bukkit.Sound.BLOCK_AMETHYST_BLOCK_CHIME, 1f, 1.6f);
            case Action.Fx.RING -> effects.groundRing(source.getWorld(), pos);
            default -> throw new IllegalArgumentException("未绑定的定点特效 " + effect.id());
        }
        return null;
    }

    @Override
    public UUID startPreparationFx(Action.Fx effect, UUID caster, UUID anchor) {
        if (effect.locator() != null) return socketFx(effect, caster, true);
        if (effect.asset() instanceof SkillFiles.StudioAsset asset) return playback.start(asset.data(), anchor, true);
        return CombatWorld.super.startPreparationFx(effect, caster, anchor);
    }

    @Override
    public void stopPreparationFx(UUID instance) {
        playback.stop(instance);
    }

    @Override public UUID releasedFx(Action.Fx effect, UUID caster, UUID from, UUID target) {
        if (effect.locator() != null) return socketFx(effect, caster, false);
        if (effect.asset() instanceof SkillFiles.StudioAsset asset) return playback.start(asset.data(), target, false);
        fx(effect, caster, from, target);
        return null;
    }

    @Override public boolean fxActive(UUID instance) { return playback.active(instance); }

    @Override
    public void fx(Action.Fx effect, UUID from, UUID target) {
        if (effect.asset() instanceof SkillFiles.StudioAsset asset) playback.play(asset.data(), target);
        else fx(effect.id(), from, target);
    }

    @Override
    public void fx(String id, UUID from, UUID target) {
        if (id.equals(Action.Fx.LIGHTNING)) effects.lightning(from, target);
        else if (id.equals(Action.Fx.CHIME)) {
            if (living(target) instanceof Player player)
                player.playSound(player.getLocation(), org.bukkit.Sound.BLOCK_AMETHYST_BLOCK_CHIME, 1f, 1.6f);
        }
        else if (id.equals(Action.Fx.RING)) effects.guardRing(target);
        else {
            var shape = ParticleShape.find(id);
            if (shape == null) throw new IllegalArgumentException("未绑定的特效 " + id);
            var anchor = living(target);
            if (anchor != null) effects.shape(shape, anchor.getLocation());
        }
    }

    @Override
    public void onError(UUID caster, String skillId, RuntimeException error) {
        logger.log(Level.WARNING, "施法失败 " + skillId + " " + caster, error);
    }
}
