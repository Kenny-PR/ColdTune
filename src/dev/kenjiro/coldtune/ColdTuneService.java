package dev.kenjiro.coldtune;

import android.app.ActivityManager;
import android.app.ApplicationExitInfo;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.Process;
import android.os.SystemClock;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Foreground service shown while a non-Stock ColdTune mode is active
 * and/or Cache Guard is on: persistent notification with the active
 * mode (Restore Stock action) and/or the Cache Guard watcher, which
 * drops clean file cache via PServer before games run out of memory.
 * One combined notification, never spam.
 *
 * 0.3.0: also executes tile/boot applies (ACTION_APPLY) so the engine's
 * 5 s readback verification runs in a foreground service instead of a
 * short-lived tile/receiver process. Boot applies wait for PServer to
 * come up; every outcome is verified, logged, recorded via
 * ModeController, and reflected on the QS tile. Failures post a plain
 * English error notification and fail safe to Stock.
 */
public class ColdTuneService extends Service {

    public static final String ACTION_SHOW = "dev.kenjiro.coldtune.SHOW";
    public static final String ACTION_RESTORE = "dev.kenjiro.coldtune.RESTORE";
    public static final String ACTION_APPLY = "dev.kenjiro.coldtune.APPLY";
    public static final String ACTION_GUARD = "dev.kenjiro.coldtune.GUARD";
    public static final String ACTION_GUARD_OFF = "dev.kenjiro.coldtune.GUARD_OFF";
    public static final String ACTION_AUTO = "dev.kenjiro.coldtune.AUTO";
    public static final String ACTION_PANEL_OFF = "dev.kenjiro.coldtune.PANEL_OFF";
    public static final String ACTION_SHIELD_OFF = "dev.kenjiro.coldtune.SHIELD_OFF";
    /** Watchdog getevent wake-on-press (panel trigger while dead):
     *  start this service, then open the panel once accessibility
     *  binds. Only sent when the app was absent/stale. */
    public static final String ACTION_OPEN_PANEL = "dev.kenjiro.coldtune.OPEN_PANEL";

    /** True while this service instance is alive; the watchdog reads
     *  it (same process) plus the persisted heartbeat (after death). */
    static volatile boolean running;

    /** RAM-survival (tester 2026-12-28, GameNative 6-6.5 GB used):
     *  the Quick Panel alone must keep a lightweight foreground
     *  service, or the process is only an accessibility listener and
     *  LMK kills it first under memory pressure — M1/M2 then do
     *  nothing until the system rebinds accessibility. A foreground
     *  service lowers oom_score_adj through the normal Android
     *  mechanism; we never write a negative adj ourselves, which
     *  could push the kill onto the game. */
    static boolean panelSurvival(Context ctx) {
        return QuickPanel.isEnabled(ctx) && QuickPanel.ready(ctx);
    }
    public static final String EXTRA_MODE = "mode";
    public static final String EXTRA_WAIT_PSERVER = "waitPServer";
    private static final String CHANNEL_ID = "coldtune_activo";
    private static final int NOTIF_ID = 1001;
    private static final int RESULT_NOTIF_ID = 1002;

    private final StringBuilder actionLog = new StringBuilder();
    private boolean restoring;
    private volatile boolean sameBootRevival;
    private final java.util.concurrent.atomic.AtomicBoolean revivalRestoreStarted =
            new java.util.concurrent.atomic.AtomicBoolean(false);
    /** Mode the notification currently represents (3 = Stock/none). */
    private int foregroundMode = TuneEngine.MODE_STOCK;
    private volatile boolean watcherRunning;
    private Thread watcherThread;
    private final Handler heartbeatHandler = new Handler(Looper.getMainLooper());
    private int heartbeatCount;
    private final Runnable heartbeat = new Runnable() {
        @Override public void run() {
            CacheGuard.beat(ColdTuneService.this);
            // Keep the shield watcher's foreground game fresh during
            // a long session (accessibility bound = game still in
            // front; ColdTune/SystemUI/launcher never replace it).
            if (MemoryShield.isEnabled(ColdTuneService.this)
                    && QuickPanelService.isBound()) {
                MemoryShield.touchForeground(ColdTuneService.this);
            }
            // Every 60 s while survival is needed: re-ensure the
            // detached revival watchdog (covers PServer not being
            // up at boot and a watchdog that died while we were
            // dead; launch itself is throttled inside ensure) and
            // re-arm the fallback alarm.
            if (++heartbeatCount % 30 == 0
                    && RestartReceiver.needed(ColdTuneService.this)) {
                RestartReceiver.arm(ColdTuneService.this);
                RevivalWatchdog.ensure(ColdTuneService.this, false, logSink());
                // FPS HUD self-heal: if it was left on but its service
                // died separately, bring it back within a minute.
                FpsHudService.ensureRunning(ColdTuneService.this);
                QuickPanelService.refreshFloating();
                // Desired mode wins: if caps drifted to Stock/unknown
                // while we were dead or AYN changed them, reapply.
                if (sameBootRevival
                        || ModeController.isBootReapply(ColdTuneService.this)) {
                    ModeController.ensureDesiredMode(
                            ColdTuneService.this, "service heartbeat");
                }
            }
            heartbeatHandler.postDelayed(this, 2_000);
        }
    };

    public static void start(Context ctx, int mode) {
        Intent i = new Intent(ctx, ColdTuneService.class);
        i.setAction(ACTION_SHOW);
        i.putExtra(EXTRA_MODE, mode);
        ctx.startForegroundService(i);
    }

    public static void stop(Context ctx) {
        ctx.stopService(new Intent(ctx, ColdTuneService.class));
    }

    /**
     * Reconcile the foreground service with reality after a mode or
     * Cache Guard change: keeps the watcher + notification alive while
     * a mode is active or the guard is on, stops cleanly otherwise.
     * Callers that used to stop() on Stock use this so restoring Stock
     * never kills an enabled Cache Guard.
     */
    public static void refresh(Context ctx) {
        Intent i = new Intent(ctx, ColdTuneService.class);
        i.setAction(ACTION_GUARD);
        ctx.startForegroundService(i);
    }

    /** Start Auto FPS controller in the foreground service. */
    public static void startAuto(Context ctx) {
        AutoFps.setEnabled(ctx, true);
        Intent i = new Intent(ctx, ColdTuneService.class);
        i.setAction(ACTION_AUTO);
        ctx.startForegroundService(i);
    }

    /** Apply a mode (0..3, Stock = restore) from tile/boot, verified. */
    public static void applyMode(Context ctx, int mode, boolean waitPServer) {
        Intent i = new Intent(ctx, ColdTuneService.class);
        i.setAction(ACTION_APPLY);
        i.putExtra(EXTRA_MODE, mode);
        i.putExtra(EXTRA_WAIT_PSERVER, waitPServer);
        ctx.startForegroundService(i);
    }

    @Override public IBinder onBind(Intent intent) {
        return null;
    }

    @Override public void onCreate() {
        super.onCreate();
        TuneEngine.installCrashCapture(this);
        running = true;
        // Capture before the heartbeat runnable overwrites it: this
        // timestamp is how revival (same boot, process was killed)
        // is told apart from a reboot (heartbeat predates boot).
        long previousHeartbeatMs = CacheGuard.heartbeatMs(this);
        heartbeatHandler.post(heartbeat);
        // LED/fan restore on every service start/restart/revival
        // (code96): saved ColdTune choices reapply themselves;
        // unowned (never set here) is never overridden. LED is
        // not a tune, so this runs even when Custom mode falls
        // back to Stock after a reboot.
        LedRestore.restoreAsync(this, "service start");
        FanRestore.restoreAsync(this, "service start");
        restoreModeAfterRevival(previousHeartbeatMs);
        // Survival evidence: if the previous process died while Cache
        // Guard was on, the heartbeat gap + system exit reason land in
        // Copy report instead of silence (DroidDeck kill, 2026-12-28).
        MemoryShield.reconcile(this, "service start", false);
        if (CacheGuard.isEnabled(this) || panelSurvival(this)
                || MemoryShield.isEnabled(this)) {
            long beat = CacheGuard.heartbeatMs(this);
            long gapS = beat > 0
                    ? (System.currentTimeMillis() - beat) / 1000 : -1;
            CacheGuard.sessionDrops = Math.max(CacheGuard.sessionDrops,
                    CacheGuard.persistedDrops(this));
            logSink().log("ColdTune service started (pid " + Process.myPid()
                    + ", oom_score_adj " + ownOomAdj() + "). "
                    + (MemoryShield.isEnabled(this) ? "Memory Shield on; " : "")
                    + (CacheGuard.isEnabled(this) ? "Cache Guard on; "
                            : panelSurvival(this) ? "Quick panel survival on; " : "")
                    + (gapS >= 0
                            ? "last heartbeat " + gapS + " s ago."
                            : "no previous heartbeat."));
            logLastExitReason();
            CacheGuard.beat(this);
            RestartReceiver.arm(this);
            // Primary revival: detached PServer watchdog script.
            RevivalWatchdog.ensure(this, true, logSink());
            // FPS HUD revival (Kenjiro, 2026-12-28): the watchdog
            // brings this service back after an LMK kill, but the
            // HUD is a separate service whose preference survived
            // while its window did not. Restart it here so it
            // returns on its own; addHudWindow defers if the panel
            // happens to be open and never adds a duplicate.
            restoreHudAfterRevival(true);
        } else {
            // Service started for a mode/tile only, or panel/guard
            // was turned off while we were dead: no survival scope,
            // so no watchdog and no fallback alarm.
            RestartReceiver.disarm(this);
            RevivalWatchdog.stop(this);
            restoreHudAfterRevival(false);
        }
    }

    /**
     * Restart a left-on FPS HUD after revival. Posted briefly so
     * onStartCommand has put this service in the foreground first:
     * starting another foreground service from a still-background
     * process can be refused, which is part of how the HUD stayed
     * dead. ensureRunning is idempotent and defers its window
     * while the quick panel is open.
     */
    private void restoreHudAfterRevival(boolean log) {
        heartbeatHandler.postDelayed(() -> {
            boolean wasRunning = FpsHudService.isRunning();
            if (FpsHudService.ensureRunning(this) && log && !wasRunning) {
                logSink().log("FPS HUD was left on; restarting it "
                        + "with the revived service.");
            }
        }, 750);
    }

    /** Desired mode surviving a process kill: Auto if left on, else
     *  the persisted manual mode. lastMode is the fallback because
     *  detection clears activeModeId when it finds Stock caps (AYN
     *  resets caps while ColdTune is dead); lastMode is only cleared
     *  by a verified user Stock selection, so it never resurrects a
     *  mode the user turned off. -1 = Stock/none. */
    private int desiredModeForRevival() {
        // Central desired-mode logic, incl. Custom crash safety:
        // Custom from a previous boot falls back to Stock here too.
        return ModeController.desiredMode(this);
    }

    /**
     * Mode restore after an LMK kill (Kenjiro, 2026-12-28: process
     * came back but stayed on Stock). AYN/Android can reset caps to
     * Stock while ColdTune is dead, and detection then clears the
     * persisted mode, so nothing reapplied it. On service start in
     * the same boot, if a manual/Auto mode was left active and the
     * readback caps differ, reapply it once through the verified
     * path. A heartbeat from before this boot means reboot: stay
     * Stock unless boot reapply is on (BootReceiver owns that).
     */
    private void restoreModeAfterRevival(long previousHeartbeatMs) {
        if (!revivalRestoreStarted.compareAndSet(false, true)) return;
        int desired = desiredModeForRevival();
        if (desired < 0) return; // user left Stock: never fight it
        long bootEpochMs = System.currentTimeMillis()
                - SystemClock.elapsedRealtime();
        if (previousHeartbeatMs <= 0
                || previousHeartbeatMs < bootEpochMs - 5_000) {
            logSink().log("Mode restore skipped: no same-boot heartbeat "
                    + "(reboot or first start); staying on Stock unless "
                    + "boot reapply is on. Desired was "
                    + ModeController.modeName(desired) + ".");
            return;
        }
        sameBootRevival = true;
        // Desired mode wins, including unknown caps: central
        // reconciler reapplies verified instead of Checking.
        heartbeatHandler.postDelayed(() ->
                ModeController.ensureDesiredMode(this, "revival"), 750);
    }

    private String ownOomAdj() {
        try {
            java.io.FileInputStream in =
                    new java.io.FileInputStream("/proc/self/oom_score_adj");
            byte[] b = new byte[16];
            int n = in.read(b);
            in.close();
            return n > 0 ? new String(b, 0, n).trim() : "?";
        } catch (Exception e) {
            return "?";
        }
    }

    private void logLastExitReason() {
        try {
            ActivityManager am = (ActivityManager)
                    getSystemService(ACTIVITY_SERVICE);
            if (am == null) return;
            java.util.List<ApplicationExitInfo> exits =
                    am.getHistoricalProcessExitReasons(getPackageName(), 0, 1);
            if (exits == null || exits.isEmpty()) return;
            ApplicationExitInfo e = exits.get(0);
            long ageS = (System.currentTimeMillis() - e.getTimestamp()) / 1000;
            if (ageS > 6 * 3600) return;
            String reason;
            switch (e.getReason()) {
                case ApplicationExitInfo.REASON_LOW_MEMORY:
                    reason = "LOW MEMORY (killed under memory pressure)"; break;
                case ApplicationExitInfo.REASON_SIGNALED:
                    reason = "SIGNALED (signal " + e.getStatus() + ")"; break;
                case ApplicationExitInfo.REASON_CRASH:
                    reason = "CRASH"; break;
                case ApplicationExitInfo.REASON_ANR:
                    reason = "ANR"; break;
                case ApplicationExitInfo.REASON_USER_REQUESTED:
                    reason = "user requested"; break;
                case ApplicationExitInfo.REASON_OTHER:
                    reason = "other"; break;
                default:
                    reason = "code " + e.getReason(); break;
            }
            logSink().log("Previous ColdTune process exit " + ageS
                    + " s ago: " + reason
                    + (e.getDescription() != null
                            ? " — " + e.getDescription() : "") + ".");
        } catch (Exception ignored) { }
    }

    @Override public void onTaskRemoved(Intent rootIntent) {
        // Swiping the app away must not silently kill Cache Guard:
        // log it and let the watchdog revive the service.
        if (CacheGuard.isEnabled(this) || panelSurvival(this)
                || MemoryShield.isEnabled(this)) {
            logSink().log("App task removed while survival service on; "
                    + "watchdog will revive the service.");
            CacheGuard.beat(this);
            RestartReceiver.arm(this);
            RevivalWatchdog.ensure(this, true, logSink());
        }
        super.onTaskRemoved(rootIntent);
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        ensureChannel();
        if (CacheGuard.isEnabled(this)) startWatcher();
        String action = intent != null ? intent.getAction() : null;
        if (ACTION_OPEN_PANEL.equals(action)) {
            startForegroundWith(persistedMode(), null);
            refreshForeground();
            openPanelWhenBound(0);
            return START_STICKY;
        }
        if (ACTION_PANEL_OFF.equals(action)) {
            QuickPanel.setEnabled(this, false);
            QuickPanelService.closeIfOpen();
            QuickPanelService.refreshFloating();
            startForegroundWith(persistedMode(), null);
            refreshForeground();
            return START_STICKY;
        }
        if (ACTION_SHIELD_OFF.equals(action)) {
            startForegroundWith(persistedMode(), null);
            logSink().log("Memory Shield turn-off from notification; restoring original Android memory settings.");
            MemoryShield.disable(this, (success, message) -> {
                logSink().log("Memory Shield notification off: " + message);
                new Handler(Looper.getMainLooper()).post(this::refreshForeground);
            });
            refreshForeground();
            return START_STICKY;
        }
        if (ACTION_GUARD_OFF.equals(action)) {
            CacheGuard.setEnabled(this, false);
            startForegroundWith(persistedMode(), null);
            refreshForeground();
            return START_STICKY;
        }
        if (ACTION_AUTO.equals(action)) {
            startForegroundWith(TuneEngine.MODE_AUTO, null);
            refreshForeground();
            return START_STICKY;
        }
        if (ACTION_GUARD.equals(action)) {
            // Must call startForeground promptly; refreshForeground
            // stops the service again if nothing needs it.
            startForegroundWith(persistedMode(), null);
            refreshForeground();
            return START_STICKY;
        }
        if (ACTION_RESTORE.equals(action)) {
            // Must call startForeground promptly after startForegroundService.
            startForegroundWith(currentModeFromState(), null);
            doRestore();
            return START_STICKY;
        }
        if (ACTION_APPLY.equals(action)) {
            int mode = intent.getIntExtra(EXTRA_MODE, -1);
            boolean wait = intent.getBooleanExtra(EXTRA_WAIT_PSERVER, false);
            if (mode < 0 || (mode > 3 && mode != TuneEngine.MODE_CUSTOM))
                mode = TuneEngine.MODE_STOCK;
            // Must call startForeground promptly; title does not claim the
            // mode is active until verification succeeds.
            int capsMode = ModeController.isManualMode(mode)
                    ? mode : currentModeFromState();
            startForegroundWith(capsMode,
                    (mode == TuneEngine.MODE_STOCK
                            ? "Restoring Stock… verifying values and permissions."
                            : "Applying " + ModeController.modeName(mode)
                                    + "… verifying the limits land exactly."),
                    mode == TuneEngine.MODE_STOCK
                            ? "ColdTune · Restoring Stock"
                            : "ColdTune · Applying " + ModeController.modeName(mode));
            doApply(mode, wait);
            return START_STICKY;
        }
        int mode = intent != null ? intent.getIntExtra(EXTRA_MODE, -1) : -1;
        if (mode < 0 || (mode > 2 && mode != TuneEngine.MODE_AUTO
                && mode != TuneEngine.MODE_CUSTOM)) mode = persistedMode();
        foregroundMode = mode;
        startForegroundWith(mode, null);
        refreshForeground();
        return START_STICKY;
    }

    /** OPEN_PANEL from the watchdog getevent watcher: the press
     *  that woke us should open the panel, not be lost. Wait up to
     *  5 s for the accessibility service to bind, open once if
     *  closed, and log the outcome either way. */
    private void openPanelWhenBound(int waitedMs) {
        if (QuickPanelService.openIfClosed()) {
            logSink().log("OPEN_PANEL: panel opened after wake press"
                    + " (waited " + waitedMs + " ms for accessibility).");
            return;
        }
        if (QuickPanelService.isPanelOpen()) {
            logSink().log("OPEN_PANEL: panel already open; nothing to do.");
            return;
        }
        if (waitedMs >= 5_000) {
            logSink().log("OPEN_PANEL: accessibility never bound within 5 s; "
                    + "panel not opened. Check Quick Panel accessibility "
                    + "is still enabled.");
            return;
        }
        heartbeatHandler.postDelayed(
                () -> openPanelWhenBound(waitedMs + 250), 250);
    }

    private int currentModeFromState() {
        TuneEngine.State s = TuneEngine.loadState(this);
        int idx = TuneEngine.modeIndex(s.activeModeId);
        return ModeController.isManualMode(idx)
                ? idx : TuneEngine.MODE_EQUILIBRADO;
    }

    /** Persisted active mode 0..2, or Stock when none is recorded.
     *  Unlike currentModeFromState this never invents Balanced, so a
     *  Cache-Guard-only notification cannot claim a mode is active. */
    private int persistedMode() {
        String id = TuneEngine.loadState(this).activeModeId;
        if (TuneEngine.AUTO_ID.equals(id) || AutoFps.isEnabled(this)) {
            return TuneEngine.MODE_AUTO;
        }
        int idx = TuneEngine.modeIndex(id);
        return ModeController.isManualMode(idx) ? idx : TuneEngine.MODE_STOCK;
    }

    private void ensureChannel() {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm != null) { // create/update so the English name replaces the old one
            NotificationChannel ch = new NotificationChannel(CHANNEL_ID,
                    "ColdTune active", NotificationManager.IMPORTANCE_LOW);
            ch.setDescription("Shows the active limit mode and Cache Guard, "
                    + "and lets you restore Stock.");
            nm.createNotificationChannel(ch);
        }
    }

    private Notification buildNotification(int mode, String overrideText) {
        return buildNotification(mode, overrideText, null);
    }

    /**
     * One combined notification: mode active (caps + Restore Stock),
     * Cache Guard only (watcher status + Turn off), or both (caps line
     * plus guard status). A null title is derived from that state; the
     * apply/restore flows pass explicit transient titles.
     */
    private Notification buildNotification(int mode, String overrideText, String title) {
        boolean guard = CacheGuard.isEnabled(this);
        boolean panel = panelSurvival(this);
        boolean shield = MemoryShield.isEnabled(this);
        boolean auto = mode == TuneEngine.MODE_AUTO;
        boolean modeActive = ModeController.isManualMode(mode) || auto;
        if (title == null) {
            title = auto
                    ? "ColdTune · Auto " + AutoFps.target(this) + " FPS"
                    : modeActive
                    ? "ColdTune · " + ModeController.modeName(mode) + " active"
                    : guard ? "ColdTune · Cache Guard"
                    : shield ? "ColdTune · Memory Shield"
                    : "ColdTune · Quick panel ready";
        }
        Intent open = new Intent(this, MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent openPi = PendingIntent.getActivity(this, 1, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        String body;
        if (overrideText != null) {
            body = overrideText;
        } else if (auto) {
            body = AutoFps.statusLine(this) + ". "
                    + (AutoFps.lastFps > 0
                            ? String.format(Locale.US, "Now %.0f FPS, %.0f%% late. ",
                                    AutoFps.lastFps, AutoFps.lastLatePct)
                            : "Measuring frame rate. ")
                    + "Restore Stock stops Auto.";
            if (guard) body += " " + CacheGuard.statusShort() + ".";
        } else if (modeActive) {
            long[] mc = mode == TuneEngine.MODE_CUSTOM
                    ? TuneEngine.customCaps(this) : TuneEngine.modeCaps(mode);
            StringBuilder capLine = new StringBuilder();
            for (int i = 0; i < mc.length; i++) {
                if (i > 0) capLine.append(" / ");
                capLine.append(String.format(Locale.US, "%.2f", mc[i] / 1_000_000.0));
            }
            body = "Caps " + capLine + " GHz · GPU "
                    + (mode == TuneEngine.MODE_CUSTOM
                            ? TuneEngine.customGpu(this)
                            : TuneEngine.modeGpu(mode)) / 1_000_000
                    + " MHz. Stays until Stock or restart.";
            if (guard) body += " " + CacheGuard.statusShort() + ".";
        } else if (!guard && panel) {
            body = QuickPanel.triggerSummary(this)
                    + " opens the panel in game. Kept alive so "
                    + "it still answers when memory is nearly full.";
        } else {
            body = CacheGuard.sessionDrops > 0
                    ? "Watching memory while you play. "
                            + CacheGuard.statusShort()
                            + ", last freed " + Math.max(0, CacheGuard.lastFreedMb)
                            + " MB of file cache."
                    : "Watching memory while you play. Frees clean file "
                            + "cache before games run out of memory.";
        }
        if (shield && overrideText == null) {
            body += " Memory Shield on: Android memory kills can only "
                    + "close background apps, not your game or ColdTune.";
        }
        Theme.load(this);
        Notification.Builder b = new Notification.Builder(this, CHANNEL_ID)
                .setColor(Theme.accent())
                .setSmallIcon(getResources().getIdentifier(
                            "ic_status_gauge", "drawable", getPackageName()))
                .setContentTitle(title)
                .setContentText(body)
                .setStyle(new Notification.BigTextStyle().bigText(body))
                .setOngoing(true)
                .setCategory(Notification.CATEGORY_SERVICE)
                .setForegroundServiceBehavior(
                        Notification.FOREGROUND_SERVICE_IMMEDIATE)
                .setContentIntent(openPi)
                .addAction(new Notification.Action.Builder(null, "Open", openPi).build());
        if (modeActive) {
            Intent restore = new Intent(this, ColdTuneService.class);
            restore.setAction(ACTION_RESTORE);
            PendingIntent restorePi = PendingIntent.getService(this, 2, restore,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            b.addAction(new Notification.Action.Builder(
                    null, "Restore Stock", restorePi).build());
        } else if (guard) {
            Intent off = new Intent(this, ColdTuneService.class);
            off.setAction(ACTION_GUARD_OFF);
            PendingIntent offPi = PendingIntent.getService(this, 4, off,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            b.addAction(new Notification.Action.Builder(
                    null, "Turn off", offPi).build());
        } else if (panel) {
            Intent off = new Intent(this, ColdTuneService.class);
            off.setAction(ACTION_PANEL_OFF);
            PendingIntent offPi = PendingIntent.getService(this, 5, off,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            b.addAction(new Notification.Action.Builder(
                    null, "Turn off panel", offPi).build());
        }
        if (shield) {
            Intent off = new Intent(this, ColdTuneService.class);
            off.setAction(ACTION_SHIELD_OFF);
            PendingIntent offPi = PendingIntent.getService(this, 6, off,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            b.addAction(new Notification.Action.Builder(
                    null, "Shield off", offPi).build());
        }
        return b.build();
    }

    private void startForegroundWith(int mode, String overrideText) {
        startForegroundWith(mode, overrideText, null);
    }

    private void startForegroundWith(int mode, String overrideText, String title) {
        Notification n = buildNotification(mode, overrideText, title);
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(NOTIF_ID, n);
        }
    }


    /**
     * Keep exactly what is needed alive: watcher thread while Cache
     * Guard is on, foreground notification while a mode is active or
     * the guard is on, clean stop otherwise. Safe to call repeatedly.
     */
    private void refreshForeground() {
        boolean guard = CacheGuard.isEnabled(this);
        boolean panel = panelSurvival(this);
        boolean shield = MemoryShield.isEnabled(this);
        boolean auto = AutoFps.isEnabled(this);
        int mode = persistedMode();
        foregroundMode = mode;
        if (guard) startWatcher(); else stopWatcher();
        if (guard || panel || shield) {
            RestartReceiver.arm(this);
            RevivalWatchdog.ensure(this, false, logSink());
        } else {
            // Panel+guard+shield all off: stop file makes the detached
            // watchdog exit within one 2 s loop, even if a mode
            // keeps this foreground service alive.
            RestartReceiver.disarm(this);
            RevivalWatchdog.stop(this);
        }
        if (auto) {
            AutoFps.start(this, logSink(), () ->
                    new Handler(Looper.getMainLooper()).post(
                            () -> startForegroundWith(persistedMode(), null)));
        } else {
            AutoFps.stop();
        }
        if (ModeController.isManualMode(mode)
                || mode == TuneEngine.MODE_AUTO || guard || panel || shield) {
            startForegroundWith(mode, null);
        } else {
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf();
        }
    }

    private synchronized void startWatcher() {
        if (watcherRunning) return;
        watcherRunning = true;
        CacheGuard.watching = true;
        watcherThread = new Thread(this::watchLoop, "coldtune-cache-guard");
        watcherThread.start();
        logSink().log("Cache Guard on: watching MemAvailable/Cached every 2 s "
                + "(screen on only, spaced drops: gentle 60 s, firm 30 s, "
                + "critical 20 s, low-yield backoff; gentle/firm off while "
                + "Memory Shield is on).");
    }

    private synchronized void stopWatcher() {
        if (!watcherRunning) return;
        watcherRunning = false;
        CacheGuard.watching = false;
        Thread t = watcherThread;
        watcherThread = null;
        if (t != null) t.interrupt();
        logSink().log("Cache Guard off: watcher stopped ("
                + CacheGuard.sessionDrops + " drops this session).");
    }

    @Override public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        // Shed what we can before LMK chooses us: cap the in-memory
        // log and drop the closed panel's view hierarchy. The game
        // keeps its memory; we only shrink ourselves.
        if (level >= TRIM_MEMORY_RUNNING_LOW) {
            synchronized (actionLog) { capActionLogLocked(); }
            QuickPanelService.trimMemory();
            FpsMeter.trimMemory();
        }
    }

    @Override public void onDestroy() {
        running = false;
        heartbeatHandler.removeCallbacks(heartbeat);
        AutoFps.stop();
        boolean guard = CacheGuard.isEnabled(this) || panelSurvival(this)
                || MemoryShield.isEnabled(this);
        watcherRunning = false;
        CacheGuard.watching = false;
        Thread wt = watcherThread;
        watcherThread = null;
        if (wt != null) wt.interrupt();
        if (guard) {
            // Destroyed while guard still on = system pressure or task
            // removal, not user intent. Leave evidence + watchdog.
            logSink().log("ColdTune service destroyed while survival "
                    + "still needed; watchdog armed for revival.");
            CacheGuard.beat(this);
            RestartReceiver.arm(this);
            RevivalWatchdog.ensure(this, true, logSink());
        }
        super.onDestroy();
    }

    /**
     * Poll loop. Baseline = cache level at start / after a drop; only
     * cache accumulated above it counts as "new", so residual cache a
     * drop leaves behind (in-use code) is never chased again. Pauses
     * while the screen is off and re-baselines on wake, so sleep-time
     * accumulation cannot trigger an instant drop.
     */
    private void watchLoop() {
        PowerManager pm = (PowerManager) getSystemService(POWER_SERVICE);
        long lastBeatMs = 0;
        long baselineCachedKb = -1;
        boolean wasInteractive = true;
        String lastForeground = "";
        while (watcherRunning) {
            try {
                Thread.sleep(CacheGuard.POLL_MS);
            } catch (InterruptedException e) {
                break;
            }
            if (!watcherRunning || !CacheGuard.isEnabled(this)) break;
            long beatNow = System.currentTimeMillis();
            if (beatNow - lastBeatMs >= 2_000) {
                lastBeatMs = beatNow;
                CacheGuard.beat(this);
            }
            boolean interactive = pm == null || pm.isInteractive();
            if (!interactive) {
                wasInteractive = false;
                continue;
            }
            long[] mem = CacheGuard.memInfoKb();
            long availKb = mem[0], freeKb = mem[1];
            long cachedKb = mem[2], swapFreeKb = mem[3];
            if (availKb < 0 || cachedKb < 0) continue;
            if (baselineCachedKb < 0 || !wasInteractive) {
                baselineCachedKb = cachedKb;
                wasInteractive = true;
                continue;
            }
            String fg = QuickPanelService.foregroundPackage();
            if (fg != null && !fg.isEmpty() && !fg.equals(lastForeground)) {
                if (!lastForeground.isEmpty()) {
                    CacheGuard.resetBackoff("foreground change");
                    baselineCachedKb = cachedKb;
                    logSink().log("Cache Guard: foreground changed to " + fg
                            + "; backoff reset, cache baseline reset.");
                }
                lastForeground = fg;
            }
            if (availKb > CacheGuard.AVAIL_RECOVER_KB
                    && (CacheGuard.cooldownMultiplier > 1
                        || CacheGuard.suppressUntilMs > System.currentTimeMillis())) {
                CacheGuard.resetBackoff("avail recovered");
                baselineCachedKb = cachedKb;
                logSink().log("Cache Guard: available RAM recovered to "
                        + (availKb / 1024) + " MB; backoff reset.");
            }
            if (cachedKb < baselineCachedKb) baselineCachedKb = cachedKb;
            long newCacheKb = cachedKb - baselineCachedKb;
            long now = System.currentTimeMillis();
            int rule = CacheGuard.ruleFor(availKb, freeKb, cachedKb,
                    newCacheKb, now, CacheGuard.lastDropAtMs,
                    MemoryShield.isEnabled(this),
                    CacheGuard.sharedLastDropMs(this),
                    CacheGuard.cooldownMultiplier,
                    CacheGuard.suppressUntilMs);
            if (rule == 0) continue;
            baselineCachedKb = dropCache(rule, availKb, freeKb, cachedKb,
                    swapFreeKb, newCacheKb);
        }
        CacheGuard.watching = false;
    }

    /**
     * One drop through the proven PServer channel. Never auto-retried;
     * verified by before/after readings logged with available RAM.
     * Returns the new cache baseline. Cooldown + shared timestamp are
     * set even on failure so nothing can spam or double-drop.
     */
    private long dropCache(int rule, long availBeforeKb, long freeBeforeKb,
                           long cachedBeforeKb, long swapFreeKb,
                           long newCacheKb) {
        TuneEngine.LogSink sink = logSink();
        String ruleName = rule == 5 ? "emergency" : rule == 4 ? "critical"
                : rule == 3 ? "firm" : "gentle";
        sink.log("Cache Guard rule " + rule + " (" + ruleName + "): avail "
                + (availBeforeKb / 1024) + " MB, free "
                + (freeBeforeKb >= 0 ? freeBeforeKb / 1024 : -1) + " MB, cached "
                + (cachedBeforeKb / 1024) + " MB (new "
                + (newCacheKb / 1024) + " MB), swapFree "
                + (swapFreeKb >= 0 ? swapFreeKb / 1024 : -1) + " MB, shield="
                + (MemoryShield.isEnabled(this) ? "on" : "off")
                + ". Dropping clean file cache.");
        CacheGuard.lastDropAtMs = System.currentTimeMillis();
        CacheGuard.markSharedDrop(this, "in-app-rule" + rule);
        boolean sent = TuneEngine.transactPServer(
                "echo 1 > /proc/sys/vm/drop_caches", sink);
        try { Thread.sleep(700); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        long[] after = CacheGuard.memInfoKb();
        long availAfterKb = after[0], freeAfterKb = after[1];
        long cachedAfterKb = after[2];
        long freedMb = cachedAfterKb >= 0
                ? Math.max(0, (cachedBeforeKb - cachedAfterKb) / 1024) : 0;
        CacheGuard.sessionDrops++;
        CacheGuard.lastFreedMb = freedMb;
        String backoff = CacheGuard.noteDropYield(freedMb,
                System.currentTimeMillis());
        sink.log("Cache Guard drop " + (sent ? "sent" : "NOT sent (PServer)")
                + ": avail " + (availBeforeKb / 1024) + " -> "
                + (availAfterKb >= 0 ? availAfterKb / 1024 : -1) + " MB, free "
                + (freeBeforeKb >= 0 ? freeBeforeKb / 1024 : -1) + " -> "
                + (freeAfterKb >= 0 ? freeAfterKb / 1024 : -1) + " MB, cached "
                + (cachedBeforeKb / 1024) + " -> "
                + (cachedAfterKb >= 0 ? cachedAfterKb / 1024 : -1)
                + " MB (freed ~" + freedMb + " MB, drop #"
                + CacheGuard.sessionDrops + " this session)." + backoff);
        new Handler(Looper.getMainLooper()).post(() -> {
            if (CacheGuard.isEnabled(this)) {
                startForegroundWith(persistedMode(), null);
            }
        });
        return cachedAfterKb >= 0 ? cachedAfterKb : cachedBeforeKb;
    }

    private boolean actionLogLoaded;
    private static final SimpleDateFormat LOG_TIME =
            new SimpleDateFormat("HH:mm:ss", Locale.US);
    private static final int ACTION_LOG_MAX = 48 * 1024;

    /** Keep the log bounded: under RAM pressure an ever-growing
     *  StringBuilder + full rewrite per line works against us. */
    private void capActionLogLocked() {
        if (actionLog.length() <= ACTION_LOG_MAX) return;
        int cut = actionLog.length() - ACTION_LOG_MAX;
        int nl = actionLog.indexOf("\n", cut);
        actionLog.delete(0, nl >= 0 ? nl + 1 : cut);
    }

    private TuneEngine.LogSink logSink() {
        return line -> {
            synchronized (actionLog) {
                if (!actionLogLoaded) {
                    // Keep earlier apply/restore lines in the report
                    // when this service instance starts fresh (guard).
                    actionLogLoaded = true;
                    String prev = getSharedPreferences("coldtune", MODE_PRIVATE)
                            .getString("lastActionLog", "");
                    if (prev != null && !prev.isEmpty()) {
                        actionLog.append(prev);
                        if (!prev.endsWith("\n")) actionLog.append('\n');
                    }
                }
                actionLog.append(LogFmt.lines(line));
                capActionLogLocked();
                TuneEngine.saveActionLog(this, actionLog.toString());
            }
        };
    }

    private void postResultNotification(String title, String text) {
        NotificationManager nm =
                (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (nm == null) return;
        Intent open = new Intent(this, MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent openPi = PendingIntent.getActivity(this, 3, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        nm.notify(RESULT_NOTIF_ID, new Notification.Builder(this, CHANNEL_ID)
                .setSmallIcon(getResources().getIdentifier(
                            "ic_status_gauge", "drawable", getPackageName()))
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setContentIntent(openPi)
                .setAutoCancel(true)
                .build());
    }

    /** Tile/boot apply: verified through the engine, never fake success. */
    private void doApply(final int mode, final boolean waitPServer) {
        if (!ModeController.APPLYING.compareAndSet(false, true)) return;
        new Thread(() -> {
            TuneEngine.LogSink sink = logSink();
            try {
                sink.log((waitPServer ? "Reapply on boot" : "Quick tile")
                        + ": apply " + ModeController.modeName(mode) + " directly.");
                if (waitPServer) {
                    long deadline = System.currentTimeMillis() + 45_000;
                    while (!TuneEngine.pServerAlive()
                            && System.currentTimeMillis() < deadline) {
                        try { Thread.sleep(2000); }
                        catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            break;
                        }
                    }
                    sink.log("PServer alive after boot wait="
                            + TuneEngine.pServerAlive());
                }
                TuneEngine.Result r = ModeController.applyVerified(this, mode, sink);
                new Handler(Looper.getMainLooper()).post(() -> {
                    ModeController.APPLYING.set(false);
                    ModeController.requestTileUpdate(this);
                    if (r.success && ModeController.isManualMode(mode)) {
                        startForegroundWith(mode, null);
                    } else if (r.success) {
                        postResultNotification("ColdTune · Stock restored", ModeController.english(r.message));
                        refreshForeground();
                    } else {
                        postResultNotification("ColdTune · Could not apply "
                                + ModeController.modeName(mode), ModeController.english(r.message));
                        int real = ModeController.currentRealMode(this);
                        if (ModeController.isManualMode(real)) {
                            startForegroundWith(real,
                                    "Could not apply " + ModeController.modeName(mode)
                                            + ": " + ModeController.english(r.message));
                        } else {
                            refreshForeground();
                        }
                    }
                });
            } catch (Exception e) {
                ModeController.APPLYING.set(false);
                sink.log("ERROR applying from tile/boot: "
                        + e.getClass().getSimpleName() + ": " + e.getMessage());
                new Handler(Looper.getMainLooper()).post(() -> {
                    ModeController.requestTileUpdate(this);
                    postResultNotification("ColdTune · Could not apply "
                                    + ModeController.modeName(mode),
                            "Something failed (" + e.getClass().getSimpleName()
                                    + "). Nothing changed; open ColdTune to check.");
                    int real = ModeController.currentRealMode(this);
                    if (ModeController.isManualMode(real)) {
                        startForegroundWith(real, null);
                    } else {
                        refreshForeground();
                    }
                });
            }
        }, "coldtune-apply-service").start();
    }

    private void doRestore() {
        if (restoring) return;
        restoring = true;
        int mode = currentModeFromState();
        startForegroundWith(mode, "Restoring Stock… verifying values and permissions.");
        new Thread(() -> {
            TuneEngine.LogSink sink = logSink();
            sink.log("Restore requested from the notification.");
            // applyVerified(Stock) records Stock (clears boot target) and
            // refreshes the QS tile on verified success.
            TuneEngine.Result r = ModeController.applyVerified(
                    this, TuneEngine.MODE_STOCK, sink);
            new Handler(Looper.getMainLooper()).post(() -> {
                restoring = false;
                ModeController.requestTileUpdate(this);
                if (r.success) {
                    postResultNotification("ColdTune · Stock restored", ModeController.english(r.message));
                    refreshForeground();
                } else {
                    startForegroundWith(currentModeFromState(),
                            "Could not restore: " + ModeController.english(r.message));
                }
            });
        }, "coldtune-restore").start();
    }
}
