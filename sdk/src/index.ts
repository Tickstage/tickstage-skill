import { orderPacks } from "./packs.ts";
import { checkWrite, command, spawn } from "./objects.ts";
import { defineBindings, defineCombo } from "./combo.ts";
import { definePassives, defineResources, defineStatus } from "./definitions.ts";
import { checkExtension } from "./extension.ts";
import { checkDefinition, checkReference, checkScope, localDefinition, type Scope } from "./fragment.ts";
import { checkFxId, checkPackReferences, identifier } from "./validation.ts";
import type { Condition, Formula } from "./condition.ts";
import type {
  Action, Area, AreaTarget, Chain, Combo, Cue, DamageOptions, Duration, Fragment, Fx, FxAnchor, Immediate, InputBinding, Motion, Passive,
  Projectile, RepeatEffect, ResourceChange, Resources, Skill, SkillPack, NamedSkillPack, StatusDefinition, StatusRef, Target, TimelineEffect, Zone,
} from "./types.ts";

export { and, balance, compare, not, or, param, stacks, type Comparison, type Condition, type Formula } from "./condition.ts";
export { createExtensionFactory, extension } from "./extension.ts";
export { add, command, set, spawn, objectAdd, objectSet, objectWhen, type FlightState } from "./objects.ts";
export { studioTrack, type StudioCue } from "./studio.ts";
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
  "id", "name", "maxLevel", "target", "cast", "charge", "recovery", "cooldown", "cost", "release", "marks", "fragments",
] satisfies (keyof Skill)[]);

function checkedSkill(skill: Skill, shared?: ReadonlyMap<string, Fragment>): Skill {
  const { maxLevel = 1, target } = skill;
  for (const key of Object.keys(skill)) {
    if (!skillFields.has(key)) throw new RangeError("Unknown skill field " + key);
  }
  if (target !== undefined && target !== "self" && target !== "aim" && target !== "point") {
    if (typeof target !== "object" || target === null || Array.isArray(target) ||
        Object.keys(target).some(key => key !== "type" && key !== "range") ||
        (target.type !== undefined && target.type !== "enemy" && target.type !== "ally" && target.type !== "point")) {
      throw new TypeError("Expected skill target self, aim, point or a mapping with type enemy, ally or point and optional range");
    }
    if (target.range !== undefined && (!Number.isFinite(target.range) || target.range <= 0 || target.range > 64)) {
      throw new RangeError("Expected skill target range in (0, 64]");
    }
  }
  if (!Number.isInteger(maxLevel) || maxLevel < 1 || maxLevel > 1000) {
    throw new RangeError("Expected maxLevel to be an integer in [1,1000]");
  }
  if (!skill.release.length) throw new RangeError("Expected non-empty release");
  checkOrdinaryFx(skill.cast?.fx);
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

/** Defaults to the caster. Use "target" for the selected ally or each recipient of an area or zone. */
export function heal(amount: Formula, target?: Target): Immediate {
  return { heal: target === undefined ? amount : { amount, target } };
}

function checkOrdinaryFx(effect?: Fx) {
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

/** In an aim skill, dash along the horizontal projection of the caster's view. */
export function dash(spec: Motion) {
  return { dash: motion(spec) };
}

export function knockback(spec: Motion) {
  return { knockback: motion(spec) };
}

export function pull(spec: Motion) {
  return { pull: motion(spec) };
}

function checkProjectile({ yaw, pitch }: Projectile) {
  if (yaw !== undefined && (!Number.isFinite(yaw) || Math.abs(yaw) > 180)) {
    throw new RangeError("Expected projectile yaw in [-180, 180]");
  }
  if (pitch !== undefined && (!Number.isFinite(pitch) || Math.abs(pitch) > 90)) {
    throw new RangeError("Expected projectile pitch in [-90, 90]");
  }
}

// Literal actions can bypass the builder. Java checks targeting after expanding fragments.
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
    else if ("area" in action) {
      checkPointShape(action.area);
      nested(action.area.effects);
    } else if ("chain" in action) nested(action.chain.effects);
    else if ("zone" in action) {
      checkZone(action.zone);
      const { onEnter, onPulse, onExit, onExpire } = action.zone;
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

function checkPointShape({ at, shape }: Area | Zone) {
  if (at === "point" && shape !== undefined && shape !== "sphere" && shape !== "cylinder" && shape !== "box") {
    throw new RangeError("Expected sphere, cylinder or box at a point");
  }
}

function checkAreaTarget(target?: AreaTarget) {
  if (target !== undefined && target !== "enemies" && target !== "allies" && target !== "party") {
    throw new RangeError("Expected area target enemies, allies or party");
  }
}

export function area(spec: Area) {
  checkAreaTarget(spec.target);
  checkPointShape(spec);
  return { area: spec };
}

function checkZone(spec: Zone) {
  checkAreaTarget(spec.target);
  checkPointShape(spec);
  if (spec.key !== undefined) identifier(spec.key);
  if (Object.hasOwn(spec, "fx")) {
    if (typeof spec.fx !== "string") throw new TypeError("Expected zone.fx to be an effect identifier");
    checkFxId(spec.fx, "zone");
  }
  const groups = [spec.onEnter, spec.onPulse, spec.onExit, spec.onExpire];
  if (!groups.some(Boolean) || groups.some(group => group && (group.length === 0 || group.length > 16))) {
    throw new RangeError("Expected at least one zone event with 1..16 effects per event");
  }
}

export function zone(spec: Zone) {
  checkZone(spec);
  return { zone: spec };
}

/**
 * End the caster's keyed zone silently, or resample targets and run only its onExpire effects.
 * As the first release action, a missing zone prevents payment and cooldown.
 */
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

/** Flatten reusable action groups without changing their order or mutating the inputs. */
export function sequence(...groups: (Action | readonly Action[])[]): Action[] {
  return groups.flat();
}

/** JSON is a YAML subset. The Java compiler remains the authority for game rules and references. */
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

/** Produce immutable, portable relative paths and YAML-compatible file contents without I/O. */
export function compilePack(pack: SkillPack): Readonly<Record<string, string>> {
  if (!Array.isArray(pack.skills) || !pack.skills.length) throw new RangeError("Expected at least one skill");
  return packFiles(pack);
}

// Named packs may contain only shared resources or templates.
function packFiles(pack: SkillPack): Readonly<Record<string, string>> {
  const files: Record<string, string> = {};
  function add<T extends { id: string }>(directory: string, entries: readonly T[], render: (entry: T) => string) {
    for (const entry of entries) {
      const id = entry.id;
      identifier(id);
      // '~' is not legal in an id. Prefix Windows device stems, including names like con.foo.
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

/** Export a complete, portable TickstageSkill root without writing to disk. */
export function compilePacks(packs: readonly NamedSkillPack[]): Readonly<Record<string, string>> {
  const files: Record<string, string> = {};
  for (const pack of orderPacks(packs)) {
    const { id, namespaces, depends, displays } = pack;
    const root = "packs/" + id + "/";
    files[root + "pack.yml"] = encode({ id, namespaces, depends });
    if (displays !== undefined) files[root + "displays.yml"] = encode(displays);
    for (const [path, body] of Object.entries(packFiles(pack))) files[root + path] = body;
  }
  return Object.freeze(files);
}
