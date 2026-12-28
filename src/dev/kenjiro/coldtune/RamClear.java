package dev.kenjiro.coldtune;

import android.app.ActivityManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.provider.Settings;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FileReader;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * RAM Clear (Kenjiro 2026-12-28, fixed same day): the first version
 * only called ActivityManager.killBackgroundProcesses, which asks
 * Android to drop CACHED background processes. A game the user had
 * just left still owns a live task/process, so Android kept it and
 * Clear RAM appeared to do nothing. It also excluded the remembered
 * foreground package forever, so the last game played could never
 * be cleared even after leaving it.
 *
 * Fix: the caller passes only the package that is CURRENTLY in
 * front (latest accessibility window-state event; see
 * QuickPanelService.currentForegroundPackage). Once the user leaves
 * the game for the launcher or ColdTune, the game is clearable.
 * Running non-system user apps are then really closed with
 * `am force-stop` through the proven PServer channel, and a second
 * process listing verifies each one is actually gone. Never the
 * current foreground app, never ColdTune, never a launcher, never
 * SystemUI, the default keyboard, or system/persistent packages.
 * If PServer is unavailable we fall back to killBackgroundProcesses
 * and say so in the log. The freed number shown is always the
 * measured MemAvailable delta, never a promise.
 */
final class RamClear {

    private RamClear() { }

    static final class Result {
        int candidates;      // non-system user apps considered
        int running;         // of those, with a live process
        int closed;          // verified gone after force-stop
        int stillRunning;    // force-stopped but process remained
        boolean pserver;     // true if the PServer path ran
        String keptForeground = "";
    }

    /** MemAvailable in KB from /proc/meminfo, or -1 if unreadable. */
    static long availKb() {
        return meminfoKb("MemAvailable:");
    }

    static long totalKb() {
        return meminfoKb("MemTotal:");
    }

    private static long meminfoKb(String key) {
        try (BufferedReader br = new BufferedReader(
                new FileReader("/proc/meminfo"))) {
            String line;
            while ((line = br.readLine()) != null) {
                if (line.startsWith(key)) {
                    return Long.parseLong(line.replaceAll("[^0-9]", ""));
                }
            }
        } catch (Exception ignored) { }
        return -1;
    }

    /** Used RAM percentage from MemAvailable, or -1 if unreadable. */
    static int ramPercent() {
        long totalKb = totalKb();
        long availKb = availKb();
        if (totalKb <= 0 || availKb < 0) return -1;
        return (int) Math.round(100.0 * (totalKb - availKb) / totalKb);
    }

    /** "2.8/7.0 GB (40%)" used/total, or an em dash. */
    static String ramLine() {
        long totalKb = totalKb();
        long availKb = availKb();
        if (totalKb <= 0 || availKb < 0) return "—";
        double totalGb = totalKb / 1048576.0;
        double usedGb = (totalKb - availKb) / 1048576.0;
        int pct = (int) Math.round(100.0 * (totalKb - availKb) / totalKb);
        return String.format(Locale.US, "%.1f/%.1f GB (%d%%)",
                usedGb, totalGb, pct);
    }

    /**
     * Close running non-system user apps except the package
     * currently in front, ColdTune, launchers and system packages.
     * Runs on a worker thread (PServer scripts + verification).
     */
    static Result clearBackground(Context ctx, String currentForeground) {
        Result res = new Result();
        res.keptForeground = currentForeground == null ? "" : currentForeground;
        PackageManager pm = ctx.getPackageManager();
        Set<String> keep = new HashSet<>();
        keep.add(ctx.getPackageName());
        keep.add("android");
        keep.add("com.android.systemui");
        if (!res.keptForeground.isEmpty()) keep.add(res.keptForeground);
        try {
            Intent home = new Intent(Intent.ACTION_MAIN)
                    .addCategory(Intent.CATEGORY_HOME);
            List<ResolveInfo> launchers = pm.queryIntentActivities(home,
                    PackageManager.MATCH_ALL);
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

        List<String> candidates = new ArrayList<>();
        try {
            List<ApplicationInfo> apps = pm.getInstalledApplications(0);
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
                candidates.add(pkg);
            }
        } catch (Exception ignored) { }
        res.candidates = candidates.size();

        StringBuilder log = new StringBuilder();
        log.append("Clear RAM: keeping current foreground '")
                .append(res.keptForeground.isEmpty()
                        ? "(none known)" : res.keptForeground)
                .append("', ").append(candidates.size())
                .append(" user apps considered.");

        File dir = TuneEngine.filesDir(ctx);
        Set<String> before = dir == null ? null
                : processNames(ctx, dir, "before");
        if (before == null) {
            // No PServer: honest fallback, cached processes only.
            ActivityManager am = (ActivityManager)
                    ctx.getSystemService(Context.ACTIVITY_SERVICE);
            int asked = 0;
            if (am != null) {
                for (String pkg : candidates) {
                    try {
                        am.killBackgroundProcesses(pkg);
                        asked++;
                    } catch (Exception ignored) { }
                }
            }
            log.append("\nClear RAM: PServer unavailable, fallback "
                    + "killBackgroundProcesses asked for ").append(asked)
                    .append(" packages (cached only, live tasks may stay).");
            appendLog(ctx, log.toString());
            return res;
        }
        res.pserver = true;

        List<String> running = new ArrayList<>();
        List<String> notRunning = new ArrayList<>();
        for (String pkg : candidates) {
            if (isRunning(before, pkg)) running.add(pkg);
            else notRunning.add(pkg);
        }
        res.running = running.size();
        if (!notRunning.isEmpty()) {
            log.append("\nClear RAM not running (nothing to close): ")
                    .append(join(notRunning)).append('.');
        }
        if (running.isEmpty()) {
            log.append("\nClear RAM: no running user apps to close.");
            appendLog(ctx, log.toString());
            return res;
        }

        Set<String> after = forceStopAndList(ctx, dir, running, log);
        for (String pkg : running) {
            if (after != null && !isRunning(after, pkg)) {
                res.closed++;
                log.append("\nClear RAM closed ").append(pkg)
                        .append(" (verified: process gone).");
            } else {
                res.stillRunning++;
                log.append("\nClear RAM ").append(pkg)
                        .append(after == null
                                ? " force-stop sent, verification unreadable."
                                : " STILL RUNNING after force-stop.");
            }
        }
        log.append("\nClear RAM done: ").append(res.closed).append('/')
                .append(res.running).append(" running apps closed, ")
                .append(res.stillRunning).append(" still running.");
        appendLog(ctx, log.toString());
        return res;
    }

    private static boolean isRunning(Set<String> processes, String pkg) {
        if (processes.contains(pkg)) return true;
        String prefix = pkg + ":";
        for (String p : processes) {
            if (p.startsWith(prefix)) return true;
        }
        return false;
    }

    private static String join(List<String> items) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < items.size(); i++) {
            if (i > 0) sb.append(", ");
            sb.append(items.get(i));
        }
        return sb.toString();
    }

    /** PServer script: dump process names, wait for its token file. */
    private static Set<String> processNames(Context ctx, File dir,
                                            String tag) {
        String token = tag + "-" + System.nanoTime();
        StringBuilder sb = new StringBuilder("#!/system/bin/sh\n");
        sb.append("OUT='").append(dir.getAbsolutePath())
                .append("/ramclear.txt'\n");
        sb.append("TMP='").append(dir.getAbsolutePath())
                .append("/ramclear.tmp'\n");
        sb.append("{\n");
        sb.append("echo token=").append(token).append('\n');
        sb.append("ps -A -o NAME 2>/dev/null || ps -A 2>/dev/null\n");
        sb.append("echo done\n");
        sb.append("} > \"$TMP\" 2>/dev/null\n");
        sb.append("mv \"$TMP\" \"$OUT\"\n");
        String content = runScript(dir, "ramclear.sh", sb.toString(), token);
        return content == null ? null : parseProcesses(content);
    }

    /** PServer script: force-stop each package, then list processes. */
    private static Set<String> forceStopAndList(Context ctx, File dir,
                                                List<String> pkgs,
                                                StringBuilder log) {
        String token = "stop-" + System.nanoTime();
        StringBuilder sb = new StringBuilder("#!/system/bin/sh\n");
        sb.append("OUT='").append(dir.getAbsolutePath())
                .append("/ramclear.txt'\n");
        sb.append("TMP='").append(dir.getAbsolutePath())
                .append("/ramclear.tmp'\n");
        sb.append("{\n");
        sb.append("echo token=").append(token).append('\n');
        for (String pkg : pkgs) {
            sb.append("am force-stop ").append(pkg)
                    .append(" >/dev/null 2>&1; echo stop=").append(pkg)
                    .append(" rc=$?\n");
        }
        sb.append("sleep 1\n");
        sb.append("ps -A -o NAME 2>/dev/null || ps -A 2>/dev/null\n");
        sb.append("echo done\n");
        sb.append("} > \"$TMP\" 2>/dev/null\n");
        sb.append("mv \"$TMP\" \"$OUT\"\n");
        String content = runScript(dir, "ramclear.sh", sb.toString(), token);
        if (content == null) return null;
        for (String line : content.split("\n")) {
            String t = line.trim();
            if (t.startsWith("stop=")) {
                log.append("\nClear RAM force-stop ").append(t.substring(5));
            }
        }
        return parseProcesses(content);
    }

    private static String runScript(File dir, String name, String script,
                                    String token) {
        try {
            File f = new File(dir, name);
            try (FileOutputStream out = new FileOutputStream(f)) {
                out.write(script.getBytes(StandardCharsets.UTF_8));
            }
            if (!TuneEngine.transactPServer(
                    "sh " + dir.getAbsolutePath() + "/" + name, null)) {
                return null;
            }
            File out = new File(dir, "ramclear.txt");
            long deadline = System.currentTimeMillis() + 15000;
            while (System.currentTimeMillis() < deadline) {
                String content = readText(out);
                if (content != null && content.contains("token=" + token)
                        && content.contains("\ndone")) {
                    return content;
                }
                try { Thread.sleep(50); }
                catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return null;
                }
            }
        } catch (Exception ignored) { }
        return null;
    }

    private static String readText(File f) {
        try (BufferedReader br = new BufferedReader(new FileReader(f))) {
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = br.readLine()) != null) {
                sb.append(line).append('\n');
            }
            return sb.toString();
        } catch (Exception e) {
            return null;
        }
    }

    /** Process names = last whitespace token of each ps line. */
    private static Set<String> parseProcesses(String content) {
        Set<String> names = new HashSet<>();
        for (String line : content.split("\n")) {
            String t = line.trim();
            if (t.isEmpty() || t.startsWith("token=")
                    || t.startsWith("stop=") || t.equals("done")
                    || t.equals("NAME")) {
                continue;
            }
            int sp = t.lastIndexOf(' ');
            String name = sp >= 0 ? t.substring(sp + 1) : t;
            if (name.startsWith("[") && name.endsWith("]")) {
                name = name.substring(1, name.length() - 1);
            }
            if (!name.isEmpty()) names.add(name);
        }
        return names;
    }

    /** Append to the persisted action log shown in Copy report. */
    private static synchronized void appendLog(Context ctx, String text) {
        try {
            String stamp = new SimpleDateFormat("HH:mm:ss", Locale.US)
                    .format(new Date());
            String prev = TuneEngine.loadActionLog(ctx);
            StringBuilder sb = new StringBuilder();
            if (prev != null && !prev.isEmpty()) sb.append(prev);
            if (sb.length() > 0 && sb.charAt(sb.length() - 1) != '\n') {
                sb.append('\n');
            }
            sb.append('[').append(stamp).append("] ").append(text)
                    .append('\n');
            String all = sb.toString();
            if (all.length() > 60000) {
                all = all.substring(all.length() - 60000);
            }
            TuneEngine.saveActionLog(ctx, all);
        } catch (Exception ignored) { }
    }

    /** Honest result line from the measured before/after delta. */
    static String resultLine(long beforeKb, long afterKb) {
        return resultLine(beforeKb, afterKb, null);
    }

    static String resultLine(long beforeKb, long afterKb, Result res) {
        long freedMb = (afterKb - beforeKb) / 1024;
        String closed = "";
        if (res != null && res.pserver) {
            closed = res.closed > 0
                    ? "Closed " + res.closed
                            + (res.closed == 1 ? " app · " : " apps · ")
                    : "No running apps · ";
        }
        if (beforeKb > 0 && afterKb > 0 && freedMb >= 10) {
            return closed + "Freed " + freedMb + " MB · RAM " + ramLine();
        }
        return closed + "RAM cleared · RAM " + ramLine();
    }
}
