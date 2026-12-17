import type { Condition, Formula } from "./condition.ts";

export type Duration = `${number}t` | `${number}s` | `${number}m`;
export type Target = "caster" | "target";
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

export type Immediate =
  | { damage: Formula | ({ amount: Formula } & DamageOptions) }
  | { heal: Formula | { amount: Formula; target?: Target } }
  | { fx: string | { id: string } }
  | { resource: ResourceChange }
  | { status: string | (StatusRef & { stacks?: number }) }
  | { removeStatus: string | StatusRef }
  | { if: Condition; then: readonly Immediate[]; else?: readonly Immediate[] };

export interface Projectile {
  speed: number;
  range: number;
  lifetime?: Duration;
  turnRate?: number;
  radius?: number;
  pierce?: number;
  onHit: readonly Immediate[];
}

export type Shape =
  | { shape?: "sphere"; radius: number }
  | { shape: "cylinder"; radius: number; height: number }
  | { shape: "sector"; radius: number; height: number; angle: number }
  | { shape: "box"; width: number; height: number; depth: number }
  | { shape: "cone" | "capsule"; length: number; radius: number };

export type Area = Shape & {
  at?: Target;
  target?: "enemies";
  limit?: number;
  sight?: boolean;
  effects: readonly Immediate[];
};

export type RepeatEffect = Immediate | { projectile: Projectile };
export type TimelineEffect = RepeatEffect | { area: Area };
export type Cue = { at: string; effects: readonly TimelineEffect[] };
export type Chain = { maxTargets: number; radius: number; interval: Duration; effects: readonly Immediate[] };
export type Action =
  | TimelineEffect
  | { timeline: readonly Cue[] }
  | { delay: Duration }
  | { repeat: { count: number; interval: Duration; effects: readonly RepeatEffect[] } }
  | { chain: Chain };

export interface Skill {
  id: string;
  name?: string;
  target?: { range?: number };
  cast?: { duration?: Duration; interruptible?: boolean };
  cooldown?: Duration;
  cost?: Readonly<Record<string, number>>;
  marks?: Readonly<Record<string, Duration>>;
  release: readonly Action[];
}
