import { orderPacks } from "./packs.ts";
import { checkWrite, command, spawn } from "./objects.ts";
import { defineBindings, defineCombo } from "./combo.ts";
import { definePassives, defineResources, defineStatus } from "./definitions.ts";
import { checkExtension } from "./extension.ts";
import { checkDefinition, checkReference, checkScope, localDefinition, type Scope } from "./fragment.ts";
import { areaSorts, areaTargets, checkFxId, checkPackReferences, identifier, volumes } from "./validation.ts";
import type { Condition, Formula } from "./condition.ts";
import type {
  Action, Area, Chain, Combo, Cue, DamageOptions, Duration, Fragment, Fx, FxAnchor, Immediate, InputBinding, Motion, Passive,
  Projectile, RepeatEffect, ResourceChange, Resources, Skill, SkillPack, NamedSkillPack, StatusDefinition, StatusRef, Target, Telegraph, TimelineEffect, Zone,
} from "./types.ts";

export const VERSION = "1.0.0-beta.1";

export { and, balance, compare, inZone, not, or, param, stacks, type Comparison, type Condition, type Formula } from "./condition.ts";
export { createExtensionFactory, extension } from "./extension.ts";
export { add, command, set, spawn, objectAdd, objectSet, objectWhen, type FlightState } from "./objects.ts";
export { objectGroup, type GroupSkill, type ObjectGroupSpec } from "./group.ts";
export { motionPath, type MotionSegment } from "./motion-path.ts";
export { mechanismCatalog, type Mechanism, type Parameter } from "./catalog.ts";
export { call, use } from "./fragment.ts";
export * from "./combo.ts";
export * from "./definitions.ts";
export type * from "./types.ts";

export function defineSkill(skill: Skill): Skill {
  return checkedSkill(skill);
}

const skillFields = new Set<string>([
  "id", "name", "maxLevel", "target", "cast", "charge", "context", "recovery", "cooldown", "cost", "release", "marks", "fragments",
] satisfies (keyof Skill)[]);

function checkedSkill(skill: Skill, shared?: ReadonlyMap<string, Fragment>): Skill {
  const { maxLevel = 1, target } = skill;
  for (const key of Object.keys(skill)) {
    if (!skillFields.has(key)) throw new RangeError("Unknown skill field " + key);
  }
  if (target !== undefined && target !== "self" && target !== "aim" && target !== "point") {
    if (typeof target !== "object" || target === null || Array.isArray(target) ||
        Object.keys(target).some(key => key !== "type" && key !== "range") ||
        (target.type !== undefined && target.type !== "enemy" && target.type !== "mob_player" && target.type !== "ally" && target.type !== "point")) {
      throw new TypeError("Expected skill target self, aim, point or a mapping with type enemy, mob_player, ally or point and optional range");
    }
    if (target.range !== undefined && (!Number.isFinite(target.range) || target.range <= 0 || target.range > 64)) {
      throw new RangeError("Expected skill target range in (0, 64]");
    }
  }
  if (!Number.isInteger(maxLevel) || maxLevel < 1 || maxLevel > 1000) {
    throw new RangeError("Expected maxLevel to be an integer in [1,1000]");
  }
  if (!skill.release.length) throw new RangeError("Expected non-empty release");
  if (skill.cast?.animation !== undefined) {
    modelName(skill.cast.animation);
    if (skill.cast.duration !== undefined || skill.charge !== undefined || skill.recovery !== undefined)
      throw new RangeError("Animation replaces duration, charge and recovery");
    if (skill.release.some(a => "delay" in a || "repeat" in a || "chain" in a || "timeline" in a))
      throw new RangeError("Animated casts use clip markers");
  }
  const point = target === "point" || typeof target === "object" && target.type === "point";
  for (const action of skill.release) {
    if (!("projectile" in action)) continue;
    const p = action.projectile;
    if (!point && (p.arcHeight || p.aimHeight)) throw new RangeError("Expected point projectile");
    if (p.carry && (!skill.cast?.animation || !point || skill.release.length !== 1))
      throw new RangeError("Expected a single animated point projectile");
    if (point && (p.turnRate || p.arcHeight && (p.yaw || p.pitch))) throw new RangeError("Invalid point trajectory");
  }
  checkOrdinaryFx(skill.cast?.fx, "caster");
  const locals = skill.fragments ?? {};
  for (const [id, value] of Object.entries(locals)) {
    identifier(id);
    const fragment = localDefinition(value);
    checkDefinition(fragment, !Array.isArray(value));
    checkActions(fragment.effects, { locals, shared, params: fragment.params });
  }
  checkActions(skill.release, { locals, shared }, true);
  return skill;
}

export function defineFragment<const F extends Fragment>(fragment: F): F {
  checkFragment(fragment);
  return fragment;
}

function checkFragment(fragment: Fragment, shared?: ReadonlyMap<string, Fragment>) {
  identifier(fragment.id);
  checkDefinition(fragment);
  checkActions(fragment.effects, { shared, params: fragment.params });
}

export function damage(amount: Formula, options?: string | DamageOptions): Immediate {
  if (options === undefined) return { damage: amount };
  if (typeof options === "string") return { damage: { amount, type: options } };
  const ratio = options.lifeSteal;
  if (ratio !== undefined && !(ratio >= 0 && ratio <= 1)) throw new RangeError("Expected lifeSteal in [0,1]");
  return { damage: { amount, ...options } };
}

export function heal(amount: Formula, target?: Target): Immediate {
  return { heal: target === undefined ? amount : { amount, target } };
}

function modelName(name: string) {
  if (!/^[a-zA-Z0-9_][a-zA-Z0-9_.-]{0,95}$/.test(name)) throw new RangeError("Invalid model name");
}

function checkOrdinaryFx(effect?: Fx, fallback: FxAnchor = "target") {
  if (typeof effect === "object" && effect.locator !== undefined) {
    modelName(effect.locator);
    if ((effect.at ?? fallback) !== "caster") throw new RangeError("Locator FX requires at: caster");
  }
  if (effect !== undefined) checkFxId(typeof effect === "string" ? effect : effect.id, "action");
}

export function fx(id: string, at?: FxAnchor): Immediate {
  checkOrdinaryFx(id);
  return { fx: at === undefined ? id : { id, at } };
}

export function resource(change: ResourceChange): Immediate {
  return { resource: change };
}

export function status(value: string | (StatusRef & { stacks?: number })): Immediate {
  return { status: value };
}

export function removeStatus(value: string | StatusRef): Immediate {
  return { removeStatus: value };
}

export function when(condition: Condition, then: readonly Immediate[], otherwise?: readonly Immediate[]): Immediate {
  if (!then.length || otherwise?.length === 0) throw new RangeError("Expected non-empty branch");
  return otherwise ? { if: condition, then, else: otherwise } : { if: condition, then };
}

export function delay(duration: Duration) {
  return { delay: duration };
}

function motion(spec: Motion): Motion {
  const distance = typeof spec === "number" ? spec : spec.distance;
  if (!(distance > 0 && distance <= 32)) throw new RangeError("Expected motion distance in (0, 32]");
  return spec;
}

export function dash(spec: Motion) {
  return { dash: motion(spec) };
}

export function knockback(spec: Motion) {
  return { knockback: motion(spec) };
}

export function pull(spec: Motion) {
  return { pull: motion(spec) };
}

function checkProjectile(spec: Projectile) {
  const { yaw, pitch, target, onHit, arcHeight = 0, aimHeight = 0 } = spec;
  if (spec.locator !== undefined) modelName(spec.locator);
  if (spec.hitGroup !== undefined) identifier(spec.hitGroup);
  if (spec.flightFx !== undefined) {
    checkFxId(spec.flightFx, "action");
    checkFxId(spec.flightFx, "zone");
  }
  if (spec.carry && (!spec.locator || !spec.flightFx)) throw new RangeError("carry requires locator and flightFx");
  if (!(arcHeight >= 0 && arcHeight <= 16 && aimHeight >= 0 && aimHeight <= 8))
    throw new RangeError("Invalid arcHeight or aimHeight");
  if (spec.impactBlocks && spec.pierce) throw new RangeError("Block impacts stop on first contact");
  if (!onHit.length || onHit.length > 16) throw new RangeError("Expected 1..16 impact effects");
  for (const action of onHit) {
    const spatial = "area" in action ? action.area : "zone" in action ? action.zone : undefined;
    if (spec.impactBlocks && !spatial && !("fx" in action && typeof action.fx === "object" && action.fx.at === "point"))
      throw new RangeError("Block impact requires point actions");
    if (spatial && spatial.at !== "point") throw new RangeError("Expected at: point on impact");
  }
  if (target !== undefined && target !== "mob_players") throw new RangeError("Expected mob_players projectile");
  if (yaw !== undefined && (!Number.isFinite(yaw) || Math.abs(yaw) > 180)) {
    throw new RangeError("Expected projectile yaw in [-180, 180]");
  }
  if (pitch !== undefined && (!Number.isFinite(pitch) || Math.abs(pitch) > 90)) {
    throw new RangeError("Expected projectile pitch in [-90, 90]");
  }
}

function checkActions(actions: readonly Action[], scope: Scope, release = false) {
  let canControl = true;
  const nested = (children: readonly Action[]) => checkActions(children, scope);
  for (const action of actions) {
    if ("spawn" in action || "command" in action || "set" in action || "add" in action) {
      if (!release) throw new RangeError("Object and variable actions require top-level release");
      if (Object.keys(action).length !== 1) throw new RangeError("Expected one action");
      if ("set" in action || "add" in action) {
        checkWrite("set" in action ? action.set : action.add);
        continue;
      }
      if (!canControl) throw new RangeError("Only one spawn or command may precede other non-variable actions");
      if ("spawn" in action) spawn(action.spawn);
      else command(action.command);
      canControl = false;
      continue;
    }
    canControl = false;
    if ("fx" in action) checkOrdinaryFx(action.fx);
    else if ("use" in action) checkReference(action.use, false, scope);
    else if ("call" in action) checkReference(action.call, true, scope);
    else if ("extension" in action) {
      checkExtension(action.extension);
      for (const value of Object.values(action.extension.args ?? {})) checkScope(value, scope.params);
    } else if ("projectile" in action) {
      checkProjectile(action.projectile);
      nested(action.projectile.onHit);
    } else if ("repeat" in action) nested(action.repeat.effects);
    else if ("timeline" in action) for (const cue of action.timeline) nested(cue.effects);
    else if ("telegraph" in action) telegraph(action.telegraph);
    else if ("area" in action) {
      checkSelection(action.area);
      if (action.area.where !== undefined) checkScope(action.area.where, scope.params);
      nested(action.area.effects);
    } else if ("chain" in action) nested(action.chain.effects);
    else if ("zone" in action) {
      checkZone(action.zone);
      if (action.zone.where !== undefined) checkScope(action.zone.where, scope.params);
      const { onEnter, onPulse, onExit, onExpire, onResolve } = action.zone;
      if (onResolve) {
        nested(onResolve.members);
        if (onResolve.otherwise) nested([{ area: onResolve.otherwise }]);
      }
      for (const group of [onEnter, onPulse, onExit, onExpire]) if (group) nested(group);
    } else if ("if" in action) {
      checkScope(action.if, scope.params);
      nested(action.then);
      if (action.else) nested(action.else);
    } else if ("damage" in action) {
      const hit = action.damage;
      checkScope(typeof hit === "object" ? hit.amount : hit, scope.params);
      if (typeof hit === "object" && hit.onDamage) nested(hit.onDamage);
    } else if ("heal" in action) {
      checkScope(typeof action.heal === "object" ? action.heal.amount : action.heal, scope.params);
    }
  }
}

export function projectile(spec: Projectile) {
  checkProjectile(spec);
  return { projectile: spec };
}

function checkSelection({ at, shape, where, sort, target }: Area | Zone) {
  if (target !== undefined && !areaTargets.includes(target)) throw new RangeError("Invalid area target");
  if (sort !== undefined && !areaSorts.includes(sort)) throw new RangeError("Invalid sort");
  if (where !== undefined && (typeof where !== "string" || !where.trim() || where.length > 512)) throw new RangeError("Invalid where");
  if (at === "point" && shape !== undefined && !volumes.includes(shape)) {
    throw new RangeError("Expected sphere, cylinder or box at a point");
  }
}

export function telegraph(spec: Telegraph) {
  if (!(spec.at === "caster" && spec.shape === "sector" && spec.angle > 0 && spec.angle <= 360
      || spec.at === "point" && spec.shape === "cylinder") || !(spec.radius > 0 && spec.radius <= 64
      && spec.height > 0 && spec.height <= 64)) throw new RangeError("Expected caster sector or point cylinder telegraph");
  return { telegraph: spec };
}

export function area<T extends Area>(spec: T) {
  checkSelection(spec);
  return { area: spec };
}

function checkZone(spec: Zone) {
  if (spec.target === "mob_players" && spec.at === "target") throw new RangeError("mob_players zone requires caster or point");
  checkSelection(spec);
  if (spec.key !== undefined) identifier(spec.key);
  if (Object.hasOwn(spec, "fx")) {
    if (typeof spec.fx !== "string") throw new TypeError("Expected zone.fx to be an effect identifier");
    checkFxId(spec.fx, "zone");
  }
  if (spec.onResolve) {
    const { min, members, otherwise } = spec.onResolve;
    if (!Number.isInteger(min) || min < 1 || min > (spec.limit ?? 16) || !members?.length) throw new RangeError("Invalid zone.onResolve");
    if (otherwise && ((otherwise.target ?? "enemies") !== (spec.target ?? "enemies")
        || (otherwise.at ?? "target") !== (spec.at ?? "caster") || !volumes.includes(otherwise.shape ?? "sphere")
        || !otherwise.effects?.length || otherwise.effects.length > 16)) throw new RangeError("Invalid zone.onResolve.otherwise");
  }
  const groups = [spec.onEnter, spec.onPulse, spec.onExit, spec.onExpire, spec.onResolve?.members];
  if (!groups.some(Boolean) || groups.some(group => group && (group.length === 0 || group.length > 16))) {
    throw new RangeError("Expected at least one zone event with 1..16 effects per event");
  }
}

export function zone<T extends Zone>(spec: T) {
  checkZone(spec);
  return { zone: spec };
}

export function endZone(key: string, expire = false) {
  identifier(key);
  if (typeof expire !== "boolean") throw new TypeError("Expected boolean expire");
  return { endZone: expire ? { key, expire } : key };
}

export function repeat(count: number, interval: Duration, effects: readonly RepeatEffect[]) {
  return { repeat: { count, interval, effects } };
}

export function chain(spec: Chain) {
  return { chain: spec };
}

export function at(mark: string, ...effects: TimelineEffect[]): Cue {
  return { at: mark, effects };
}

export function timeline(...cues: Cue[]) {
  return { timeline: cues };
}

export function sequence(...groups: (Action | readonly Action[])[]): Action[] {
  return groups.flat();
}

export function serialize(definition: Skill | Combo): string {
  return encode("steps" in definition ? defineCombo(definition) : defineSkill(definition));
}

export function serializeBindings(bindings: readonly InputBinding[]): string {
  return encode(defineBindings(bindings));
}

export function serializeStatus(definition: StatusDefinition): string {
  return encode(defineStatus(definition));
}

export function serializeResources(resources: Resources): string {
  return encode(defineResources(resources));
}

export function serializePassives(passives: readonly Passive[]): string {
  return encode(definePassives(passives));
}

export function serializeFragment(fragment: Fragment): string {
  return encode(defineFragment(fragment));
}

function encode(document: object): string {
  const json = JSON.stringify(document, (_key, value) => {
    if (typeof value === "number" && (!Number.isFinite(value) || /e/i.test(String(value)))) {
      throw new RangeError("Expected a finite decimal without exponent");
    }
    return value;
  }, 2) + "\n";
  if ([...json].length > 65_536) throw new RangeError("Document exceeds 65536 code points");
  return json;
}

export function compilePack(pack: SkillPack): Readonly<Record<string, string>> {
  if (!Array.isArray(pack.skills) || !pack.skills.length) throw new RangeError("Expected at least one skill");
  return packFiles(pack);
}

function packFiles(pack: SkillPack): Readonly<Record<string, string>> {
  const files: Record<string, string> = {};
  function add<T extends { id: string }>(directory: string, entries: readonly T[], render: (entry: T) => string) {
    for (const entry of entries) {
      const id = entry.id;
      identifier(id);
      const stem = id.replace(":", "~");
      const prefix = /^(?:con|prn|aux|nul|com[1-9]|lpt[1-9])(?:\.|$)/.test(stem) ? "~" : "";
      const path = directory + "/" + prefix + stem + ".yml";
      if (Object.hasOwn(files, path)) throw new RangeError("Duplicate id in " + directory + ": " + id);
      files[path] = render(entry);
    }
  }
  const shared = new Map(pack.fragments?.map(fragment => [fragment.id, fragment]));
  add("skills", pack.skills, skill => encode(checkedSkill(skill, shared)));
  add("statuses", pack.statuses ?? [], serializeStatus);
  add("fragments", pack.fragments ?? [], fragment => {
    checkFragment(fragment, shared);
    return encode(fragment);
  });
  add("combos", pack.combos ?? [], serialize);
  if (pack.resources && Object.keys(pack.resources).length) files["resources.yml"] = serializeResources(pack.resources);
  if (pack.passives !== undefined) files["passives.yml"] = serializePassives(pack.passives);
  if (pack.bindings !== undefined) files["bindings.yml"] = serializeBindings(pack.bindings);
  checkPackReferences(pack);
  return Object.freeze(files);
}

export function compilePacks(packs: readonly NamedSkillPack[]): Readonly<Record<string, string>> {
  const files: Record<string, string> = {};
  for (const pack of orderPacks(packs)) {
    const { id, namespaces, depends, displays } = pack;
    const root = "packs/" + id + "/";
    files[root + "pack.yml"] = encode({ id, namespaces, depends, "api-only": pack.apiOnly });
    if (displays !== undefined) files[root + "displays.yml"] = encode(displays);
    for (const [path, body] of Object.entries(packFiles(pack))) files[root + path] = body;
  }
  return Object.freeze(files);
}
