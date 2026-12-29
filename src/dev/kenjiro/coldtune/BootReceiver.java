package dev.kenjiro.coldtune;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * Boot reapply (opt-in, default OFF) + Cache Guard restart: if the
 * guard toggle is ON its watcher service comes back after restart.
 * Mode reapply: if the toggle is ON and the last
 * verified mode was non-Stock, delegate to ColdTuneService, which waits
 * for PServer, applies through the engine with full preflight/readback
 * verification, and fails safe to Stock with a logged error. If the
 * toggle is OFF or the last mode was Stock, do nothing.
 */
public class BootReceiver extends BroadcastReceiver {

    @Override public void onReceive(Context ctx, Intent intent) {
        String action = intent != null ? intent.getAction() : null;
        if (!Intent.ACTION_BOOT_COMPLETED.equals(action)
                && !"com.htc.intent.action.QUICKBOOT_POWERON".equals(action)) {
            return;
        }
        // Memory Shield: device_config persists across reboot.
        // Pref on = verify/reapply; pref off with owned leftover =
        // restore. Independent of the boot-reapply mode toggle.
        MemoryShield.reconcile(ctx, "boot", true);
        if (CacheGuard.isEnabled(ctx) || ColdTuneService.panelSurvival(ctx)
                || MemoryShield.isEnabled(ctx)) {
            // Arm every revival path at boot: fallback alarm plus
            // the detached watchdog script (its launch retries from
            // the service heartbeat if PServer is not up yet), then
            // start the survival service itself.
            RestartReceiver.arm(ctx);
            RevivalWatchdog.ensure(ctx, true, null);
            try { ColdTuneService.refresh(ctx); } catch (Exception ignored) { }
        }
        if (!ModeController.isBootReapply(ctx)) return;
        int last = ModeController.lastMode(ctx);
        if (last < 0) return; // Stock / nothing recorded: stay Stock.
        try {
            ColdTuneService.applyMode(ctx, last, true);
        } catch (Exception e) {
            TuneEngine.saveActionLog(ctx, "Reapply on boot: could not start "
                    + "the service (" + e.getClass().getSimpleName()
                    + "). Staying on Stock; open ColdTune to apply "
                    + ModeController.modeName(last) + " manually.\n");
        }
    }
}
