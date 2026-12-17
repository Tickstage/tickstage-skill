import type { Duration } from "./types.ts";

export function identifier(value: string) {
  if (typeof value !== "string" || value.length > 96 || !/^[a-z][a-z0-9_.-]*(?::[a-z][a-z0-9_.-]*)?$/.test(value)) {
    throw new RangeError("Invalid identifier");
  }
}

export function checkDuration(duration: Duration, maxTicks = 72000) {
  if (duration.length > 64 || !/^(?:[0-9]+t|[0-9]+(?:[.][0-9]+)?[sm])$/.test(duration)) {
    throw new RangeError("Expected a duration such as 15t, 0.5s or 1m");
  }
  // Match the compiler's exact decimal conversion, including fractional minutes.
  const [whole, fraction = ""] = duration.slice(0, -1).split(".");
  const scale = duration.endsWith("m") ? 1200n : duration.endsWith("s") ? 20n : 1n;
  const numerator = BigInt(whole + fraction) * scale;
  const denominator = 10n ** BigInt(fraction.length);
  if (numerator % denominator !== 0n || numerator < denominator || numerator > BigInt(maxTicks) * denominator) {
    throw new RangeError(`Expected 1..${maxTicks} whole ticks`);
  }
}
