package dev.tickstage.skill.paper;

import dev.tickstage.skill.core.CombatWorld;
import dev.tickstage.skill.core.Action;
import studio.fx.player.format.Playback;
import dev.tickstage.skill.core.DamageRequest;
import dev.tickstage.skill.core.DamageResult;
import dev.tickstage.skill.core.combat.Attributes;
import dev.tickstage.skill.core.combat.DamagePipeline;
import org.bukkit.FluidCollisionMode;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Server;
import org.bukkit.attribute.Attribute;
import org.bukkit.damage.DamageSource;
import org.bukkit.damage.DamageType;
import org.bukkit.entity.Enemy;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;

import java.util.function.BiConsumer;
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
    private final Runnable syncControls;
    private static int skillDamageDepth;

    static boolean skillDamageActive() { return skillDamageDepth > 0; }

    @Override public void movementControlsChanged() { syncControls.run(); }

    private final PaperEffects effects;
    private final BiConsumer<Playback, UUID> playback;
    private final Server server;
    private final Logger logger;
    private final PaperAreas areas;

    PaperCombatWorld(Server server, Logger logger, CombatBridge bridge, PaperEffects effects,
                     BiConsumer<Playback, UUID> playback, Runnable syncControls) {
        this.syncControls = syncControls;
        this.playback = playback;
        this.effects = effects;
        this.bridge = bridge;
        this.server = server;
        this.logger = logger;
        areas = new PaperAreas(server, this);
    }

    @Override
    public PaperMotion motionWorld() { return new PaperMotion(server, this); }

    @Override
    public PaperAreas areas() { return areas; }

    @Override
    public PaperProjectiles projectileWorld() { return new PaperProjectiles(server, this, effects); }

    static LivingEntity aim(LivingEntity caster, double range) {
        Location eye = caster.getEyeLocation();
        var hit = caster.getWorld().rayTrace(eye, eye.getDirection(), range,
                FluidCollisionMode.NEVER, true, 0.15,
                entity -> entity instanceof Enemy && entity != caster && usable(entity));
        return hit != null && hit.getHitEntity() instanceof Enemy enemy ? enemy : null;
    }

    private static boolean usable(Entity entity) {
        return entity.isValid() && !entity.isDead() && (!(entity instanceof Player player)
                || (player.isOnline() && player.getGameMode() != GameMode.SPECTATOR));
    }

    private LivingEntity living(UUID id) {
        return server.getEntity(id) instanceof LivingEntity entity && usable(entity) ? entity : null;
    }

    @Override
    public boolean active(UUID actor) {
        return living(actor) != null;
    }

    static boolean permitted(LivingEntity caster, LivingEntity target) {
        if (caster == null || target == null || caster.equals(target) || caster.getWorld() != target.getWorld()
                || target.isInvulnerable()) return false;
        if (target instanceof Player player) {
            return player.getGameMode() != GameMode.CREATIVE && player.getWorld().getPVP()
                    && (!(caster instanceof Player source) || source.hasPermission(TickstageSkillPlugin.ADMIN));
        }
        return target instanceof Enemy;
    }

    @Override
    public boolean canTarget(UUID caster, UUID from, UUID target, double range) {
        var source = living(caster);
        var origin = from.equals(caster) ? source : living(from);
        var victim = living(target);
        return permitted(source, victim) && origin != null && origin.getWorld() == victim.getWorld()
                && origin.getLocation().distanceSquared(victim.getLocation()) <= range * range
                && origin.hasLineOfSight(victim);
    }

    @Override
    public Optional<UUID> nearestEnemy(UUID caster, UUID from, double radius, Set<UUID> excluded) {
        var origin = living(from);
        var source = living(caster);
        if (origin == null || source == null || source.getWorld() != origin.getWorld()) return Optional.empty();
        Location center = origin.getLocation();
        UUID best = null;
        double distance = radius * radius;
        for (var enemy : origin.getWorld().getNearbyLivingEntities(center, radius, e -> e instanceof Enemy)) {
            UUID id = enemy.getUniqueId();
            if (excluded.contains(id) || !usable(enemy) || !permitted(source, enemy)) continue;
            double d = center.distanceSquared(enemy.getLocation());
            if (d > distance || (d == distance && best != null && id.compareTo(best) >= 0)) continue;
            if (!origin.hasLineOfSight(enemy)) continue;
            distance = d;
            best = id;
        }
        return Optional.ofNullable(best);
    }

    @Override
    public boolean combatAvailable() { return bridge.available(); }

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
        entity.heal(amount);
    }

    @Override
    public DamageResult damage(DamageRequest request) {
        var caster = living(request.caster());
        var victim = living(request.target());
        if (!permitted(caster, victim)) return DamageResult.unknown();
        skillDamageDepth++;
        try {
            return commit(request, caster, victim);
        } finally {
            skillDamageDepth--;
        }
    }

    private DamageResult commit(DamageRequest request, LivingEntity caster, LivingEntity victim) {
        if (bridge.delegated()) return bridge.submit(request);
        if (request.amount() > Float.MAX_VALUE) throw new IllegalArgumentException("伤害超过游戏数值范围");
        double before = victim.getHealth();
        if (request.type().equals("magic")) {
            var source = DamageSource.builder(DamageType.MAGIC)
                    .withCausingEntity(caster).withDirectEntity(caster).build();
            victim.damage(request.amount(), source);
        } else {
            victim.damage(request.amount(), caster);
        }
        // A zero delta can also mean absorption, invulnerability frames, or event cancellation.
        double loss = before - victim.getHealth();
        return loss > 0 ? new DamageResult(DamageResult.Outcome.APPLIED, loss) : DamageResult.unknown();
    }

    @Override
    public void fx(Action.Fx effect, UUID from, UUID target) {
        if (effect.asset() instanceof SkillFiles.StudioAsset asset) playback.accept(asset.data(), target);
        else fx(effect.id(), from, target);
    }

    @Override
    public void fx(String id, UUID from, UUID target) {
        if (id.equals("lightning_arc")) effects.lightning(from, target);
        else throw new IllegalArgumentException("未绑定的特效 " + id);
    }

    @Override
    public void onError(UUID caster, String skillId, RuntimeException error) {
        logger.log(Level.WARNING, "施法失败 " + skillId + " " + caster, error);
    }
}
