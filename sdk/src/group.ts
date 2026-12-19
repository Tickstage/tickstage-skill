import { command, spawn, checkWrite, type FlightState } from "./objects.ts";
import { studioTrack, type StudioCue } from "./studio.ts";
import { identifier, mapping } from "./validation.ts";
import type { Action, Duration, ObjectMotion, ObjectSpawn, Skill, VariableWrite } from "./types.ts";

type Verbs = Readonly<Record<string, FlightState>>;
export interface ObjectGroupSpec<V extends Verbs> {
  id: `${string}:${string}`;
  count?: number;
  lifetime?: Duration;
  initial?: "orbit" | "guard";
  verbs: V;
  motion?: Partial<ObjectMotion>;
  maxTargets?: number;
  retarget?: boolean;
  onDamage?: ObjectSpawn["onDamage"];
}

export type GroupSkill = Omit<Skill, "release" | "target"> & {
  /** Only writes may precede the control action. */
  before?: readonly ({ set: VariableWrite } | { add: VariableWrite })[];
  /** FXP timeline begins at release. The last offset delays subsequent actions. */
  studio?: readonly StudioCue[];
  after?: readonly Exclude<Action, { spawn: unknown } | { command: unknown }>[];
};

export const defaultMotion: Readonly<ObjectMotion> = Object.freeze({
  radius: 2, height: 1, spin: 5, speed: 0.8, range: 24, collision: 0.2, damage: 3, stagger: 2,
});

/** Build ordinary skills with a common namespace, one control operation and inferred targeting. */
export function objectGroup<const V extends Verbs>(spec: ObjectGroupSpec<V>) {
  mapping(spec, ["id", "count", "lifetime", "initial", "verbs", "motion", "onDamage", "maxTargets", "retarget"]);
  mapping(spec.verbs);
  if (spec.motion !== undefined) mapping(spec.motion);
  identifier(spec.id);
  const [namespace, local] = spec.id.split(":");
  if (!local) throw new RangeError("Expected namespace:group");
  const group = spec.id;
  const lifetime = spec.lifetime ?? "10s";
  const verbs = Object.freeze({ ...spec.verbs });
  const motion = Object.freeze({ ...defaultMotion, ...structuredClone(spec.motion) });
  const summon = Object.freeze(spawn(Object.freeze({
    group, count: spec.count ?? 1, lifetime, initial: spec.initial ?? "orbit", verbs, motion,
    ...(spec.maxTargets === undefined ? {} : { maxTargets: spec.maxTargets }),
    ...(spec.retarget === undefined ? {} : { retarget: spec.retarget }),
    ...(spec.onDamage === undefined ? {} : { onDamage: structuredClone(spec.onDamage) }),
  })));

  function build(options: GroupSkill, action: Action, seek: boolean): Skill {
    const { id, before = [], after = [], studio, ...fields } = options;
    identifier(id);
    if (id.includes(":")) throw new RangeError("Expected an unqualified group skill id");
    const key = namespace + ":" + id;
    identifier(key);
    for (const write of before) {
      if (Object.keys(write).length !== 1 || !("set" in write || "add" in write)) {
        throw new RangeError("Only set/add may precede object control");
      }
      checkWrite("set" in write ? write.set : write.add);
    }
    if (after.some(effect => "spawn" in effect || "command" in effect)) {
      throw new RangeError("Only one group control per release");
    }
    return {
      ...fields, id: key, target: seek ? { type: "enemy", range: motion.range } : "self",
      release: [...before, action, ...(studio === undefined ? [] : [studioTrack(studio)]), ...after],
    };
  }
  return {
    group,
    summon(options: GroupSkill): Skill {
      return build({ cooldown: lifetime, ...options }, summon, false);
    },
    command(verb: keyof V & string, options: GroupSkill): Skill {
      if (!Object.hasOwn(verbs, verb)) throw new RangeError("Unknown group command " + verb);
      return build(options, command({ group, verb }), verbs[verb] === "seek");
    },
  };
}
