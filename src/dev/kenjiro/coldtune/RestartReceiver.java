package dev.kenjiro.coldtune;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.SystemClock;

/**
 * Watchdog for Cache Guard survival (Kenjiro 2026-12-28: DroidDeck
 * memory pressure killed the ColdTune process and he could not see
 * what happened). While Cache Guard is on, ColdTuneService arms a
 * one-shot alarm; each firing checks the persisted heartbeat and
 * revives the foreground service if the process died, then re-arms.
 * Inexact window alarm: no exact-alarm permission, no wakeup spam.
 * Android may still refuse a background foreground-service start;
 * that refusal is logged, and the accessibility service rebind +
 * panel open are the other two revival paths.
 */
public class RestartReceiver extends BroadcastReceiver {

    static final String ACTION_WATCHDOG = "dev.kenjiro.coldtune.WATCHDOG";
    private static final long INTERVAL_MS = 60_000;
    private static final long STALE_MS = 90_000;

    static void arm(Context ctx) {
        AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        am.setWindow(AlarmManager.ELAPSED_REALTIME_WAKEUP,
                SystemClock.elapsedRealtime() + INTERVAL_MS, 30_000,
                pending(ctx));
    }

    static void disarm(Context ctx) {
        AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
        if (am != null) am.cancel(pending(ctx));
    }

    private static PendingIntent pending(Context ctx) {
        Intent i = new Intent(ctx, RestartReceiver.class);
        i.setAction(ACTION_WATCHDOG);
        return PendingIntent.getBroadcast(ctx, 77, i,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    @Override public void onReceive(Context ctx, Intent intent) {
        if (!CacheGuard.isEnabled(ctx)) return;
        long beat = CacheGuard.heartbeatMs(ctx);
        long age = System.currentTimeMillis() - beat;
        if (beat == 0 || age > STALE_MS || !CacheGuard.watching) {
            try {
                ColdTuneService.refresh(ctx);
            } catch (Exception e) {
                TuneEngine.saveActionLog(ctx,
                        "Cache Guard watchdog: revive refused ("
                                + e.getClass().getSimpleName()
                                + "); panel open / accessibility rebind will retry.");
            }
        }
        arm(ctx);
    }
}
