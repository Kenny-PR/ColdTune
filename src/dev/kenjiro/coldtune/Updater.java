package dev.kenjiro.coldtune;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.os.Build;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Built-in updater (Kenjiro, 2026-12-28). Talks only to the GitHub
 * releases API for Kenny-PR/ColdTune. No tracking, no identifiers:
 * the only header sent is a plain User-Agent with the app version.
 *
 * Channels: Stable (default) sees full releases only; Beta also sees
 * pre-releases. An update is offered only when it is strictly newer
 * than the installed build, comparing versionCode when the release
 * notes state one, otherwise the semantic version in the tag.
 *
 * Safety: the downloaded APK is verified before install — SHA-256
 * against the asset digest / release notes when available, package
 * name, a higher versionCode, and the exact same signing certificate
 * as the installed app. Install always goes through the system
 * PackageInstaller confirmation; nothing installs silently.
 */
final class Updater {

    static final String API_URL =
            "https://api.github.com/repos/Kenny-PR/ColdTune/releases?per_page=20";
    static final String PREFS = "coldtune_updater";
    static final long DAY_MS = 24L * 60L * 60L * 1000L;

    static final class Release {
        String tag = "";
        String name = "";
        String notes = "";
        String publishedAt = "";
        boolean prerelease;
        String apkName = "";
        String apkUrl = "";
        long apkSize = -1;
        String sha256 = "";      // expected digest, "" if not published
        long notesVersionCode = -1;

        String displayVersion() {
            String t = tag.startsWith("v") || tag.startsWith("V")
                    ? tag.substring(1) : tag;
            return t.isEmpty() ? name : t;
        }
    }

    interface CheckCallback {
        /** release != null when a newer build exists on the channel. */
        void onResult(Release release, String latestTag, String error);
    }

    interface DownloadCallback {
        void onProgress(int percent, long doneBytes, long totalBytes);
        void onDone(File apk, String error);
    }

    private Updater() { }

    // ---------- preferences ----------

    static boolean autoCheck(Context ctx) {
        return prefs(ctx).getBoolean("autoCheck", true);
    }

    static void setAutoCheck(Context ctx, boolean on) {
        prefs(ctx).edit().putBoolean("autoCheck", on).apply();
    }

    static boolean betaChannel(Context ctx) {
        return prefs(ctx).getBoolean("betaChannel", false);
    }

    static void setBetaChannel(Context ctx, boolean beta) {
        prefs(ctx).edit().putBoolean("betaChannel", beta).apply();
    }

    static String channelName(Context ctx) {
        return betaChannel(ctx) ? "Beta" : "Stable";
    }

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** True when the daily auto-check is due (and enabled). */
    static boolean autoCheckDue(Context ctx) {
        if (!autoCheck(ctx)) return false;
        long last = prefs(ctx).getLong("lastCheckMs", 0L);
        return System.currentTimeMillis() - last >= DAY_MS;
    }

    static String lastStatus(Context ctx) {
        return prefs(ctx).getString("lastStatus", "");
    }

    // ---------- installed version ----------

    static String installedVersionName(Context ctx) {
        try {
            PackageInfo pi = ctx.getPackageManager()
                    .getPackageInfo(ctx.getPackageName(), 0);
            return pi.versionName != null ? pi.versionName : "";
        } catch (Exception e) {
            return "";
        }
    }

    static long installedVersionCode(Context ctx) {
        try {
            PackageInfo pi = ctx.getPackageManager()
                    .getPackageInfo(ctx.getPackageName(), 0);
            return pi.getLongVersionCode();
        } catch (Exception e) {
            return -1;
        }
    }

    // ---------- version comparison ----------

    /**
     * Semantic compare of two version strings ("1.0.1", "1.1.1-beta").
     * A pre-release suffix sorts before the plain release. Note
     * v1.0.1 (versionCode 54) is newer than the 1.1.x/1.2.0 test
     * builds (versionCode &lt;= 53): versionCode in release notes
     * wins over the version name, see isNewer/rank.
     */
    static int compareVersions(String a, String b) {
        String[] pa = splitVersion(a);
        String[] pb = splitVersion(b);
        for (int i = 0; i < 3; i++) {
            int na = parseInt(pa[i]);
            int nb = parseInt(pb[i]);
            if (na != nb) return na < nb ? -1 : 1;
        }
        String sa = pa[3];
        String sb = pb[3];
        if (sa.equals(sb)) return 0;
        if (sa.isEmpty()) return 1;   // release > prerelease
        if (sb.isEmpty()) return -1;
        return sa.compareTo(sb);
    }

    private static String[] splitVersion(String v) {
        String s = v == null ? "" : v.trim();
        if (s.startsWith("v") || s.startsWith("V")) s = s.substring(1);
        String suffix = "";
        int dash = s.indexOf('-');
        if (dash >= 0) {
            suffix = s.substring(dash + 1).toLowerCase(Locale.US);
            s = s.substring(0, dash);
        }
        String[] parts = s.split("\\.");
        String[] out = {"0", "0", "0", suffix};
        for (int i = 0; i < Math.min(3, parts.length); i++) {
            out[i] = parts[i].replaceAll("[^0-9]", "");
            if (out[i].isEmpty()) out[i] = "0";
        }
        return out;
    }

    private static int parseInt(String s) {
        try { return Integer.parseInt(s); } catch (Exception e) { return 0; }
    }

    /**
     * Rank releases across the whole list: an explicit versionCode
     * in the notes always beats a release without one, and a higher
     * versionCode always beats a lower one. Semantic version is
     * only the tie-break / fallback. This matters because the
     * v1.1.1-beta-op3-fix notes carry no versionCode: by name alone
     * 1.1.1 looks newer than v1.0.2-beta, but its build (code 51)
     * is older than v1.0.2-beta (code 65), so it must never rank
     * above a coded release (Kenjiro, 2026-12-28 20:25).
     */
    static int rank(Release a, Release b) {
        if (a.notesVersionCode > 0 && b.notesVersionCode > 0
                && a.notesVersionCode != b.notesVersionCode) {
            return a.notesVersionCode > b.notesVersionCode ? 1 : -1;
        }
        if (a.notesVersionCode > 0 && b.notesVersionCode <= 0) return 1;
        if (b.notesVersionCode > 0 && a.notesVersionCode <= 0) return -1;
        return compareVersions(a.displayVersion(), b.displayVersion());
    }

    /** Highest-ranked release on the channel, or null if none. */
    static Release bestRelease(List<Release> releases) {
        Release best = null;
        for (Release r : releases) {
            if (best == null || rank(r, best) > 0) best = r;
        }
        return best;
    }

    /**
     * Pick the one update to offer, or null when up to date.
     * versionCode in the notes decides first, across ALL releases:
     * the highest coded release is the update when its code is
     * above the installed code (equal code only as a same-signed
     * release replacing a test build, by name). A release with no
     * versionCode in its notes is a semantic-version fallback
     * only, and only when no coded release proves it older: if a
     * coded release exists, an uncoded one counts only when it was
     * published after that coded release and its version is higher
     * than the coded one's. That keeps v1.1.1-beta-op3-fix (no
     * code, published before v1.0.2-beta code 65) from ever being
     * offered over code 65, while a future release that forgets
     * the versionCode line can still be offered.
     */
    static Release pickUpdate(List<Release> releases,
                              long installedCode,
                              String installedName) {
        Release bestCoded = null;
        for (Release r : releases) {
            if (r.notesVersionCode > 0
                    && (bestCoded == null || rank(r, bestCoded) > 0)) {
                bestCoded = r;
            }
        }
        if (bestCoded != null) {
            if (bestCoded.notesVersionCode > installedCode) {
                return bestCoded;
            }
            if (bestCoded.notesVersionCode == installedCode
                    && compareVersions(bestCoded.displayVersion(),
                            installedName) > 0) {
                return bestCoded;
            }
        }
        // Semantic-version fallback for uncoded releases only.
        Release bestUncoded = null;
        for (Release r : releases) {
            if (r.notesVersionCode > 0) continue;
            if (compareVersions(r.displayVersion(), installedName) <= 0) {
                continue;
            }
            if (bestCoded != null) {
                boolean afterCoded = r.publishedAt != null
                        && bestCoded.publishedAt != null
                        && r.publishedAt.compareTo(
                                bestCoded.publishedAt) > 0;
                if (!afterCoded
                        || compareVersions(r.displayVersion(),
                                bestCoded.displayVersion()) <= 0) {
                    continue;
                }
            }
            if (bestUncoded == null || rank(r, bestUncoded) > 0) {
                bestUncoded = r;
            }
        }
        return bestUncoded;
    }

    // ---------- check ----------

    static void check(Context ctx, boolean manual, CheckCallback cb) {
        final Context app = ctx.getApplicationContext();
        new Thread(() -> {
            String error = null;
            Release found = null;
            String latestTag = "";
            try {
                String json = httpGet(app, API_URL);
                JSONArray arr = new JSONArray(json);
                boolean beta = betaChannel(app);
                List<Release> releases = new ArrayList<>();
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.getJSONObject(i);
                    if (o.optBoolean("draft", false)) continue;
                    boolean pre = o.optBoolean("prerelease", false);
                    if (pre && !beta) continue;
                    Release r = parseRelease(o);
                    if (r.apkUrl.isEmpty()) continue;
                    releases.add(r);
                }
                Release best = bestRelease(releases);
                if (best == null) {
                    error = "No " + channelName(app).toLowerCase(Locale.US)
                            + " release with an APK was found on GitHub.";
                } else {
                    latestTag = best.tag;
                    found = pickUpdate(releases,
                            installedVersionCode(app),
                            installedVersionName(app));
                }
            } catch (Exception e) {
                error = friendlyError(e);
            }
            long now = System.currentTimeMillis();
            String status;
            if (error != null) {
                status = "Check failed";
            } else if (found != null) {
                status = "Update available: " + found.tag;
            } else {
                status = "Up to date (" + latestTag + ")";
            }
            prefs(app).edit()
                    .putLong("lastCheckMs", now)
                    .putString("lastStatus", status)
                    .apply();
            cb.onResult(found, latestTag, error);
        }, "coldtune-updater-check").start();
    }

    private static Release parseRelease(JSONObject o) {
        Release r = new Release();
        r.tag = o.optString("tag_name", "");
        r.name = o.optString("name", r.tag);
        r.notes = o.optString("body", "");
        r.publishedAt = o.optString("published_at", "");
        r.prerelease = o.optBoolean("prerelease", false);
        Matcher vc = Pattern.compile("(?i)versionCode\\s*[:=]?\\s*(\\d+)")
                .matcher(r.notes);
        if (vc.find()) {
            try { r.notesVersionCode = Long.parseLong(vc.group(1)); }
            catch (Exception ignored) { }
        }
        JSONArray assets = o.optJSONArray("assets");
        if (assets != null) {
            for (int i = 0; i < assets.length(); i++) {
                JSONObject a = assets.optJSONObject(i);
                if (a == null) continue;
                String name = a.optString("name", "");
                if (!name.toLowerCase(Locale.US).endsWith(".apk")) continue;
                r.apkName = name;
                r.apkUrl = a.optString("browser_download_url", "");
                r.apkSize = a.optLong("size", -1);
                String digest = a.optString("digest", "");
                if (digest.toLowerCase(Locale.US).startsWith("sha256:")) {
                    r.sha256 = digest.substring(7).trim()
                            .toLowerCase(Locale.US);
                }
                break;
            }
        }
        if (r.sha256.isEmpty() && !r.notes.isEmpty()) {
            // Release notes often carry "sha256:<hex>" or the bare hex
            // next to the asset name; accept the first 64-hex token.
            Matcher m = Pattern.compile("(?i)sha-?256\\s*[:=]?\\s*([0-9a-f]{64})")
                    .matcher(r.notes);
            if (m.find()) r.sha256 = m.group(1).toLowerCase(Locale.US);
        }
        return r;
    }

    // ---------- download + verify ----------

    static void download(Context ctx, Release r, DownloadCallback cb) {
        final Context app = ctx.getApplicationContext();
        new Thread(() -> {
            File out = null;
            try {
                File dir = new File(app.getCacheDir(), "updates");
                if (!dir.exists() && !dir.mkdirs()) {
                    throw new IllegalStateException(
                            "Could not create the download folder.");
                }
                // Clear older downloads so the cache never piles up.
                File[] old = dir.listFiles();
                if (old != null) {
                    for (File f : old) {
                        if (!f.delete()) f.deleteOnExit();
                    }
                }
                String safeName = r.apkName.replaceAll("[^A-Za-z0-9._-]", "_");
                if (safeName.isEmpty()) safeName = "ColdTune-update.apk";
                out = new File(dir, safeName);

                HttpURLConnection conn = open(app, r.apkUrl);
                int code = conn.getResponseCode();
                if (code != HttpURLConnection.HTTP_OK) {
                    throw new IllegalStateException(
                            "Download failed (HTTP " + code + ").");
                }
                long total = conn.getContentLengthLong();
                if (total <= 0) total = r.apkSize;
                MessageDigest md = MessageDigest.getInstance("SHA-256");
                long done = 0;
                int lastPct = -1;
                try (InputStream in = conn.getInputStream();
                     FileOutputStream fos = new FileOutputStream(out)) {
                    byte[] buf = new byte[64 * 1024];
                    int n;
                    while ((n = in.read(buf)) > 0) {
                        fos.write(buf, 0, n);
                        md.update(buf, 0, n);
                        done += n;
                        if (total > 0) {
                            int pct = (int) Math.min(100, done * 100 / total);
                            if (pct != lastPct) {
                                lastPct = pct;
                                cb.onProgress(pct, done, total);
                            }
                        }
                    }
                    fos.getFD().sync();
                } finally {
                    conn.disconnect();
                }
                if (r.apkSize > 0 && done != r.apkSize) {
                    throw new IllegalStateException("Download incomplete ("
                            + done + " of " + r.apkSize + " bytes).");
                }
                if (!r.sha256.isEmpty()) {
                    String actual = hex(md.digest());
                    if (!actual.equals(r.sha256)) {
                        throw new IllegalStateException(
                                "SHA-256 mismatch. The download does not "
                                        + "match the release digest, so it "
                                        + "was deleted and will not install.");
                    }
                }
                verifyApk(app, out);
                cb.onDone(out, null);
            } catch (Exception e) {
                if (out != null && out.exists() && !out.delete()) {
                    out.deleteOnExit();
                }
                cb.onDone(null, friendlyError(e));
            }
        }, "coldtune-updater-download").start();
    }

    /**
     * Package name, higher versionCode and identical signing
     * certificate as the installed app. Any mismatch stops install.
     */
    static void verifyApk(Context ctx, File apk) throws Exception {
        PackageManager pm = ctx.getPackageManager();
        int flags = PackageManager.GET_SIGNING_CERTIFICATES;
        PackageInfo archive = pm.getPackageArchiveInfo(
                apk.getAbsolutePath(), flags);
        if (archive == null) {
            throw new IllegalStateException(
                    "The downloaded file is not a readable APK.");
        }
        if (!ctx.getPackageName().equals(archive.packageName)) {
            throw new IllegalStateException("Wrong package ("
                    + archive.packageName + "). Not installing.");
        }
        // Equal versionCode is allowed only as the same-signed
        // release build replacing a test build (1.2.0 over
        // 1.2.0-updater-test); a true downgrade never installs.
        if (archive.getLongVersionCode() < installedVersionCode(ctx)) {
            throw new IllegalStateException(
                    "Downloaded build is older than the installed one ("
                            + archive.versionName + "). Not installing.");
        }
        PackageInfo installed = pm.getPackageInfo(
                ctx.getPackageName(), flags);
        String a = certDigest(archive);
        String b = certDigest(installed);
        if (a.isEmpty() || !a.equals(b)) {
            throw new IllegalStateException(
                    "Signing certificate does not match the installed "
                            + "ColdTune. Not installing.");
        }
    }

    private static String certDigest(PackageInfo pi) {
        try {
            if (pi.signingInfo == null) return "";
            Signature[] sigs = pi.signingInfo.getApkContentsSigners();
            if (sigs == null || sigs.length == 0) return "";
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            for (Signature s : sigs) md.update(s.toByteArray());
            return hex(md.digest());
        } catch (Exception e) {
            return "";
        }
    }

    // ---------- install (system confirmation, never silent) ----------

    static boolean canInstall(Context ctx) {
        return ctx.getPackageManager().canRequestPackageInstalls();
    }

    static Intent unknownSourcesIntent(Context ctx) {
        Intent i = new Intent(
                android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES);
        i.setData(android.net.Uri.parse("package:" + ctx.getPackageName()));
        return i;
    }

    static void install(Context ctx, File apk) throws Exception {
        PackageInstaller installer =
                ctx.getPackageManager().getPackageInstaller();
        PackageInstaller.SessionParams params =
                new PackageInstaller.SessionParams(
                        PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        params.setAppPackageName(ctx.getPackageName());
        if (Build.VERSION.SDK_INT >= 31) {
            // We still want the system confirmation dialog; this only
            // states the user already approved inside ColdTune.
            params.setRequireUserAction(
                    PackageInstaller.SessionParams.USER_ACTION_REQUIRED);
        }
        int sessionId = installer.createSession(params);
        PackageInstaller.Session session = installer.openSession(sessionId);
        try {
            long size = apk.length();
            try (OutputStream out = session.openWrite("ColdTune.apk", 0, size);
                 InputStream in = new FileInputStream(apk)) {
                byte[] buf = new byte[64 * 1024];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                session.fsync(out);
            }
            Intent status = new Intent(ctx, InstallReceiver.class);
            status.setAction(InstallReceiver.ACTION);
            int flags = PendingIntent.FLAG_UPDATE_CURRENT
                    | PendingIntent.FLAG_MUTABLE;
            PendingIntent pi = PendingIntent.getBroadcast(
                    ctx, sessionId, status, flags);
            session.commit(pi.getIntentSender());
        } finally {
            session.close();
        }
    }

    // ---------- http helpers ----------

    private static HttpURLConnection open(Context ctx, String url)
            throws Exception {
        HttpURLConnection conn =
                (HttpURLConnection) new URL(url).openConnection();
        conn.setConnectTimeout(15000);
        conn.setReadTimeout(30000);
        conn.setInstanceFollowRedirects(true);
        conn.setRequestProperty("User-Agent",
                "ColdTune/" + installedVersionName(ctx)
                        + " (Android updater)");
        conn.setRequestProperty("Accept", "application/vnd.github+json");
        return conn;
    }

    private static String httpGet(Context ctx, String url) throws Exception {
        HttpURLConnection conn = open(ctx, url);
        try {
            int code = conn.getResponseCode();
            if (code == 403 || code == 429) {
                throw new IllegalStateException(
                        "GitHub rate limit reached. Try again in a while.");
            }
            if (code != HttpURLConnection.HTTP_OK) {
                throw new IllegalStateException(
                        "GitHub answered HTTP " + code + ".");
            }
            StringBuilder sb = new StringBuilder();
            try (BufferedReader br = new BufferedReader(
                    new InputStreamReader(conn.getInputStream(),
                            StandardCharsets.UTF_8))) {
                char[] buf = new char[8192];
                int n;
                while ((n = br.read(buf)) > 0) sb.append(buf, 0, n);
            }
            return sb.toString();
        } finally {
            conn.disconnect();
        }
    }

    static String friendlyError(Exception e) {
        String m = e.getMessage();
        if (m != null && !m.trim().isEmpty()
                && !(e instanceof java.io.IOException)) {
            return m;
        }
        if (e instanceof java.net.UnknownHostException) {
            return "No connection. Check Wi-Fi and try again.";
        }
        if (e instanceof java.net.SocketTimeoutException) {
            return "Connection timed out. Try again.";
        }
        return "Network error"
                + (m != null && !m.trim().isEmpty() ? ": " + m : ".");
    }

    private static String hex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            sb.append(String.format(Locale.US, "%02x", b));
        }
        return sb.toString();
    }
}
