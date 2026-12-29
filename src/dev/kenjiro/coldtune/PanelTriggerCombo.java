package dev.kenjiro.coldtune;

/**
 * L3+R3 combo state machine for devices without M1/M2.
 *
 * A single stick click always passes through to the game. The
 * panel toggles only when the second stick is pressed while the
 * first is still held (which also covers both landing within
 * 350 ms). After a toggle the combo latches until BOTH sticks
 * are released, and toggles are debounced by 500 ms, so holding
 * the sticks can never machine-gun the panel open/closed.
 *
 * Pure logic with caller-supplied monotonic time so it can be
 * simulated off-device.
 */
final class PanelTriggerCombo {

    static final int PASS = 0;
    static final int CONSUME = 1;
    static final int TOGGLE = 2;

    static final long DEBOUNCE_MS = 500L;

    private boolean leftDown;
    private boolean rightDown;
    private boolean latched;
    private long lastToggleMs = Long.MIN_VALUE / 2;

    void reset() {
        leftDown = false;
        rightDown = false;
        latched = false;
    }

    /**
     * @param left true for L3, false for R3
     * @param down true for ACTION_DOWN, false for ACTION_UP
     * @param repeat true for auto-repeat downs
     * @param nowMs monotonic event time
     */
    int onKey(boolean left, boolean down, boolean repeat, long nowMs) {
        if (down) {
            boolean already = left ? leftDown : rightDown;
            if (left) leftDown = true; else rightDown = true;
            if (repeat || already) {
                // Repeats of a latched combo stay consumed; a single
                // held stick keeps repeating to the game as normal.
                return latched ? CONSUME : PASS;
            }
            if (leftDown && rightDown && !latched) {
                latched = true;
                if (nowMs - lastToggleMs >= DEBOUNCE_MS) {
                    lastToggleMs = nowMs;
                    return TOGGLE;
                }
                return CONSUME; // debounced: swallow, require release
            }
            return latched ? CONSUME : PASS;
        }
        // ACTION_UP
        if (left) leftDown = false; else rightDown = false;
        if (latched) {
            if (!leftDown && !rightDown) latched = false;
            return CONSUME;
        }
        return PASS;
    }

    boolean latched() { return latched; }
}
