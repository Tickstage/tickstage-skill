import { mapping, MAX_TICKS, MAX_PATH_FRAMES, PATH_RADIUS } from "./validation.ts";
import { pathEasings } from "./objects.ts";
import type { ObjectKeyframe, ObjectOffset } from "./types.ts";

type Travel = {
  ticks: number;
  easing?: ObjectKeyframe["easing"];
  /** Absolute local control points for to/loop. For by, both are relative to the segment start. */
  curve?: readonly [ObjectOffset, ObjectOffset];
};

export type MotionSegment =
  | { hold: number }
  | (Travel & ({ to: ObjectOffset } | { by: ObjectOffset } | { loop: true }));

function point(input: ObjectOffset, origin?: ObjectOffset): ObjectOffset {
  if (!Array.isArray(input) || input.length !== 3) throw new TypeError("Expected [right, up, forward]");
  function coordinate(i: number) {
    const value = input[i] + (origin?.[i] ?? 0);
    if (!Number.isFinite(input[i]) || Math.abs(value) > PATH_RADIUS) throw new RangeError("Local path point outside ±" + PATH_RADIUS + " blocks");
    return value;
  }
  return [coordinate(0), coordinate(1), coordinate(2)];
}

/**
 * Compile segment durations to native motion.path keyframes. All coordinates use the
 * owner's right/up/forward basis. Matching endpoints loop in the runtime; otherwise
 * the final position is held. A terminal loop segment returns exactly to the first point.
 */
export function motionPath(start: ObjectOffset, ...segments: readonly MotionSegment[]): ObjectKeyframe[] {
  if (segments.length < 1 || segments.length >= MAX_PATH_FRAMES) throw new RangeError("Expected 1.." + (MAX_PATH_FRAMES-1) + " path segments");
  const frames: ObjectKeyframe[] = [{ tick: 0, local: point(start) }];
  let tick = 0;
  for (const [i, segment] of segments.entries()) {
    mapping(segment);
    const previous = frames[i].local;
    const ticks = "hold" in segment ? segment.hold : segment.ticks;
    if (!Number.isInteger(ticks) || ticks < 1 || tick + ticks > MAX_TICKS)
      throw new RangeError("Expected positive integer path durations totalling at most " + MAX_TICKS + " ticks");
    tick += ticks;
    if ("hold" in segment) {
      mapping(segment, ["hold"]);
      frames.push({ tick, local: point(previous) });
      continue;
    }
    const mode = "loop" in segment ? "loop" : "by" in segment ? "by" : "to";
    mapping(segment, ["ticks", mode, "curve", "easing"]);
    if ("loop" in segment && (segment.loop !== true || i !== segments.length - 1))
      throw new RangeError("A loop must close the path");
    const origin = "by" in segment ? previous : undefined;
    const local = point("loop" in segment ? frames[0].local : "by" in segment ? segment.by : segment.to, origin);
    const { easing = "linear", curve } = segment;
    if (!pathEasings.includes(easing)) throw new RangeError("Invalid path easing");
    if (curve === undefined) {
      frames.push({ tick, local, easing });
    } else {
      if (!Array.isArray(curve) || curve.length !== 2) throw new TypeError("Expected two cubic control points");
      frames.push({ tick, local, easing, c1: point(curve[0], origin), c2: point(curve[1], origin) });
    }
  }
  return frames;
}
