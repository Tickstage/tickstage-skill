import { execFile } from "node:child_process";
import { mkdir, mkdtemp, rm, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { dirname, join, resolve } from "node:path";
import { fileURLToPath } from "node:url";
import { promisify } from "node:util";
import { compilePack, type SkillPack } from "./index.ts";
import { identifier } from "./validation.ts";

type Values = Readonly<Record<string, number>>;
type Mode = "vanilla" | "internal";

/** Tick positions are absolute. The CLI applies its usual defaults to omitted options. */
export type PreviewOptions = {
  skill: string;
  /** Defaults to preview/target/skill-preview.jar in this checkout. */
  jar?: string;
  effects?: string;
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
}

export interface PreviewFrame {
  tick: number;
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

export interface PreviewEvent {
  tick: number;
  type: "cast" | "release" | "hit" | "heal" | "trail" | "boundary" | "fx" | "studio" | "interrupt";
  id?: string;
  from?: string;
  to?: string;
  amount?: number;
  actual?: number;
  x?: number;
  y?: number;
  z?: number;
  endX?: number;
  endY?: number;
  endZ?: number;
  radius?: number;
  width?: number;
  depth?: number;
  phase?: string;
  count?: number;
  instance?: number;
}

export interface SkillPreview {
  schema: "tickstage-skill-preview/v1";
  skill: {
    id: string;
    name: string;
    level: number;
    target: "enemy" | "self" | "point" | "aim" | "ally";
    windup: number;
    chargeMin: number;
    chargeMax: number;
    cooldown: number;
    recovery: number;
  };
  ticks: number;
  mode: Mode;
  frames: PreviewFrame[];
  events: PreviewEvent[];
  warnings: string[];
}

const defaultJar = fileURLToPath(new URL("../../preview/target/skill-preview.jar", import.meta.url));
const execute = promisify(execFile);

function argumentsFor(options: PreviewOptions): string[] {
  identifier(options.skill);
  if (options.release !== undefined && options.interrupt !== undefined) {
    throw new RangeError("Choose either release or interrupt");
  }
  const args = ["--skill", options.skill];
  if (options.effects !== undefined) args.push("--effects", resolve(options.effects));
  if (options.config !== undefined) args.push("--config", resolve(options.config));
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
    // execFile passes each argument verbatim and preserves stderr on the rejected promise.
    const { stdout } = await execute("java", ["-jar", jar, "--pack", root, "--format", format, ...args], {
      encoding: "utf8", maxBuffer: 32 * 1024 * 1024, timeout: 60_000, windowsHide: true,
    });
    return stdout;
  } finally {
    await rm(root, { recursive: true, force: true });
  }
}

/** Simulate one skill from a freshly compiled pack using the local Java preview tool. */
export async function previewSkill(pack: SkillPack, options: PreviewOptions): Promise<SkillPreview> {
  const preview = JSON.parse(await render(pack, options, "json"));
  if (preview?.schema !== "tickstage-skill-preview/v1" || preview.skill?.id !== options.skill ||
      !Array.isArray(preview.frames) || preview.frames.length !== preview.ticks + 1 ||
      !Array.isArray(preview.events) || !Array.isArray(preview.warnings)) {
    throw new TypeError("Expected a tickstage-skill-preview/v1 recording for " + options.skill);
  }
  return preview;
}

/** Return a standalone HTML replay without creating an output file. */
export function previewHtml(pack: SkillPack, options: PreviewOptions): Promise<string> {
  return render(pack, options, "html");
}
