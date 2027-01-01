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
        if (Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) {
            // App update/install restart (code96): process was
            // killed for the install; put the saved LED/fan back
            // and revive survival paths like a normal restart.
            LedRestore.restoreAsync(ctx, "app updated");
            FanRestore.restoreAsync(ctx, "app updated");
            if (CacheGuard.isEnabled(ctx)
                    || ColdTuneService.panelSurvival(ctx)
                    || MemoryShield.isEnabled(ctx)) {
                RestartReceiver.arm(ctx);
                RevivalWatchdog.ensure(ctx, true, null);
                try { ColdTuneService.refresh(ctx); }
                catch (Exception ignored) { }
            }
            return;
        }
        if (!Intent.ACTION_BOOT_COMPLETED.equals(action)
                && !"com.htc.intent.action.QUICKBOOT_POWERON".equals(action)) {
            return;
        }
        // LED/fan reapply on boot (code96), independent of the
        // boot-reapply mode toggle and of Custom->Stock fallback:
        // LED is not a tune. goAsync keeps this receiver alive
        // while PServer comes up and the write lands.
        final PendingResult pending = goAsync();
        LedRestore.restoreAsync(ctx, "boot", pending::finish);
        FanRestore.restoreAsync(ctx, "boot");
        // Memory Shield: device_config persists across reboot.
        // Pref on = verify/reapply; pref off with owned leftover =
        // restore. Independent of the boot-reapply mode toggle.
        MemoryShield.reconcile(ctx, "boot", true);
        // Custom crash safety: never reapply Custom after restart,
        // whatever the boot-reapply toggle says. Stock fallback,
        // profile kept, notice left for app/panel. Presets/Auto
        // boot behavior below is unchanged.
        boolean customFellBack = ModeController.handleCustomAfterBoot(ctx);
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
        if (customFellBack) {
            // Started in Stock by design (code114): make it true
            // Stock, verified once this boot, even if AYN booted
            // GPU cap 615 / intermediate CPU caps.
            ModeController.ensureStockCap(ctx, "boot custom fallback");
            return;
        }
        if (!ModeController.isBootReapply(ctx)) {
            ModeController.ensureStockCap(ctx, "boot");
            return;
        }
        int last = ModeController.lastMode(ctx);
        if (last == TuneEngine.MODE_CUSTOM) {
            ModeController.ensureStockCap(ctx, "boot custom fallback");
            return; // never Custom on boot
        }
        if (last < 0) {
            ModeController.ensureStockCap(ctx, "boot");
            return; // Stock: true Stock cap verified once/boot.
        }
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
