import type { Condition, Formula } from "./condition.ts";

export type Duration = `${number}t` | `${number}s` | `${number}m`;
export type Target = "caster" | "target";
export type FxAnchor = Target | "origin" | "point";
export type Fx = string | { id: string; at?: FxAnchor; locator?: string };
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

export interface Extension {
  id: `${string}:${string}`;
  args?: Readonly<Record<string, Formula>>;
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

export type Impact = Immediate | { area: Area & { at: "point" } } | { zone: Zone & { at: "point" } };

export interface Projectile {
  locator?: string;
  flightFx?: string;
  carry?: boolean;
  hitGroup?: string;
  arcHeight?: number;
  aimHeight?: number;
  impactBlocks?: boolean;
  target?: "mob_players";
  speed: number;
  range: number;
  lifetime?: Duration;
  turnRate?: number;
  yaw?: number;
  pitch?: number;
  radius?: number;
  pierce?: number;
  onHit: readonly Impact[];
}

export type ZoneShape =
  | { shape?: "sphere"; radius: number }
  | { shape: "cylinder"; radius: number; height: number }
  | { shape: "box"; width: number; height: number; depth: number };

type DirectionalShape =
  | { shape: "sector"; radius: number; height: number; angle: number }
  | { shape: "cone" | "capsule"; length: number; radius: number };

export type Shape = ZoneShape | DirectionalShape;

export type AreaTarget = typeof import("./validation.ts").areaTargets[number];

interface AreaSelection {
  sort?: typeof import("./validation.ts").areaSorts[number];
  where?: Condition;
  at?: Target | "point";
  target?: AreaTarget;
  limit?: number;
  sight?: boolean;
}

export type Area = (ZoneShape | (DirectionalShape & { at?: Target })) & AreaSelection & {
  effects: readonly Immediate[];
};

type ZoneEvent = "onEnter" | "onPulse" | "onExit" | "onExpire";
export interface ZoneResolution {
  min: number;
  members: readonly Immediate[];
  otherwise?: Area;
}
type ZoneHandlers = Record<ZoneEvent, readonly Immediate[]> & { onResolve: ZoneResolution };
type ZoneEffects = {
  [K in keyof ZoneHandlers]: Pick<ZoneHandlers, K> & Partial<ZoneHandlers>
}[keyof ZoneHandlers];

export type Zone = ZoneShape & ZoneEffects & AreaSelection & {
  key?: string;
  fx?: string;
  duration: Duration;
  interval: Duration;
};

export type Telegraph = { at: "caster"; shape: "sector"; radius: number; height: number; angle: number }
  | { at: "point"; shape: "cylinder"; radius: number; height: number };
export type RepeatEffect = Immediate | { projectile: Projectile } | { telegraph: Telegraph } | { area: Area & { target: "mob_players" } };
export type TimelineEffect = RepeatEffect | { area: Area } | { dash: Motion };
export type Cue = { at: string; effects: readonly TimelineEffect[] };
export type Chain = { maxTargets: number; radius: number; interval: Duration; effects: readonly Immediate[] };
export type ObjectOffset = readonly [number, number, number];

export type ObjectKeyframe = {
  tick: number;
  local: ObjectOffset;
  easing?: "linear" | "easeIn" | "easeOut" | "easeInOut";
} & (
  | { c1: ObjectOffset; c2: ObjectOffset }
  | { c1?: never; c2?: never }
);

export interface ObjectFormation {
  columns: number;
  spacing: number;
  rowHeight: number;
  height: number;
  forward: number;
  arc: number;
  duration: number;
}

export interface ObjectMotion {
  formation?: ObjectFormation;
  stages?: readonly { tick: number; formation: ObjectFormation }[];
  aimTicks?: number;
  acceleration?: number;
  turn?: number;
  tip?: number;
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

export interface Fragment {
  id: string;
  params?: FragmentParams;
  effects: readonly Action[];
}

export type LocalFragment = readonly Action[] | { params: FragmentParams; effects: readonly Action[] };

export interface Skill {
  id: string;
  maxLevel?: number;
  name?: string;
  target?: "self" | "aim" | "point" | { type?: "enemy" | "mob_player" | "ally" | "point"; range?: number };
  cast?: { timeline?: string; animation?: string; duration?: Duration; interruptible?: boolean; fx?: Fx };
  context?: { material?: string; weapon?: string; boss?: string; phase?: string; slot: number; summon?: string };
  charge?: { min?: Duration; max: Duration; maxScale?: number; stationary?: boolean;
    tiers?: { at: Duration; scale: number; radius?: number; timeline?: string }[] };
  recovery?: { duration: Duration };
  cooldown?: Duration;
  cost?: Readonly<Record<string, number>>;
  marks?: Readonly<Record<string, Duration>>;
  fragments?: Readonly<Record<string, LocalFragment>>;
  release: readonly Action[];
}

export interface ComboStep {
  skill: string;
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

export interface SkillPack {
  skills: readonly Skill[];
  statuses?: readonly StatusDefinition[];
  fragments?: readonly Fragment[];
  combos?: readonly Combo[];
  resources?: Resources;
  passives?: readonly Passive[];
  bindings?: readonly InputBinding[];
}

export interface NamedSkillPack extends SkillPack {
  id: string;
  apiOnly?: boolean;
  namespaces?: readonly string[];
  depends?: readonly string[];
  displays?: { groups: readonly ({ group: string } & Readonly<Record<string, unknown>>)[] };
}
