import type { Condition, Formula } from "./condition.ts";

export type Duration = `${number}t` | `${number}s` | `${number}m`;
export type Target = "caster" | "target";
export type FxAnchor = Target | "origin" | "point";
export type Fx = string | { id: string; at?: FxAnchor };
export type StatusRef = { id: string; target?: Target };
export type ResourceChange = StatusRef & (
  | { add: number; consume?: never }
  | { consume: number; add?: never }
);

export interface DamageOptions {
  type?: string;
  lifeSteal?: number;
  onDamage?: readonly Immediate[];
}

export type Motion = number | {
  distance: number;
  duration?: Duration;
  easing?: "linear" | "easeIn" | "easeOut" | "easeInOut";
};

/** A namespaced action supplied by a server plugin. Up to 16 distinct arguments and options combined. */
export interface Extension {
  id: `${string}:${string}`;
  /** Signed formulas evaluated when the action runs. */
  args?: Readonly<Record<string, Formula>>;
  /** Literal strings passed to the plugin without formula evaluation. */
  options?: Readonly<Record<string, string>>;
}

export type FragmentParams = Readonly<Record<string, Formula | "required">>;
export type FragmentArgs = Readonly<Record<string, Formula>>;
export type FragmentRef = string | { id: string; args?: FragmentArgs };

export type Immediate =
  | { extension: Extension }
  | { knockback: Motion }
  | { pull: Motion }
  | { call: FragmentRef }
  | { use: FragmentRef }
  | { damage: Formula | ({ amount: Formula } & DamageOptions) }
  | { heal: Formula | { amount: Formula; target?: Target } }
  | { fx: Fx }
  | { resource: ResourceChange }
  | { status: string | (StatusRef & { stacks?: number }) }
  | { removeStatus: string | StatusRef }
  | { if: Condition; then: readonly Immediate[]; else?: readonly Immediate[] };

export interface Projectile {
  speed: number;
  range: number;
  lifetime?: Duration;
  /** Tracking requires an entity target. Aim shots accept only zero. */
  turnRate?: number;
  /** Offset in degrees from -180 to 180. Positive turns right. Nonzero requires target "aim". */
  yaw?: number;
  /** Offset in degrees from -90 to 90. Positive tilts down. Nonzero requires target "aim". */
  pitch?: number;
  radius?: number;
  pierce?: number;
  onHit: readonly Immediate[];
}

export type ZoneShape =
  | { shape?: "sphere"; radius: number }
  | { shape: "cylinder"; radius: number; height: number }
  | { shape: "box"; width: number; height: number; depth: number };

type DirectionalShape =
  | { shape: "sector"; radius: number; height: number; angle: number }
  | { shape: "cone" | "capsule"; length: number; radius: number };

export type Shape = ZoneShape | DirectionalShape;

/** Default enemies. Allies exclude the caster, party includes the caster. */
export type AreaTarget = "enemies" | "allies" | "party";

interface AreaSelection {
  /** Position of the search center, independent of who receives the effects. */
  at?: Target | "point";
  target?: AreaTarget;
  limit?: number;
  sight?: boolean;
}

/** Aim requires at: "caster". Point requires at: "point" and a sphere, cylinder or box. */
export type Area = (ZoneShape | (DirectionalShape & { at?: Target })) & AreaSelection & {
  effects: readonly Immediate[];
};

type ZoneEvent = "onEnter" | "onPulse" | "onExit" | "onExpire";
type ZoneEffects = {
  [K in ZoneEvent]: Record<K, readonly Immediate[]> & Partial<Record<ZoneEvent, readonly Immediate[]>>
}[ZoneEvent];

export type Zone = ZoneShape & ZoneEffects & AreaSelection & {
  key?: string;
  /** Display tickstage:boundary or a Studio effect at the zone center for its lifetime. */
  fx?: string;
  duration: Duration;
  interval: Duration;
};

export type RepeatEffect = Immediate | { projectile: Projectile };
export type TimelineEffect = RepeatEffect | { area: Area } | { dash: Motion };
export type Cue = { at: string; effects: readonly TimelineEffect[] };
export type Chain = { maxTargets: number; radius: number; interval: Duration; effects: readonly Immediate[] };
/** Local offsets in blocks: right, up, forward. */
export type ObjectOffset = readonly [number, number, number];

/** The destination key owns the easing and both absolute cubic control points. */
export type ObjectKeyframe = {
  tick: number;
  local: ObjectOffset;
  easing?: "linear" | "easeIn" | "easeOut" | "easeInOut";
} & (
  | { c1: ObjectOffset; c2: ObjectOffset }
  | { c1?: never; c2?: never }
);

/** Local formation in blocks. Columns fill each row before moving up to the next. */
export interface ObjectFormation {
  columns: number;
  spacing: number;
  rowHeight: number;
  height: number;
  forward: number;
  arc: number;
  /** Blend duration in ticks. */
  duration: number;
}

/** Distances in blocks, speed in blocks/tick, spin in degrees/tick, stagger in ticks. */
export interface ObjectMotion {
  formation?: ObjectFormation;
  /** Starting offsets from formation entry, after the previous transition completes. */
  stages?: readonly { tick: number; formation: ObjectFormation }[];
  /** Time to align with the target before the first launch, in ticks. */
  aimTicks?: number;
  /** Blocks per tick squared. */
  acceleration?: number;
  /** Maximum change in heading in degrees per tick. */
  turn?: number;
  /** Contact point offset along the forward axis, in blocks. */
  tip?: number;
  /** 2..64 frames from tick zero. Equal first and last positions loop, otherwise hold. */
  path?: readonly ObjectKeyframe[];
  radius: number;
  height: number;
  spin: number;
  speed: number;
  range: number;
  collision: number;
  damage: number;
  stagger: number;
}

export type ObjectVariableKey = `var.object.${string}`;
export interface ObjectWrite { key: ObjectVariableKey; value: Formula }
export type ObjectImpact = Immediate | { set: ObjectWrite } | { add: ObjectWrite }
  | { if: Condition; then: readonly ObjectImpact[]; else?: readonly ObjectImpact[] };

export interface ObjectSpawn {
  maxTargets?: number;
  retarget?: boolean;
  /** Runs for each confirmed health loss. Object writes survive until this instance ends. */
  onDamage?: readonly ObjectImpact[];
  motion?: ObjectMotion;
  group: string;
  lifetime: Duration;
  initial: string;
  verbs: Readonly<Record<string, string>>;
  count: number;
}

export interface ObjectCommand {
  group: string;
  verb: string;
}

export type VariableKey = `var.${"cast" | "owner"}.${string}`;
export interface VariableWrite { key: VariableKey; value: Formula }

/** Only legal directly in a skill's release list. */
export type ReleaseControl =
  | { spawn: ObjectSpawn }
  | { command: ObjectCommand }
  | { set: VariableWrite }
  | { add: VariableWrite };

export type Action =
  | ReleaseControl
  | TimelineEffect
  | { timeline: readonly Cue[] }
  | { zone: Zone }
  | { endZone: string | { key: string; expire?: boolean } }
  | { delay: Duration }
  | { repeat: { count: number; interval: Duration; effects: readonly RepeatEffect[] } }
  | { chain: Chain };

/** One named, shared action list per file. */
export interface Fragment {
  id: string;
  params?: FragmentParams;
  effects: readonly Action[];
}

export type LocalFragment = readonly Action[] | { params: FragmentParams; effects: readonly Action[] };

export interface Skill {
  id: string;
  /** Integer from 1 to 1000. The compiler defaults omitted levels to 1. */
  maxLevel?: number;
  name?: string;
  /** Defaults to enemy. Ally selects a teammate, aim uses the view direction, point selects a location. */
  target?: "self" | "aim" | "point" | { type?: "enemy" | "ally" | "point"; range?: number };
  cast?: { duration?: Duration; interruptible?: boolean; fx?: Fx };
  charge?: { min?: Duration; max: Duration; maxScale?: number };
  recovery?: { duration: Duration };
  cooldown?: Duration;
  cost?: Readonly<Record<string, number>>;
  marks?: Readonly<Record<string, Duration>>;
  fragments?: Readonly<Record<string, LocalFragment>>;
  release: readonly Action[];
}

export interface ComboStep {
  skill: string;
  /** Defaults to 15 ticks. */
  window?: Duration;
}

export interface Combo {
  id: string;
  steps: readonly ComboStep[];
}

export type InputBinding = {
  trigger: "right_click" | "left_click" | "sneak_right_click" | "sneak_left_click" | "swap_hand";
  material: string;
} & (
  | { cancel?: boolean; buffer?: never }
  | {
      cancel: true;
      /** Accept input during the last 1..10 ticks of recovery. */
      buffer: Duration;
    }
) & (
  | { skill: string; combo?: never; action?: never }
  | { combo: string; skill?: never; action?: never }
  | { action: "release" | "interrupt"; skill?: never; combo?: never; buffer?: never }
);

export type Control = "root" | "stun" | "silence" | "block_projectiles" | "reflect_projectiles";
export type StatusModifier = { attribute: string } & (
  | { add: number; multiplier?: number }
  | { add?: number; multiplier: number }
);
export type StatusDamage = Formula | { amount: Formula; type?: string };

export interface StatusDefinition {
  id: string;
  duration: Duration;
  maxStacks?: number;
  refresh?: "reset" | "keep" | "extend";
  controls?: readonly Control[];
  modifiers?: readonly StatusModifier[];
  pulse?: { interval: Duration; damage: StatusDamage };
  onFull?: { damage: StatusDamage };
}

export interface ResourceDefinition {
  /** Optional nonblank display name, at most 32 UTF-16 units without control characters. */
  name?: string;
  max: number;
  initial?: number;
  regenPerSecond?: number;
}

export type Resources = Readonly<Record<string, ResourceDefinition>>;

export type PassiveTrigger = "melee_hit" | "damaged";

export interface Passive {
  id: string;
  trigger: PassiveTrigger;
  skill: string;
}

/** A source bundle. The Java checker resolves references between definitions. */
export interface SkillPack {
  skills: readonly Skill[];
  statuses?: readonly StatusDefinition[];
  fragments?: readonly Fragment[];
  combos?: readonly Combo[];
  resources?: Resources;
  passives?: readonly Passive[];
  bindings?: readonly InputBinding[];
}

/** One directory under packs/. Dependencies expose their resource definitions only. */
export interface NamedSkillPack extends SkillPack {
  id: string;
  namespaces?: readonly string[];
  depends?: readonly string[];
  displays?: { groups: readonly ({ group: string } & Readonly<Record<string, unknown>>)[] };
}
