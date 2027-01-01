package dev.kenjiro.coldtune;

import android.app.ActivityManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.os.Build;
import android.provider.Settings;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Memory Shield (experimental, Portal 2 only): changes lmkd's
 * critical kill threshold from adj 0 to adj 201 through
 * device_config lmkd_native, so Android's low-memory killer can
 * only terminate processes at adj >= 201. The foreground game
 * (adj 0) and ColdTune (observed adj 100 on Kenjiro's Portal)
 * are protected equally; cached/background processes remain
 * killable. Proven reversible on his firmware 2026-12-29:
 * use_new_strategy=false, critical=201, kill_timeout_ms=101
 * (reload trigger last), readback exact, restore by putting the
 * stock value then deleting each override, back to nulls.
 *
 * This is a global system change, so it is off by default,
 * gated to the exact proven Portal 2 configuration, refuses to
 * overwrite foreign lmkd_native values, restores only values
 * that are exactly ours (or a partial ours from an interrupted
 * apply), and never writes oom_score_adj or setprop. The root
 * watcher in RevivalWatchdog is the safety net while it is on:
 * cache drops and background-app closes before memory runs out,
 * never the foreground game or ColdTune. Extreme pressure can
 * still freeze the device or invoke the kernel OOM killer.
 */
final class MemoryShield {

    private static final String PREFS = "coldtune_prefs";
    private static final String KEY_ENABLED = "memoryShield";
    private static final String KEY_OWNED = "memoryShieldOwned";
    private static final String KEY_STATE = "memoryShieldState";
    private static final String KEY_LAST_RESULT = "memoryShieldLastResult";
    private static final String KEY_LAST_EPOCH = "memoryShieldLastEpoch";
    private static final String KEY_SNAPSHOT = "memoryShieldSnapshot";
    private static final String KEY_GATE = "memoryShieldGate";

    static final String STATE_NAME = "memory-shield.state";
    static final String FOREGROUND_NAME = "memory-shield.foreground";
    static final String CANDIDATES_NAME = "memory-shield.candidates";
    static final String WATCHER_STATE_NAME = "memory-shield.watcher";
    private static final String SCRIPT_NAME = "memory-shield.sh";
    private static final String RESULT_NAME = "memory-shield-result.txt";

    private static final AtomicBoolean BUSY = new AtomicBoolean(false);
    private static volatile long lastReconcileMs;
    private static volatile Boolean gateCache;
    private static volatile String gateReasonCache = "";

    interface Callback {
        void done(boolean success, String message);
    }

    private MemoryShield() { }

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** Watchdog-shared files live in INTERNAL files dir: that is
     *  where RevivalWatchdog's script looks. Code69 wrote state/
     *  foreground/candidates to external files dir, so the watcher
     *  never saw the foreground game/candidates and the report
     *  falsely said watcher=no-actions-yet (Kenjiro log 2026-12-29). */
    private static File internalDir(Context ctx) {
        return ctx.getFilesDir();
    }

    static boolean isEnabled(Context ctx) {
        return prefs(ctx).getBoolean(KEY_ENABLED, false);
    }

    static boolean isOwned(Context ctx) {
        return prefs(ctx).getBoolean(KEY_OWNED, false);
    }

    static boolean isBusy() {
        return BUSY.get();
    }

    static String state(Context ctx) {
        return prefs(ctx).getString(KEY_STATE, "off");
    }

    static String lastResult(Context ctx) {
        return prefs(ctx).getString(KEY_LAST_RESULT, "");
    }

    /**
     * Local compatibility gate for the Settings row. The root
     * script re-checks every value before any write; this only
     * decides whether the toggle is offered. Cached because
     * getprop spawns a process per property.
     */
    static boolean available(Context ctx) {
        Boolean cached = gateCache;
        if (cached != null) return cached;
        if (android.os.Looper.myLooper()
                == android.os.Looper.getMainLooper()) {
            // ANR fix (code87): gateFailure spawns getprop per
            // property. Main-thread row refreshes must not pay
            // that; warm the cache in the background and answer
            // provisionally. The root script re-checks every
            // gate value before any write, so a provisional
            // "available" can never apply on a wrong device.
            final Context app = ctx.getApplicationContext();
            new Thread(() -> available(app), "coldtune-shield-gate")
                    .start();
            return true;
        }
        String reason = gateFailure(ctx);
        gateReasonCache = reason;
        gateCache = reason.isEmpty();
        return gateCache;
    }

    static String gateReason(Context ctx) {
        available(ctx);
        return gateReasonCache;
    }

    private static String gateFailure(Context ctx) {
        if (!"AYN".equalsIgnoreCase(Build.MANUFACTURER)) {
            return "manufacturer " + Build.MANUFACTURER;
        }
        if (Build.MODEL == null || !Build.MODEL.contains("Portal")) {
            return "model " + Build.MODEL;
        }
        if (Build.VERSION.SDK_INT != 33) {
            return "Android SDK " + Build.VERSION.SDK_INT;
        }
        if (!"QCS8550".equals(TuneEngine.socModel())) {
            return "chip " + TuneEngine.socModel();
        }
        String[][] expected = {
                {"ro.lmk.critical", "0"},
                {"ro.lmk.medium", "800"},
                {"ro.lmk.low", "1001"},
                {"ro.lmk.use_psi", "true"},
                {"ro.lmk.use_minfree_levels", "false"},
                {"ro.lmk.kill_timeout_ms", "100"},
        };
        for (String[] e : expected) {
            String actual = TuneEngine.getProp(e[0]);
            if (!e[1].equals(actual)) {
                return e[0] + "=" + actual + " (expected " + e[1] + ")";
            }
        }
        if (!new File("/system/bin/lmkd").canExecute()) {
            return "/system/bin/lmkd missing";
        }
        if (!TuneEngine.pServerAlive()) return "PServer unavailable";
        return "";
    }

    static String subtitle(Context ctx) {
        if (BUSY.get()) {
            return isEnabled(ctx)
                    ? "Memory Shield working… verifying with Android"
                    : "Memory Shield restoring… verifying with Android";
        }
        if (!available(ctx)) {
            return "Not available on this device · " + gateReason(ctx);
        }
        String st = state(ctx);
        if (isEnabled(ctx) && "on".equals(st)) {
            return "On · protected · game and ColdTune stay alive";
        }
        if ("error".equals(st)) {
            String r = lastResult(ctx);
            return "Error · " + (r.isEmpty() ? "check Copy report" : r);
        }
        return "Protects ColdTune and your game from Android memory kills";
    }

    /** Enable after the warning confirm. Async; callback on worker. */
    static void enable(Context ctx, Callback cb) {
        run(ctx, "apply", true, cb);
    }

    /** Disable direct: restore immediately. Async. */
    static void disable(Context ctx, Callback cb) {
        run(ctx, "restore", false, cb);
    }

    /**
     * Reconcile persisted intent with the real config: shield on
     * verifies/reapplies, shield off with an owned leftover
     * restores it. Throttled unless forced (boot, toggle).
     */
    static void reconcile(Context ctx, String why, boolean force) {
        boolean on = isEnabled(ctx);
        boolean owned = isOwned(ctx);
        if (!on && !owned) return;
        long now = System.currentTimeMillis();
        if (!force && now - lastReconcileMs < 30_000) return;
        lastReconcileMs = now;
        appendLog(ctx, "Memory Shield reconcile (" + why + "): pref="
                + (on ? "on" : "off") + " owned=" + owned + ".");
        run(ctx, on ? "apply" : "restore", on, null);
    }

    private static void run(Context ctx, String action, boolean turningOn,
                            Callback cb) {
        if (!BUSY.compareAndSet(false, true)) {
            if (cb != null) cb.done(false, "Memory Shield is already working.");
            return;
        }
        final Context app = ctx.getApplicationContext();
        // Persist intent + ownership synchronously BEFORE any
        // write, so a kill/crash mid-apply reconciles on return
        // instead of leaving an unowned global config behind.
        prefs(app).edit()
                .putBoolean(KEY_ENABLED, turningOn)
                .putBoolean(KEY_OWNED, true)
                .putString(KEY_STATE, turningOn ? "applying" : "restoring")
                .commit();
        new Thread(() -> {
            // ANR fix (code87): candidate list is a PackageManager
            // scan of every installed app; it used to run on the
            // caller's thread (main, from app resume reconcile).
            writeStateFile(app);
            writeCandidates(app);
            Result r;
            try {
                r = runScript(app, action);
            } catch (Exception e) {
                r = new Result();
                r.success = false;
                r.classification = "error";
                r.message = e.getClass().getSimpleName() + ": " + e.getMessage();
            }
            boolean success = r.success;
            String newState;
            boolean owned;
            if (turningOn) {
                newState = success ? "on" : "error";
                // Foreign refusal: nothing of ours exists, clear
                // ownership. Partial/ours with failed restore:
                // keep ownership so reconcile-off retries.
                owned = success || "ours".equals(r.classification)
                        || "partial".equals(r.classification);
                if (!success) {
                    prefs(app).edit().putBoolean(KEY_ENABLED, false).commit();
                }
            } else {
                newState = success ? "off" : "error";
                owned = !success && ("ours".equals(r.classification)
                        || "partial".equals(r.classification));
                if (!success && "foreign".equals(r.classification)) {
                    // Someone else changed the values; we refuse to
                    // stomp them and stop claiming ownership.
                    owned = false;
                }
            }
            prefs(app).edit()
                    .putBoolean(KEY_OWNED, owned)
                    .putString(KEY_STATE, newState)
                    .putString(KEY_LAST_RESULT, r.message)
                    .putLong(KEY_LAST_EPOCH, System.currentTimeMillis() / 1000)
                    .putString(KEY_SNAPSHOT, r.snapshot)
                    .putString(KEY_GATE, r.gate)
                    .commit();
            writeStateFile(app);
            appendLog(app, "Memory Shield " + action + " "
                    + (success ? "verified" : "FAILED")
                    + ": classification=" + r.classification
                    + " " + r.snapshot + " " + r.message);
            BUSY.set(false);
            if (cb != null) cb.done(success, r.message);
        }, "coldtune-memory-shield").start();
    }

    private static final class Result {
        boolean success;
        String classification = "unknown";
        String snapshot = "";
        String gate = "";
        String message = "";
    }

    private static Result runScript(Context ctx, String action) throws Exception {
        File dir = TuneEngine.filesDir(ctx);
        if (dir == null) throw new IllegalStateException("files dir unavailable");
        String token = action + "-" + System.nanoTime();
        String script = SCRIPT_TEMPLATE
                .replace("__DIR__", dir.getAbsolutePath())
                .replace("__ACTION__", action)
                .replace("__TOKEN__", token);
        File scriptFile = new File(dir, SCRIPT_NAME);
        writeText(scriptFile, script);
        File resultFile = new File(dir, RESULT_NAME);
        resultFile.delete();
        boolean sent = TuneEngine.transactPServer(
                "sh " + scriptFile.getAbsolutePath(), null);
        if (!sent) {
            Result r = new Result();
            r.message = "PServer unavailable; nothing was changed.";
            return r;
        }
        long deadline = System.currentTimeMillis() + 25_000;
        while (System.currentTimeMillis() < deadline) {
            String content = readText(resultFile);
            if (content != null && content.contains("token=" + token)
                    && content.contains("\n=== END ===")) {
                return parseResult(content);
            }
            Thread.sleep(100);
        }
        Result r = new Result();
        r.classification = "partial";
        r.message = "Memory Shield script did not report within 25 s; "
                + "state will reconcile on next start.";
        return r;
    }

    private static Result parseResult(String content) {
        Result r = new Result();
        String uns = "?", critical = "?", kill = "?";
        String pUns = "?", pCritical = "?", pKill = "?";
        String lmkdPid = "?", lmkdAdj = "?", ctAdj = "?";
        for (String line : content.split("\n")) {
            String t = line.trim();
            if (t.startsWith("result=")) {
                r.success = "PASS".equals(t.substring(7));
            } else if (t.startsWith("classification=")) {
                r.classification = t.substring(15);
            } else if (t.startsWith("gate=")) {
                r.gate = t.substring(5);
            } else if (t.startsWith("message=")) {
                r.message = t.substring(8);
            } else if (t.startsWith("use_new_strategy=")) {
                uns = t.substring(17);
            } else if (t.startsWith("critical=")) {
                critical = t.substring(9);
            } else if (t.startsWith("kill_timeout_ms=")) {
                kill = t.substring(16);
            } else if (t.startsWith("persist_use_new_strategy=")) {
                pUns = t.substring(25);
            } else if (t.startsWith("persist_critical=")) {
                pCritical = t.substring(17);
            } else if (t.startsWith("persist_kill_timeout_ms=")) {
                pKill = t.substring(24);
            } else if (t.startsWith("lmkd_pid=")) {
                lmkdPid = t.substring(9);
            } else if (t.startsWith("lmkd_adj=")) {
                lmkdAdj = t.substring(9);
            } else if (t.startsWith("coldtune_adj=")) {
                ctAdj = t.substring(13);
            }
        }
        r.snapshot = "use_new_strategy=" + uns + " critical=" + critical
                + " kill_timeout_ms=" + kill
                + " persist=" + pUns + "/" + pCritical + "/" + pKill
                + " lmkdPid=" + lmkdPid + " lmkdAdj=" + lmkdAdj
                + " coldtuneAdj=" + ctAdj;
        if (r.message.isEmpty()) {
            r.message = r.success ? "verified" : "failed; see Copy report";
        }
        return r;
    }

    /** State file the root watchdog reads (it cannot read prefs). */
    static void writeStateFile(Context ctx) {
        try {
            File dir = internalDir(ctx);
            if (dir == null) return;
            writeText(new File(dir, STATE_NAME),
                    "shield=" + (isEnabled(ctx) ? 1 : 0)
                            + " owned=" + (isOwned(ctx) ? 1 : 0)
                            + " state=" + state(ctx)
                            + " epoch=" + (System.currentTimeMillis() / 1000)
                            + "\n");
        } catch (Exception ignored) { }
    }

    /**
     * Foreground game for the root watcher. ColdTune/SystemUI/
     * launcher never replace the remembered game, so the watcher
     * can never close the game underneath the panel. The service
     * heartbeat touches the file while accessibility is bound so
     * a long game session does not look stale.
     */
    private static volatile Set<String> launcherCache;

    private static boolean isLauncher(Context ctx, String pkg) {
        Set<String> launchers = launcherCache;
        if (launchers == null) {
            launchers = new HashSet<>();
            launchers.add("com.android.launcher3");
            try {
                Intent home = new Intent(Intent.ACTION_MAIN)
                        .addCategory(Intent.CATEGORY_HOME);
                List<ResolveInfo> found = ctx.getPackageManager()
                        .queryIntentActivities(home, PackageManager.MATCH_ALL);
                if (found != null) {
                    for (ResolveInfo ri : found) {
                        if (ri.activityInfo != null) {
                            launchers.add(ri.activityInfo.packageName);
                        }
                    }
                }
            } catch (Exception ignored) { }
            launcherCache = launchers;
        }
        return launchers.contains(pkg);
    }

    static void noteForeground(Context ctx, String pkg) {
        if (pkg == null || pkg.isEmpty()
                || pkg.equals(ctx.getPackageName())
                || pkg.equals("android")
                || pkg.equals("com.android.systemui")
                || isLauncher(ctx, pkg)) {
            return;
        }
        try {
            File dir = internalDir(ctx);
            if (dir == null) return;
            writeText(new File(dir, FOREGROUND_NAME),
                    pkg + " " + (System.currentTimeMillis() / 1000) + "\n");
        } catch (Exception ignored) { }
    }

    static void touchForeground(Context ctx) {
        try {
            File dir = internalDir(ctx);
            if (dir == null) return;
            File f = new File(dir, FOREGROUND_NAME);
            if (f.exists()) f.setLastModified(System.currentTimeMillis());
        } catch (Exception ignored) { }
    }

    /**
     * Background-app candidates for the root watcher: installed
     * non-system user apps except ColdTune, launchers and the
     * keyboard. The watcher additionally requires adj >= 201 and
     * excludes the foreground game at action time.
     */
    static void writeCandidates(Context ctx) {
        try {
            File dir = internalDir(ctx);
            if (dir == null) return;
            PackageManager pm = ctx.getPackageManager();
            Set<String> keep = new HashSet<>();
            keep.add(ctx.getPackageName());
            keep.add("android");
            keep.add("com.android.systemui");
            try {
                Intent home = new Intent(Intent.ACTION_MAIN)
                        .addCategory(Intent.CATEGORY_HOME);
                List<ResolveInfo> launchers = pm.queryIntentActivities(
                        home, PackageManager.MATCH_ALL);
                if (launchers != null) {
                    for (ResolveInfo ri : launchers) {
                        if (ri.activityInfo != null) {
                            keep.add(ri.activityInfo.packageName);
                        }
                    }
                }
            } catch (Exception ignored) { }
            try {
                String ime = Settings.Secure.getString(
                        ctx.getContentResolver(),
                        Settings.Secure.DEFAULT_INPUT_METHOD);
                if (ime != null && ime.contains("/")) {
                    keep.add(ime.substring(0, ime.indexOf('/')));
                }
            } catch (Exception ignored) { }
            StringBuilder sb = new StringBuilder();
            List<ApplicationInfo> apps = pm.getInstalledApplications(0);
            if (apps != null) {
                for (ApplicationInfo app : apps) {
                    String pkg = app.packageName;
                    if (pkg == null || keep.contains(pkg)) continue;
                    int flags = app.flags;
                    if ((flags & ApplicationInfo.FLAG_SYSTEM) != 0) continue;
                    if ((flags & ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0) {
                        continue;
                    }
                    if ((flags & ApplicationInfo.FLAG_PERSISTENT) != 0) continue;
                    if (!pkg.matches("[A-Za-z0-9_.]+")) continue;
                    sb.append(pkg).append('\n');
                }
            }
            writeText(new File(dir, CANDIDATES_NAME), sb.toString());
        } catch (Exception ignored) { }
    }

    static String reportSection(Context ctx) {
        StringBuilder sb = new StringBuilder();
        String ts = LogFmt.now();
        sb.append(LogFmt.section("MEMORY_SHIELD"));
        sb.append(ts).append(" I/MemoryShield: pref=")
                .append(isEnabled(ctx) ? "on" : "off")
                .append(" owned=").append(isOwned(ctx))
                .append(" state=").append(state(ctx))
                .append(" busy=").append(BUSY.get())
                .append(" available=").append(available(ctx))
                .append(" gateReason=")
                .append(gateReason(ctx).isEmpty() ? "none" : gateReason(ctx))
                .append('\n');
        sb.append(ts).append(" I/MemoryShield: fingerprint=")
                .append(Build.FINGERPRINT).append('\n');
        String gate = prefs(ctx).getString(KEY_GATE, "");
        sb.append(ts).append(" I/MemoryShield: lastGate=")
                .append(gate.isEmpty() ? "never-run" : gate).append('\n');
        String snap = prefs(ctx).getString(KEY_SNAPSHOT, "");
        sb.append(ts).append(" I/MemoryShield: lastSnapshot=")
                .append(snap.isEmpty() ? "never-run" : snap).append('\n');
        sb.append(ts).append(" I/MemoryShield: lastResult=")
                .append(lastResult(ctx).isEmpty() ? "none" : lastResult(ctx))
                .append(" lastEpoch=")
                .append(prefs(ctx).getLong(KEY_LAST_EPOCH, 0))
                .append('\n');
        // Own adj/PSS at report time (process line also carries it).
        long pssKb = -1;
        try {
            ActivityManager am = (ActivityManager)
                    ctx.getSystemService(Context.ACTIVITY_SERVICE);
            if (am != null) {
                android.os.Debug.MemoryInfo[] infos =
                        am.getProcessMemoryInfo(
                                new int[]{android.os.Process.myPid()});
                if (infos != null && infos.length > 0 && infos[0] != null) {
                    pssKb = infos[0].getTotalPss();
                }
            }
        } catch (Exception ignored) { }
        String adj = readText(new File("/proc/self/oom_score_adj"));
        sb.append(ts).append(" I/MemoryShield: coldtuneAdj=")
                .append(adj == null ? "unreadable" : adj.trim())
                .append(" pssKb=").append(pssKb).append('\n');
        File dir = internalDir(ctx);
        if (dir != null) {
            String watcher = readText(new File(dir, WATCHER_STATE_NAME));
            if (watcher == null || watcher.trim().isEmpty()) {
                // Code69 state lived in external dir; check there,
                // then fall back to counting watchdog log actions so
                // the report never falsely says no-actions-yet.
                File ext = TuneEngine.filesDir(ctx);
                if (ext != null) {
                    watcher = readText(new File(ext, WATCHER_STATE_NAME));
                }
            }
            if (watcher == null || watcher.trim().isEmpty()) {
                watcher = watcherFromWatchdogLog(dir);
            }
            sb.append(ts).append(" I/MemoryShield: watcher=")
                    .append(watcher == null || watcher.trim().isEmpty()
                            ? "no-actions-yet" : watcher.trim())
                    .append('\n');
            String fg = readText(new File(dir, FOREGROUND_NAME));
            sb.append(ts).append(" I/MemoryShield: foregroundFile=")
                    .append(fg == null || fg.trim().isEmpty()
                            ? "none" : fg.trim())
                    .append('\n');
        }
        return sb.toString();
    }

    /** Fallback: derive watcher count/last from the watchdog log. */
    private static String watcherFromWatchdogLog(File dir) {
        String log = readText(new File(dir, RevivalWatchdog.LOG_NAME));
        if (log == null || log.isEmpty()) return null;
        int count = 0;
        String last = "";
        for (String line : log.split("\n")) {
            if (line.contains("memory shield watcher:")
                    && (line.contains("dropping clean file cache")
                        || line.contains("closing background"))) {
                count++;
                last = line.trim();
            }
        }
        if (count == 0) return null;
        if (last.length() > 160) last = last.substring(last.length() - 160);
        return "actions=" + count + " last=from-watchdog-log: " + last;
    }

    /** Async: log file IO never blocks the caller (panel toggle
     *  and app-resume reconcile call this on the main thread). */
    static void appendLog(Context ctx, String text) {
        final Context app = ctx.getApplicationContext();
        new Thread(() -> appendLogSync(app, text),
                "coldtune-append-log").start();
    }

    private static synchronized void appendLogSync(Context ctx, String text) {
        try {
            String prev = TuneEngine.loadActionLog(ctx);
            StringBuilder sb = new StringBuilder();
            if (prev != null && !prev.isEmpty()) sb.append(prev);
            if (sb.length() > 0 && sb.charAt(sb.length() - 1) != '\n') {
                sb.append('\n');
            }
            sb.append(LogFmt.lines(text));
            String all = sb.toString();
            if (all.length() > 60000) {
                all = all.substring(all.length() - 60000);
            }
            TuneEngine.saveActionLog(ctx, all);
        } catch (Exception ignored) { }
    }

    private static void writeText(File f, String content) throws Exception {
        File tmp = new File(f.getParentFile(), f.getName() + ".tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(content.getBytes(StandardCharsets.UTF_8));
        }
        if (!tmp.renameTo(f)) {
            try (FileOutputStream out = new FileOutputStream(f)) {
                out.write(content.getBytes(StandardCharsets.UTF_8));
            }
            tmp.delete();
        }
        f.setReadable(true, false);
    }

    private static String readText(File f) {
        try (BufferedReader br = new BufferedReader(new InputStreamReader(
                new FileInputStream(f), StandardCharsets.UTF_8))) {
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = br.readLine()) != null) sb.append(line).append('\n');
            return sb.toString();
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * Root script. Actions: apply / restore. Classification:
     * null = all overrides absent; ours = false/201/101;
     * partial = only null-or-ours values with at least one ours;
     * foreign = anything else (never overwritten/stomped).
     */
    private static final String SCRIPT_TEMPLATE = """
            #!/system/bin/sh
            # ColdTune Memory Shield engine (experimental, Portal 2 only).
            # apply: lmkd_native use_new_strategy=false critical=201
            # kill_timeout_ms=101 (reload trigger last). restore: put stock
            # value then delete each override, back to nulls. Foreign
            # values are refused, never overwritten. No setprop, no adj.
            set +e
            umask 000
            DIR='__DIR__'
            ACTION='__ACTION__'
            TOKEN='__TOKEN__'
            PKG='dev.kenjiro.coldtune'
            OUT="$DIR/memory-shield-result.txt"
            TMP="$DIR/memory-shield-result.tmp"
            rm -f "$TMP"
            : > "$TMP"
            chmod 666 "$TMP" 2>/dev/null
            log() { echo "$*" >> "$TMP"; }
            run_t() {
              secs=$1; shift
              if command -v timeout >/dev/null 2>&1; then
                timeout "$secs" "$@"
              else
                "$@"
              fi
            }
            LAST_OUT=''; LAST_RC=0
            run_cmd() {
              label=$1; shift
              LAST_OUT=$(run_t 5 "$@" 2>&1)
              LAST_RC=$?
              log "cmd $label rc=$LAST_RC out=[$LAST_OUT]"
            }
            dc_get() {
              run_cmd "get_$1" device_config get lmkd_native "$1"
              DC_VALUE="$LAST_OUT"; DC_RC=$LAST_RC
            }
            dc_put() { run_cmd "put_$1_$2" device_config put lmkd_native "$1" "$2"; }
            dc_delete() { run_cmd "delete_$1" device_config delete lmkd_native "$1"; }
            snapshot() {
              dc_get use_new_strategy; S_UNS="$DC_VALUE"; S_UNS_RC=$DC_RC
              dc_get critical; S_CRITICAL="$DC_VALUE"; S_CRITICAL_RC=$DC_RC
              dc_get kill_timeout_ms; S_KILL="$DC_VALUE"; S_KILL_RC=$DC_RC
              S_P_UNS=$(getprop persist.device_config.lmkd_native.use_new_strategy 2>/dev/null)
              S_P_CRITICAL=$(getprop persist.device_config.lmkd_native.critical 2>/dev/null)
              S_P_KILL=$(getprop persist.device_config.lmkd_native.kill_timeout_ms 2>/dev/null)
              S_LMKD_PID=$(pidof lmkd 2>/dev/null | awk '{print $1}')
              S_LMKD_ADJ='?'
              if [ -n "$S_LMKD_PID" ]; then
                S_LMKD_ADJ=$(cat "/proc/$S_LMKD_PID/oom_score_adj" 2>/dev/null)
              fi
              S_CT_PID=$(pidof "$PKG" 2>/dev/null | awk '{print $1}')
              S_CT_ADJ='?'
              if [ -n "$S_CT_PID" ]; then
                S_CT_ADJ=$(cat "/proc/$S_CT_PID/oom_score_adj" 2>/dev/null)
              fi
              log "snapshot use_new_strategy=[$S_UNS] critical=[$S_CRITICAL] kill_timeout_ms=[$S_KILL] persist=[$S_P_UNS]/[$S_P_CRITICAL]/[$S_P_KILL] lmkd_pid=${S_LMKD_PID:-none} lmkd_adj=$S_LMKD_ADJ coldtune_pid=${S_CT_PID:-none} coldtune_adj=$S_CT_ADJ"
            }
            classify() {
              # Sets CLASS to null|ours|partial|foreign from snapshot.
              ours=0; nulls=0; foreign=0
              case "$S_UNS" in false) ours=$((ours+1)) ;; null) nulls=$((nulls+1)) ;; *) foreign=1 ;; esac
              case "$S_CRITICAL" in 201) ours=$((ours+1)) ;; null) nulls=$((nulls+1)) ;; *) foreign=1 ;; esac
              case "$S_KILL" in 101) ours=$((ours+1)) ;; null) nulls=$((nulls+1)) ;; *) foreign=1 ;; esac
              case "$S_P_UNS" in ''|false) ;; *) foreign=1 ;; esac
              case "$S_P_CRITICAL" in ''|201) ;; *) foreign=1 ;; esac
              case "$S_P_KILL" in ''|101) ;; *) foreign=1 ;; esac
              if [ "$S_UNS_RC" != "0" ] || [ "$S_CRITICAL_RC" != "0" ] || [ "$S_KILL_RC" != "0" ]; then
                foreign=1
              fi
              if [ "$foreign" = "1" ]; then CLASS=foreign
              elif [ "$ours" = "3" ]; then CLASS=ours
              elif [ "$nulls" = "3" ]; then CLASS=null
              else CLASS=partial; fi
            }
            gate_check() {
              GATE_OK=1; GATE_DETAIL=''
              g_man=$(getprop ro.product.manufacturer 2>/dev/null)
              g_model=$(getprop ro.product.model 2>/dev/null)
              g_sdk=$(getprop ro.build.version.sdk 2>/dev/null)
              g_soc=$(getprop ro.soc.model 2>/dev/null)
              g_critical=$(getprop ro.lmk.critical 2>/dev/null)
              g_medium=$(getprop ro.lmk.medium 2>/dev/null)
              g_low=$(getprop ro.lmk.low 2>/dev/null)
              g_psi=$(getprop ro.lmk.use_psi 2>/dev/null)
              g_minfree=$(getprop ro.lmk.use_minfree_levels 2>/dev/null)
              g_timeout=$(getprop ro.lmk.kill_timeout_ms 2>/dev/null)
              g_fp=$(getprop ro.build.fingerprint 2>/dev/null)
              [ "$g_man" = "AYN" ] || { GATE_OK=0; GATE_DETAIL="$GATE_DETAIL manufacturer=$g_man"; }
              case "$g_model" in *Portal*) ;; *) GATE_OK=0; GATE_DETAIL="$GATE_DETAIL model=$g_model" ;; esac
              [ "$g_sdk" = "33" ] || { GATE_OK=0; GATE_DETAIL="$GATE_DETAIL sdk=$g_sdk"; }
              [ "$g_soc" = "QCS8550" ] || { GATE_OK=0; GATE_DETAIL="$GATE_DETAIL soc=$g_soc"; }
              [ "$g_critical" = "0" ] || { GATE_OK=0; GATE_DETAIL="$GATE_DETAIL ro.lmk.critical=$g_critical"; }
              [ "$g_medium" = "800" ] || { GATE_OK=0; GATE_DETAIL="$GATE_DETAIL ro.lmk.medium=$g_medium"; }
              [ "$g_low" = "1001" ] || { GATE_OK=0; GATE_DETAIL="$GATE_DETAIL ro.lmk.low=$g_low"; }
              [ "$g_psi" = "true" ] || { GATE_OK=0; GATE_DETAIL="$GATE_DETAIL ro.lmk.use_psi=$g_psi"; }
              [ "$g_minfree" = "false" ] || { GATE_OK=0; GATE_DETAIL="$GATE_DETAIL ro.lmk.use_minfree_levels=$g_minfree"; }
              [ "$g_timeout" = "100" ] || { GATE_OK=0; GATE_DETAIL="$GATE_DETAIL ro.lmk.kill_timeout_ms=$g_timeout"; }
              [ "$(id -u 2>/dev/null)" = "0" ] || { GATE_OK=0; GATE_DETAIL="$GATE_DETAIL uid=$(id -u 2>/dev/null)"; }
              [ -x /system/bin/lmkd ] || { GATE_OK=0; GATE_DETAIL="$GATE_DETAIL lmkd_bin=missing"; }
              log "gate ok=$GATE_OK manufacturer=$g_man model=$g_model sdk=$g_sdk soc=$g_soc fingerprint=$g_fp detail=[$GATE_DETAIL]"
            }
            restore_seq() {
              ok=1
              dc_put use_new_strategy true; [ "$LAST_RC" = "0" ] || ok=0
              dc_delete use_new_strategy; [ "$LAST_RC" = "0" ] || ok=0
              dc_put critical 0; [ "$LAST_RC" = "0" ] || ok=0
              dc_delete critical; [ "$LAST_RC" = "0" ] || ok=0
              dc_put kill_timeout_ms 100; [ "$LAST_RC" = "0" ] || ok=0
              dc_delete kill_timeout_ms; [ "$LAST_RC" = "0" ] || ok=0
              RESTORE_OK=$ok
            }
            finish() {
              # $1 result $2 classification $3 message
              snapshot
              classify
              log "token=$TOKEN"
              log "result=$1"
              log "classification=$2"
              log "gate=ok=$GATE_OK detail=[$GATE_DETAIL]"
              log "use_new_strategy=$S_UNS"
              log "critical=$S_CRITICAL"
              log "kill_timeout_ms=$S_KILL"
              log "persist_use_new_strategy=$S_P_UNS"
              log "persist_critical=$S_P_CRITICAL"
              log "persist_kill_timeout_ms=$S_P_KILL"
              log "lmkd_pid=${S_LMKD_PID:-none}"
              log "lmkd_adj=$S_LMKD_ADJ"
              log "coldtune_adj=$S_CT_ADJ"
              log "message=$3"
              echo "=== END ===" >> "$TMP"
              cat "$TMP" > "$OUT"
              chmod 666 "$OUT" 2>/dev/null
              rm -f "$TMP"
              exit 0
            }
            gate_check
            if [ "$GATE_OK" != "1" ]; then
              finish FAIL foreign "Not available on this device:$GATE_DETAIL"
            fi
            snapshot
            classify
            BEFORE_CLASS=$CLASS
            log "before classification=$BEFORE_CLASS action=$ACTION"
            if [ "$ACTION" = "apply" ]; then
              if [ "$BEFORE_CLASS" = "foreign" ]; then
                finish FAIL foreign "Refused: lmkd_native already has other values ($S_UNS/$S_CRITICAL/$S_KILL). Nothing changed."
              fi
              if [ "$BEFORE_CLASS" = "ours" ]; then
                finish PASS ours "Memory Shield already on and verified (critical=201)."
              fi
              ok=1
              dc_put use_new_strategy false; [ "$LAST_RC" = "0" ] || ok=0
              dc_put critical 201; [ "$LAST_RC" = "0" ] || ok=0
              dc_put kill_timeout_ms 101; [ "$LAST_RC" = "0" ] || ok=0
              sleep 1
              snapshot
              classify
              if [ "$ok" = "1" ] && [ "$CLASS" = "ours" ] && [ -n "$S_LMKD_PID" ]; then
                finish PASS ours "Memory Shield on: Android can only kill adj 201 and above."
              fi
              log "apply failed ok=$ok class=$CLASS; restoring"
              restore_seq
              sleep 1
              snapshot
              classify
              if [ "$CLASS" = "null" ]; then
                finish FAIL null "Memory Shield could not apply; original settings restored."
              fi
              finish FAIL "$CLASS" "Memory Shield apply failed and restore did not verify; check Copy report."
            elif [ "$ACTION" = "restore" ]; then
              if [ "$BEFORE_CLASS" = "foreign" ]; then
                finish FAIL foreign "Refused to restore: lmkd_native values are not ColdTune's ($S_UNS/$S_CRITICAL/$S_KILL). Nothing changed."
              fi
              if [ "$BEFORE_CLASS" = "null" ]; then
                finish PASS null "Memory Shield already off; original settings verified."
              fi
              restore_seq
              sleep 1
              snapshot
              classify
              if [ "$RESTORE_OK" = "1" ] && [ "$CLASS" = "null" ] && [ -n "$S_LMKD_PID" ]; then
                finish PASS null "Memory Shield off: original Android memory settings restored."
              fi
              finish FAIL "$CLASS" "Memory Shield restore did not verify; check Copy report."
            else
              finish FAIL foreign "Unknown Memory Shield action $ACTION"
            fi
            """;
}
