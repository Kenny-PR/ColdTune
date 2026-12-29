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
 * the service instance is gone, then re-arms.
 *
 * This alarm is now the fallback, not the primary revival: the
 * tester v1.0.1 spike kill never returned, because an inexact
 * window alarm can be deferred under pressure and Android 13 can
 * refuse the background foreground-service start it attempts.
 * Primary revival is the detached PServer watchdog script in
 * RevivalWatchdog, which starts the service as root. This alarm
 * also re-ensures that script whenever it fires.
 *
 * Exact alarms: SCHEDULE_EXACT_ALARM is declared so the user may
 * grant "Alarms & reminders" in system settings, but ColdTune
 * never prompts for it and never requires it. Only if the grant
 * already exists does arm() use setExactAndAllowWhileIdle;
 * otherwise it stays an inexact window alarm. USE_EXACT_ALARM was
 * evaluated and rejected: it auto-grants, but it is meant for
 * alarm-clock/calendar apps whose core function is exact alarms,
 * which ColdTune is not.
 */
public class RestartReceiver extends BroadcastReceiver {

    static final String ACTION_WATCHDOG = "dev.kenjiro.coldtune.WATCHDOG";
    private static final long INTERVAL_MS = 10_000;
    private static final long STALE_MS = 12_000;

    static boolean needed(Context ctx) {
        return CacheGuard.isEnabled(ctx) || ColdTuneService.panelSurvival(ctx)
                || MemoryShield.isEnabled(ctx) || MemoryShield.isOwned(ctx);
    }

    static void arm(Context ctx) {
        AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        long trigger = SystemClock.elapsedRealtime() + INTERVAL_MS;
        // Exact only when the user has already granted it in system
        // settings; never prompt, never require it. The detached
        // watchdog script is the primary revival either way.
        try {
            if (am.canScheduleExactAlarms()) {
                am.setExactAndAllowWhileIdle(
                        AlarmManager.ELAPSED_REALTIME_WAKEUP,
                        trigger, pending(ctx));
                return;
            }
        } catch (SecurityException ignored) {
            // Grant revoked between check and set: fall through.
        }
        am.setWindow(AlarmManager.ELAPSED_REALTIME_WAKEUP,
                trigger, 5_000, pending(ctx));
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
        if (!needed(ctx)) {
            disarm(ctx);
            RevivalWatchdog.stop(ctx);
            return;
        }
        // If this process is alive to receive the alarm, make sure
        // the primary (detached script) watchdog is launched too.
        RevivalWatchdog.ensure(ctx, false, null);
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
