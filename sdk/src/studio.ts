import type { Cue } from "./types.ts";
import { checkFxId, MAX_TICKS } from "./validation.ts";

export interface StudioCue {
  tick: number;
  effect: string;
  anchor: "caster" | "target" | "origin";
}

export function studioTrack(cues: readonly StudioCue[]): { timeline: Cue[] } {
  if (!Array.isArray(cues) || cues.length < 1 || cues.length > 64) {
    throw new RangeError("Expected 1..64 Studio cues");
  }
  const timeline = cues.map(cue => {
    if (Object.keys(cue).some(key => !["tick", "effect", "anchor"].includes(key)))
      throw new RangeError("Unknown Studio cue field");
    const { tick, effect, anchor } = cue;
    if (!Number.isSafeInteger(tick) || tick < 0 || tick > MAX_TICKS)
      throw new RangeError("Expected Studio tick in [0," + MAX_TICKS + "]");
    checkFxId(effect, "studio");
    if (!["caster", "target", "origin"].includes(anchor))
      throw new RangeError("Expected a caster, target or origin anchor");
    return { at: tick + "t", effects: [{ fx: { id: effect, at: anchor } }] };
  });
  return { timeline };
}
