import { existsSync } from "node:fs";
import { execFile } from "node:child_process";
import { mkdir, mkdtemp, rm, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { basename, dirname, join, resolve } from "node:path";
import { fileURLToPath } from "node:url";
import { promisify } from "node:util";
import { compilePack, type SkillPack } from "./index.ts";
import { identifier } from "./validation.ts";

type Values = Readonly<Record<string, number>>;
type Mode = "vanilla" | "internal";

export type PreviewOptions = (
  | { skill: string; combo?: never; press?: never }
  | { combo: string; press: readonly number[]; skill?: never }
) & {
  jar?: string;
  effects?: string;
  resourcePack?: string;
  packSha1?: string;
  config?: string;
  level?: number;
  ticks?: number;
  distance?: number;
  targets?: number;
  mode?: Mode;
  seed?: number;
  caster?: Values;
  target?: Values;
  resources?: Values;
} & ({ release?: number; interrupt?: never } | { release?: never; interrupt?: number });

export interface PreviewActor {
  id: "caster" | `enemy${number}` | `ally${number}`;
  team: "party" | "enemy";
  hp: number;
  maxHp: number;
  x: number;
  y: number;
  z: number;
  yaw?: number;
}

export interface PreviewFrame {
  tick: number;
  step: number;
  phase: "windup" | "charge" | "release" | "recovery" | "idle";
  cooldown: number;
  recovery: number;
  charge: number;
  projectiles: number;
  zones: number;
  statuses: number;
  resources: Values;
  actors: PreviewActor[];
}

export type PreviewEvent = (
  | { type: "hit"; id: string }
  | { type: "cast" | "release" | "heal" | "trail" | "boundary" | "fx" | "studio" | "interrupt"; id?: string }
) & {
  tick: number;
  from?: string;
  to?: string;
  amount?: number;
  actual?: number;
  x?: number;
  y?: number;
  z?: number;
  yaw?: number;
  endX?: number;
  endY?: number;
  endZ?: number;
  radius?: number;
  width?: number;
  depth?: number;
  phase?: string;
  count?: number;
  instance?: number;
};

export interface PreviewDefinition {
  id: string;
  name: string;
  level: number;
  target: "enemy" | "self" | "point" | "aim" | "ally";
  windup: number;
  chargeMin: number;
  chargeMax: number;
  cooldown: number;
  recovery: number;
}

export interface Mesh {
  texture: string;
  vertices: number[];
}

export interface Pose {
  instance: number;
  effect: string;
  entity: string;
  model: string;
  position: [x: number, y: number, z: number];
  rotation: [x: number, y: number, z: number, w: number];
  scale: [x: number, y: number, z: number];
  brightness?: number;
  billboard: string;
  anchor: [x: number, y: number, z: number];
}

export interface Emission {
  tick: number;
  instance: number;
  effect: string;
  particle: string;
  position: [number, number, number];
  count: number;
  spread: [number, number, number];
  speed: number;
  size: number;
  color?: [number, number, number];
  toColor?: [number, number, number];
  force: boolean;
}

export interface SoundCue {
  tick: number;
  instance: number;
  effect: string;
  sound: string;
  position: [number, number, number];
  category: string;
  volume: number;
  pitch: number;
}

export interface PreviewScene {
  assets: {
    sha1: string;
    sha256: string;
    models: Record<string, Mesh[]>;
    textures: Record<string, string>;
  };
  frames: Pose[][];
  emissions: Emission[];
  sounds: SoundCue[];
}

export interface SkillPreview {
  schema: "tickstage-skill-preview/v1";
  skill: PreviewDefinition;
  combo?: { id: string; steps: PreviewDefinition[] };
  ticks: number;
  mode: Mode;
  frames: PreviewFrame[];
  scene?: PreviewScene;
  events: PreviewEvent[];
  warnings: string[];
}

const bundled = new URL("../skill-preview.jar", import.meta.url);
const defaultJar = fileURLToPath(existsSync(bundled) ? bundled : new URL("../../preview/target/skill-preview.jar", import.meta.url));
const execute = promisify(execFile);

function argumentsFor(options: PreviewOptions): string[] {
  const args: string[] = [];
  if (options.combo !== undefined) {
    if (options.skill !== undefined) throw new RangeError("Choose either skill or combo");
    identifier(options.combo);
    if (!Array.isArray(options.press) || !options.press.length) {
      throw new RangeError("Expected subsequent combo press ticks");
    }
    let previous = 0;
    for (const tick of options.press) {
      if (!Number.isSafeInteger(tick) || tick <= previous) {
        throw new RangeError("Expected strictly increasing positive combo press ticks");
      }
      previous = tick;
    }
    args.push("--combo", options.combo, "--press", options.press.join(","));
  } else {
    if (options.press !== undefined) throw new RangeError("Only combos accept press ticks");
    identifier(options.skill);
    args.push("--skill", options.skill);
  }
  if (options.release !== undefined && options.interrupt !== undefined) {
    throw new RangeError("Choose either release or interrupt");
  }
  if (options.effects !== undefined) args.push("--effects", resolve(options.effects));
  if (options.config !== undefined) args.push("--config", resolve(options.config));
  if (options.resourcePack !== undefined) args.push("--resource-pack", resolve(options.resourcePack));
  if (options.packSha1 !== undefined) args.push("--pack-sha1", options.packSha1);
  if (options.mode !== undefined) args.push("--mode", options.mode);
  for (const key of ["level", "ticks", "distance", "targets", "seed", "release", "interrupt"] as const) {
    const value = options[key];
    if (value === undefined) continue;
    if (!(key === "distance" ? Number.isFinite(value) : Number.isSafeInteger(value))) {
      throw new RangeError("Invalid preview " + key);
    }
    args.push("--" + key, String(value));
  }
  for (const [flag, values] of [["caster", options.caster], ["target", options.target], ["resource", options.resources]] as const) {
    for (const [key, value] of Object.entries(values ?? {})) {
      identifier(key);
      if (!Number.isFinite(value)) throw new RangeError("Invalid preview value for " + key);
      args.push("--" + flag, key + "=" + value);
    }
  }
  return args;
}

async function render(pack: SkillPack, options: PreviewOptions, format: "json" | "html"): Promise<string> {
  const args = argumentsFor(options);
  const jar = resolve(options.jar ?? defaultJar);
  const files = compilePack(pack);
  const root = await mkdtemp(join(tmpdir(), "tickstage-preview-"));
  try {
    for (const [path, contents] of Object.entries(files)) {
      const file = join(root, path);
      await mkdir(dirname(file), { recursive: true });
      await writeFile(file, contents, { flag: "wx" });
    }
    const { stdout } = await execute("java", ["-jar", basename(jar), "--pack", root, "--format", format, ...args], {
      cwd: dirname(jar),
      encoding: "utf8", maxBuffer: 32 * 1024 * 1024, timeout: 60_000, windowsHide: true,
    });
    return stdout;
  } finally {
    await rm(root, { recursive: true, force: true });
  }
}

export async function previewSkill(pack: SkillPack, options: PreviewOptions): Promise<SkillPreview> {
  const preview = JSON.parse(await render(pack, options, "json"));
  const steps = preview?.combo?.steps;
  const matches = options.combo === undefined
    ? preview?.combo === undefined && preview?.skill?.id === options.skill
    : preview?.combo?.id === options.combo && Array.isArray(steps) && steps.length >= 2
      && preview.skill?.id === steps[0]?.id;
  if (!matches || preview?.schema !== "tickstage-skill-preview/v1" ||
      !Array.isArray(preview.frames) || preview.frames.length !== preview.ticks + 1 ||
      !preview.frames.every((frame: PreviewFrame) => Number.isInteger(frame?.step)
        && frame.step >= 0 && frame.step < (steps?.length ?? 1)) ||
      !Array.isArray(preview.events) || !Array.isArray(preview.warnings)) {
    throw new TypeError("Expected a tickstage-skill-preview/v1 recording for " + (options.combo ?? options.skill));
  }
  return preview;
}

export function previewHtml(pack: SkillPack, options: PreviewOptions): Promise<string> {
  return render(pack, options, "html");
}
