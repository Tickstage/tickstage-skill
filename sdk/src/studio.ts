import type { Cue } from "./types.ts";
import { identifier } from "./validation.ts";

/** A Studio effect is a complete FXP playback, including its own model, particle and sound tracks. */
export interface StudioCue {
  /** Offset in whole ticks from the release of this step, not from input or from the previous cue. */
  tick: number;
  effect: string;
  anchor: "caster" | "target" | "origin";
}

/** Compile presentation instructions to the existing timeline and fx actions. */
export function studioTrack(cues: readonly StudioCue[]): { timeline: Cue[] } {
  if (!Array.isArray(cues) || cues.length < 1 || cues.length > 64) {
    throw new RangeError("Expected 1..64 Studio cues");
  }
  const timeline = cues.map(cue => {
    if (Object.keys(cue).some(key => !["tick", "effect", "anchor"].includes(key)))
      throw new RangeError("Unknown Studio cue field");
    const { tick, effect, anchor } = cue;
    if (!Number.isSafeInteger(tick) || tick < 0 || tick > 72000)
      throw new RangeError("Expected Studio tick in [0,72000]");
    identifier(effect);
    if (["tickstage:boundary", "tickstage:guard_ring", "lightning_arc"].includes(effect))
      throw new RangeError("Expected an exported Studio effect");
    if (!["caster", "target", "origin"].includes(anchor))
      throw new RangeError("Expected a caster, target or origin anchor");
    return { at: tick + "t", effects: [{ fx: { id: effect, at: anchor } }] };
  });
  return { timeline };
}
