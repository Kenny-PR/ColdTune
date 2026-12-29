package dev.kenjiro.coldtune;

import android.view.View;

/**
 * Direction picker + latch for stick navigation in vertical lists.
 *
 * Kenjiro's code74 INPUT log showed why dominant-axis picking
 * bounces: one diagonal push reports x=-0.87 y=0.91, then 47 ms
 * later x=-0.89 y=0.88. Dominant axis flips Y -> X, and because
 * left/right map to prev/next in a vertical chain, the second
 * event steps backwards. The stick was working; the direction
 * choice was reversing itself inside one push.
 *
 * Rules:
 * - Y priority: |y| >= 0.35 chooses up/down regardless of x.
 * - Pure horizontal only when |y| < 0.35 and |x| > 0.90.
 * - Direction latch: after a step, the opposite step cannot fire
 *   until the stick returns to neutral (both axes < 0.25), or
 *   300 ms pass and the opposite push is clear (|axis| > 0.75).
 * - Same-direction hold repeat: first step immediate, repeat
 *   after 350 ms, then every 220 ms. An axis flip to a different
 *   direction with the same step sign never steps.
 * - Right stick (Z/RZ) follows the same rules; hat is unchanged
 *   (exact discrete direction, still latched/repeated the same).
 */
final class StickDirection {
    static final float DEADZONE = 0.35f;
    static final float NEUTRAL = 0.25f;
    static final float PURE_HORIZONTAL_X = 0.90f;
    static final float CLEAR_OPPOSITE = 0.75f;
    static final long OPPOSITE_CLEAR_MS = 300L;
    static final long FIRST_REPEAT_MS = 350L;
    static final long REPEAT_MS = 220L;

    static final class Result {
        final int direction;      // View.FOCUS_* or 0
        final boolean step;       // caller should move focus
        final String reason;      // latch decision for INPUT log
        final float magnitude;    // chosen axis magnitude

        Result(int direction, boolean step, String reason, float magnitude) {
            this.direction = direction;
            this.step = step;
            this.reason = reason;
            this.magnitude = magnitude;
        }
    }

    private int latchDirection;
    private long lastStepMs;
    private int repeatCount;

    int latchDirection() { return latchDirection; }

    static String name(int direction) {
        if (direction == View.FOCUS_UP) return "up";
        if (direction == View.FOCUS_DOWN) return "down";
        if (direction == View.FOCUS_LEFT) return "left";
        if (direction == View.FOCUS_RIGHT) return "right";
        return "none";
    }

    private static int stepSign(int direction) {
        return (direction == View.FOCUS_UP
                || direction == View.FOCUS_LEFT) ? -1 : 1;
    }

    /** Candidate direction for one analog stick, Y priority. */
    private static Result candidate(float x, float y) {
        if (Math.abs(y) >= DEADZONE) {
            return new Result(y > 0 ? View.FOCUS_DOWN : View.FOCUS_UP,
                    false, "candidate", Math.abs(y));
        }
        if (Math.abs(x) > PURE_HORIZONTAL_X) {
            return new Result(x > 0 ? View.FOCUS_RIGHT : View.FOCUS_LEFT,
                    false, "candidate", Math.abs(x));
        }
        return new Result(0, false, "candidate", 0f);
    }

    private Result choose(float x, float y, float z, float rz,
                          float hatX, float hatY) {
        if (hatY <= -0.5f)
            return new Result(View.FOCUS_UP, false, "candidate", 1f);
        if (hatY >= 0.5f)
            return new Result(View.FOCUS_DOWN, false, "candidate", 1f);
        if (hatX <= -0.5f)
            return new Result(View.FOCUS_LEFT, false, "candidate", 1f);
        if (hatX >= 0.5f)
            return new Result(View.FOCUS_RIGHT, false, "candidate", 1f);
        Result left = candidate(x, y);
        Result right = candidate(z, rz);
        if (right.direction != 0
                && (left.direction == 0
                        || right.magnitude > left.magnitude)) {
            return right;
        }
        return left;
    }

    /**
     * Evaluate one motion event. When allowStep is false (page
     * transition trap), a would-be step is reported but not
     * committed, so the next event after the trap can move.
     * Neutral reset always commits.
     */
    Result process(float x, float y, float z, float rz,
                   float hatX, float hatY, long nowMs,
                   boolean allowStep) {
        boolean neutral = Math.abs(x) < NEUTRAL
                && Math.abs(y) < NEUTRAL
                && Math.abs(z) < NEUTRAL
                && Math.abs(rz) < NEUTRAL
                && hatX == 0f && hatY == 0f;
        if (neutral) {
            boolean hadLatch = latchDirection != 0;
            latchDirection = 0;
            repeatCount = 0;
            return new Result(0, false,
                    hadLatch ? "neutral-reset" : "neutral", 0f);
        }

        Result c = choose(x, y, z, rz, hatX, hatY);
        if (c.direction == 0) {
            return new Result(0, false,
                    latchDirection != 0
                            ? "below-deadzone-latch-held"
                            : "below-deadzone",
                    0f);
        }

        if (latchDirection == 0) {
            if (!allowStep) return blocked(c, "blocked-transition-trap");
            commit(c.direction, nowMs, false);
            return new Result(c.direction, true, "first-step",
                    c.magnitude);
        }

        if (c.direction == latchDirection) {
            long interval = repeatCount == 0
                    ? FIRST_REPEAT_MS : REPEAT_MS;
            if (nowMs - lastStepMs >= interval) {
                if (!allowStep)
                    return blocked(c, "blocked-transition-trap");
                commit(c.direction, nowMs, true);
                return new Result(c.direction, true, "repeat-step",
                        c.magnitude);
            }
            return blocked(c, "repeat-held");
        }

        if (stepSign(c.direction) == stepSign(latchDirection)) {
            // Same step, different axis: an axis flip inside one
            // push never steps.
            return blocked(c, "axis-flip-held");
        }

        // Opposite step: only a clear push after 300 ms, or a
        // neutral return (handled above), can reverse.
        if (c.magnitude > CLEAR_OPPOSITE
                && nowMs - lastStepMs >= OPPOSITE_CLEAR_MS) {
            if (!allowStep) return blocked(c, "blocked-transition-trap");
            commit(c.direction, nowMs, false);
            return new Result(c.direction, true,
                    "latch-clear-opposite", c.magnitude);
        }
        return blocked(c, "latch-block-opposite");
    }

    private Result blocked(Result c, String reason) {
        return new Result(c.direction, false, reason, c.magnitude);
    }

    private void commit(int direction, long nowMs, boolean repeat) {
        latchDirection = direction;
        lastStepMs = nowMs;
        repeatCount = repeat ? repeatCount + 1 : 0;
    }
}
