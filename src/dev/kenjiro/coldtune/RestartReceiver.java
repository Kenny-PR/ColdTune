package dev.kenjiro.coldtune;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.SystemClock;

/**
 * Watchdog for survival under RAM pressure. Two cases share it:
 * Cache Guard on (DroidDeck kill, 2026-12-28) and Quick Panel on
 * (tester 2026-12-28: GameNative at 6-6.5 GB used, M1/M2 dead,
 * panel returning seconds later then dying again — LMK killing the
 * process, accessibility rebind reviving it, repeat).
 *
 * While either is on, ColdTuneService keeps a lightweight foreground
 * service (the real protection: normal Android oom priority, never
 * a hand-written negative oom_score_adj that could kill the game)
 * and beats a persisted heartbeat every 5 s. This alarm checks
 * every ~10 s and revives the service if the heartbeat is stale or
 * the service instance is gone, then re-arms. Inexact window alarm:
 * no exact-alarm permission, no wakeup spam. Android may still
 * refuse a background foreground-service start; that refusal is
 * logged, and accessibility rebind + panel open + app resume are
 * the other revival paths.
 */
public class RestartReceiver extends BroadcastReceiver {

    static final String ACTION_WATCHDOG = "dev.kenjiro.coldtune.WATCHDOG";
    private static final long INTERVAL_MS = 10_000;
    private static final long STALE_MS = 12_000;

    static boolean needed(Context ctx) {
        return CacheGuard.isEnabled(ctx) || ColdTuneService.panelSurvival(ctx);
    }

    static void arm(Context ctx) {
        AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        am.setWindow(AlarmManager.ELAPSED_REALTIME_WAKEUP,
                SystemClock.elapsedRealtime() + INTERVAL_MS, 5_000,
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
        if (!needed(ctx)) { disarm(ctx); return; }
        long beat = CacheGuard.heartbeatMs(ctx);
        long age = System.currentTimeMillis() - beat;
        boolean dead = !ColdTuneService.running
                || beat == 0 || age > STALE_MS
                || (CacheGuard.isEnabled(ctx) && !CacheGuard.watching);
        if (dead) {
            try {
                ColdTuneService.refresh(ctx);
            } catch (Exception e) {
                appendLog(ctx, "Survival watchdog: revive refused ("
                        + e.getClass().getSimpleName()
                        + "); accessibility rebind / panel open / app "
                        + "resume will retry.");
            }
        }
        arm(ctx);
    }

    /** Append to the persisted report log without erasing history. */
    private static void appendLog(Context ctx, String line) {
        SharedPreferences prefs =
                ctx.getSharedPreferences("coldtune", Context.MODE_PRIVATE);
        String prev = prefs.getString("lastActionLog", "");
        String next = (prev == null ? "" : prev) + line + "\n";
        if (next.length() > 48 * 1024) {
            next = next.substring(next.length() - 48 * 1024);
        }
        prefs.edit().putString("lastActionLog", next).apply();
    }
}
