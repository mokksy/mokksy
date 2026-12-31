import type { JsonValue } from "./journal.ts";
import { finiteJson } from "./reply.ts";

/** The wire matcher of `body(path, expected)`: a plain value means equals, and is copied as it will be sent. */
export let matcher: (path: string, expected: JsonValue | Match) => object;

/**
 * A condition on a body value other than equality, for `body(pointer, match)`:
 *
 * ```ts
 * mokksy.post("/orders").body("/note", Match.contains("urgent")).body("/total", Match.near(9.99));
 * ```
 */
export class Match {
  readonly #condition: object;

  private constructor(condition: object) {
    this.#condition = condition;
  }

  /** The value, or any value inside it, contains `text`. */
  static contains(text: string): Match { return new Match({ contains: text }); }
  /** The whole string value matches the regular expression. */
  static matches(regex: string): Match { return new Match({ matches: regex }); }
  /** The number is within `epsilon` (default `1e-6`) of `x`, tolerating float rounding such as `0.7` sent as an f32. */
  static near(x: number, epsilon = 1e-6): Match {
    if (!Number.isFinite(x) || !Number.isFinite(epsilon) || epsilon < 0) throw new RangeError("near needs a finite number and an epsilon >= 0");
    return new Match({ near: x, ...(epsilon !== 1e-6 && { epsilon }) });
  }

  static {
    matcher = (path, expected) => {
      if (expected instanceof Match) return { path, ...expected.#condition };
      const equals = JSON.parse(finiteJson(expected) ?? "null") as JsonValue;
      if (equals === null) throw new Error(`JSON null cannot be matched: body("${path}", null)`);
      return { path, equals };
    };
  }
}
