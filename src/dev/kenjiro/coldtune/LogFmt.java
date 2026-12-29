package dev.kenjiro.coldtune;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Proper log format for Copy report (Kenjiro, 2026-12-28):
 * every line is "yyyy-MM-dd HH:mm:ss.SSS L/Tag: message"
 * (logcat style), grouped under section headers, no prose
 * paragraphs. Old persisted "[HH:mm:ss] message" lines are
 * normalized at report time so no evidence is lost.
 */
final class LogFmt {
    private LogFmt() { }

    private static final ThreadLocal<SimpleDateFormat> TS =
            ThreadLocal.withInitial(() ->
                    new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US));
    private static final ThreadLocal<SimpleDateFormat> DAY =
            ThreadLocal.withInitial(() ->
                    new SimpleDateFormat("yyyy-MM-dd", Locale.US));

    static String now() { return TS.get().format(new Date()); }
    static String today() { return DAY.get().format(new Date()); }

    /** One formatted line with the current timestamp. */
    static String line(String tag, String message) {
        return now() + " " + level(message) + "/" + tag + ": " + message;
    }

    /** Format a (possibly multi-line) message; each physical line
     *  becomes its own log line so nothing hides in a paragraph. */
    static String lines(String message) {
        String tag = tagFor(message);
        String ts = now();
        StringBuilder sb = new StringBuilder();
        for (String part : message.split("\n", -1)) {
            if (part.trim().isEmpty()) continue;
            sb.append(ts).append(' ').append(level(part)).append('/')
                    .append(tag).append(": ").append(part.trim()).append('\n');
        }
        return sb.toString();
    }

    /** Section header, e.g. "==== DEVICE ====". */
    static String section(String name) {
        return "\n==== " + name + " ====\n";
    }

    /**
     * Normalize any historical log text into log format:
     * "[HH:mm:ss] msg", "yyyy-MM-dd HH:mm:ss msg", already
     * formatted lines, and bare lines all become
     * "yyyy-MM-dd HH:mm:ss.SSS L/Tag: msg". Continuation lines
     * of a multi-line entry inherit its timestamp and tag.
     */
    static String normalize(String text, String defaultTag) {
        if (text == null || text.trim().isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        String curTs = now();
        String curTag = defaultTag;
        for (String raw : text.split("\n", -1)) {
            String line = raw.trim();
            if (line.isEmpty()) continue;
            // Already log format: keep as-is.
            if (line.matches("^\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2}\\.\\d{3} [VDIWE]/[^:]+: .*")) {
                sb.append(line).append('\n');
                curTs = line.substring(0, 23);
                continue;
            }
            if (line.startsWith("====")) {
                sb.append(line).append('\n');
                continue;
            }
            String msg = line;
            // "[HH:mm:ss] msg" (old action log)
            if (line.matches("^\\[\\d{2}:\\d{2}:\\d{2}\\] .*")) {
                curTs = today() + " " + line.substring(1, 9) + ".000";
                msg = line.substring(11);
                curTag = tagFor(msg);
            // "yyyy-MM-dd HH:mm:ss msg" (watchdog / script logs)
            } else if (line.matches("^\\d{4}-\\d{2}-\\d{2} \\d{2}:\\d{2}:\\d{2} .*")) {
                curTs = line.substring(0, 19) + ".000";
                msg = line.substring(20);
                curTag = tagFor(msg);
                if ("ColdTune".equals(curTag)) curTag = defaultTag;
            } else if (isEntryStart(line)) {
                curTag = tagFor(line);
            }
            // else: continuation of previous entry, inherit ts/tag.
            sb.append(curTs).append(' ').append(level(msg)).append('/')
                    .append(curTag).append(": ").append(msg).append('\n');
        }
        return sb.toString();
    }

    private static boolean isEntryStart(String line) {
        return line.startsWith("Cache Guard") || line.startsWith("Auto FPS")
                || line.startsWith("FPS") || line.startsWith("ColdTune")
                || line.startsWith("Previous") || line.startsWith("Quick")
                || line.startsWith("Clear RAM") || line.startsWith("Desired")
                || line.startsWith("Revival") || line.startsWith("Preflight")
                || line.startsWith("PServer") || line.startsWith("VERDICT")
                || line.startsWith("VEREDICTO") || line.startsWith("Apply")
                || line.startsWith("Mode ") || line.startsWith("App task")
                || line.startsWith("WRITE") || line.startsWith("APPLY")
                || line.startsWith("check ") || line.startsWith("revive")
                || line.startsWith("another watchdog");
    }

    static String tagFor(String msg) {
        if (msg == null) return "ColdTune";
        if (msg.startsWith("Cache Guard")) return "CacheGuard";
        if (msg.startsWith("Auto FPS")) return "AutoFps";
        if (msg.startsWith("FPSdiag") || msg.startsWith("FPS session")
                || msg.startsWith("FPS diagnostics")) return "FpsMeter";
        if (msg.startsWith("Revival watchdog") || msg.startsWith("check proc=")
                || msg.startsWith("revive") || msg.startsWith("another watchdog")
                || msg.startsWith("watchdog")) return "Watchdog";
        if (msg.startsWith("Quick tile")) return "Tile";
        if (msg.startsWith("Quick panel") || msg.startsWith("Panel")) return "Panel";
        if (msg.startsWith("Clear RAM") || msg.startsWith("RAM clear")) return "RamClear";
        if (msg.startsWith("Desired mode") || msg.startsWith("Mode restore")
                || msg.startsWith("Mode change")) return "Mode";
        if (msg.startsWith("ColdTune service") || msg.startsWith("Previous ColdTune")
                || msg.startsWith("App task") || msg.startsWith("Service")) return "Service";
        if (msg.startsWith("WRITE") || msg.startsWith("APPLY")
                || msg.startsWith("RESTORE")) return "Script";
        if (msg.startsWith("Preflight") || msg.startsWith("PServer")
                || msg.startsWith("VERDICT") || msg.startsWith("VEREDICTO")
                || msg.startsWith("Apply") || msg.startsWith("muestra")
                || msg.startsWith("Scripts written")) return "TuneEngine";
        if (msg.contains("HUD")) return "Hud";
        return "ColdTune";
    }

    static char level(String msg) {
        if (msg == null) return 'I';
        String m = msg.toLowerCase(Locale.US);
        if (m.contains("failed") || m.contains("error") || m.contains("rejected")
                || m.contains("low memory") || m.contains("killed")
                || m.contains("not verified") || m.contains("no se verific")
                || m.contains("exception") || m.contains("refused")) return 'E';
        if (m.contains("warn")
                || (m.startsWith("fpsdiag") && (m.contains("stale") || m.contains("ghost")))
                || m.contains("unknown") || m.contains("mismatch")
                || m.contains("wedged") || m.contains("no-layer")
                || m.contains("unreadable") || m.contains("no legible")) return 'W';
        if (m.startsWith("fpsdiag")) return 'D';
        return 'I';
    }
}
