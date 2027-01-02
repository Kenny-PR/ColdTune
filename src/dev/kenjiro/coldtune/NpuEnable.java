package dev.kenjiro.coldtune;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * NPU turn-on (Settings > Advanced, manual tap only, no boot
 * auto-on, no panel toggle, no fake off switch). One button,
 * device profiles: Portal 2 proven; Portal 3 experimental.
 *
 * The Hexagon NPU (CDSP) is marked off by the bootloader at every
 * boot. Bundled GPL-2.0 kernel modules (Portal 2 by The412Banner /
 * O3P Tools; Portal 3 source by yantalibal-null / Nexagon-sm8750,
 * packaged/tested by The412Banner / O3P Tools) mark the CDSP node
 * available so the stock driver binds. They are fenced in
 * third_party/o3p-npu folders with source and license; ColdTune's own
 * code stays MIT. It lasts until restart; restart turns it off
 * again. There is no safe off path while running, so the UI only
 * ever offers "Turn on NPU (until restart)".
 *
 * Gates refuse and load nothing unless chip, firmware, exact
 * kernel and module SHA-256 all match the selected profile:
 * Portal 2 QCS8550 / V1.0.0.338 / 5.15.123-android13-8-g94ea6c79c823;
 * Portal 3 CQ8725S / V1.0.0.259 / 6.6.87-android15-8-maybe-dirty-4k.
 * The root script re-checks every gate before insmod and refuses
 * a second load. Exact failure goes to UI and Save .log.
 */
final class NpuEnable {

    static final String KERNEL = "5.15.123-android13-8-g94ea6c79c823";
    static final String KO_SHA =
            "8b7525e3c3e489db8057a58c3e152e560e540d110ebf8b0e07ce7886532d3b61";
    static final String KERNEL_P3 = "6.6.87-android15-8-maybe-dirty-4k";
    static final String KO_SHA_P3 =
            "a06279d165713227cb8ee0e36967ccb83309278d814de34979953e5253815c1c";
    private static final String PREFS = "coldtune_prefs";
    private static final String KEY_LAST_RESULT = "npuLastResult";
    private static final String KEY_LAST_EPOCH = "npuLastEpoch";
    private static final AtomicBoolean BUSY = new AtomicBoolean(false);
    private static final AtomicBoolean PROBING = new AtomicBoolean(false);

    interface Callback {
        void done(boolean success, String message);
    }

    /** Read-only detected state; refreshed off the main thread. */
    static final class Status {
        boolean probed;
        boolean on;               // CDSP remoteproc state == running
        String cdspState = "unknown";
        boolean moduleLoaded;
        String cdsprpcd = "unknown";
        String soc = "";
        String kernel = "";
        String firmware = "";     // display label, e.g. V1.0.0.338
        boolean supported;        // exact profile gates
        String gateReason = "";   // "" when supported
        String profile = "unsupported"; // portal2 / portal3
        String deviceLabel = "Unsupported device";
        String testedFirmware = "";
        String moduleFile = "";
        String moduleSha = "";
        String loadedName = "";
        String fastRpcNode = "";
        String fastRpcPerms = "absent";
        boolean ready;            // running + node 0666 + cdsprpcd

        String summary() {
            return "profile=" + profile + " on=" + on + " ready=" + ready
                    + " cdspState=" + cdspState
                    + " moduleLoaded=" + moduleLoaded
                    + " cdsprpcd=" + cdsprpcd
                    + " soc=" + soc + " kernel=" + kernel
                    + " firmware=" + firmware
                    + " supported=" + supported
                    + " testedFirmware=" + testedFirmware
                    + " module=" + moduleFile + " loadedName=" + loadedName
                    + " fastRpcNode=" + fastRpcNode
                    + " fastRpcPerms=" + fastRpcPerms
                    + (gateReason.isEmpty() ? "" : " gate=" + gateReason);
        }
    }

    private static volatile Status cached = new Status();
    private static volatile long lastProbeMs;

    private NpuEnable() { }

    static boolean isBusy() { return BUSY.get(); }

    static Status status() { return cached; }

    static String lastResult(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(KEY_LAST_RESULT, "");
    }

    /** Refresh detection off-thread (getprop spawns); throttled. */
    static void refreshAsync(Context ctx, Runnable onDone) {
        long now = System.currentTimeMillis();
        if (now - lastProbeMs < 4000) return;
        if (!PROBING.compareAndSet(false, true)) return;
        lastProbeMs = now;
        final Context app = ctx.getApplicationContext();
        new Thread(() -> {
            try {
                cached = probe(app);
            } catch (Exception ignored) {
            } finally {
                PROBING.set(false);
            }
            if (onDone != null) onDone.run();
        }, "coldtune-npu-probe").start();
    }

    /** Read-only probe. Never loads or writes anything. */
    static Status probe(Context ctx) {
        Status s = new Status();
        s.probed = true;
        s.soc = clean(TuneEngine.socModel());
        s.kernel = kernelRelease();
        s.firmware = firmwareLabel();
        s.cdspState = cdspState();
        s.on = "running".equals(s.cdspState);
        s.cdsprpcd = clean(TuneEngine.getProp("init.svc.vendor.cdsprpcd"));
        if ("QCS8550".equals(s.soc)) {
            s.profile = "portal2"; s.deviceLabel = "Portal 2";
            s.testedFirmware = "V1.0.0.338";
            s.moduleFile = "npu_enable.ko"; s.moduleSha = KO_SHA;
            s.loadedName = "npu_enable"; s.fastRpcNode = "/dev/adsprpc-smd";
            if (!s.testedFirmware.equals(s.firmware)) {
                s.gateReason = "firmware " + s.firmware
                        + " is not tested V1.0.0.338 (Portal 2)";
            } else if (!KERNEL.equals(s.kernel)) {
                s.gateReason = "kernel " + (s.kernel.isEmpty() ? "unknown" : s.kernel)
                        + " is not the tested " + KERNEL
                        + " (firmware V1.0.0.338 only)";
            }
        } else if ("CQ8725S".equals(s.soc)) {
            s.profile = "portal3"; s.deviceLabel = "Portal 3 (experimental)";
            s.testedFirmware = "V1.0.0.259";
            s.moduleFile = "enable_cdsp_own.ko"; s.moduleSha = KO_SHA_P3;
            s.loadedName = "enable_cdsp_kcfi";
            s.fastRpcNode = "/dev/fastrpc-cdsp";
            if (!s.testedFirmware.equals(s.firmware)) {
                s.gateReason = "firmware " + s.firmware
                        + " is not tested V1.0.0.259 (Portal 3 experimental)";
            } else if (!KERNEL_P3.equals(s.kernel)) {
                s.gateReason = "kernel " + (s.kernel.isEmpty() ? "unknown" : s.kernel)
                        + " is not the tested " + KERNEL_P3
                        + " (firmware V1.0.0.259 only)";
            }
        } else {
            s.gateReason = "chip " + (s.soc.isEmpty() ? "unknown" : s.soc)
                    + " is not QCS8550 (Portal 2) or CQ8725S (Portal 3)";
        }
        s.moduleLoaded = !s.loadedName.isEmpty() && moduleLoaded(s.loadedName);
        s.fastRpcPerms = fastRpcPerms(s.fastRpcNode);
        s.ready = s.on && "crw-rw-rw-".equals(s.fastRpcPerms)
                && "running".equals(s.cdsprpcd);
        s.supported = s.gateReason.isEmpty();
        return s;
    }

    private static String clean(String v) {
        if (v == null) return "";
        v = v.trim();
        if (v.startsWith("(") || v.startsWith("no legible")) return "";
        return v;
    }

    private static String kernelRelease() {
        String v = readText(new File("/proc/sys/kernel/osrelease"));
        if (v != null && !v.trim().isEmpty()) return v.trim();
        String p = System.getProperty("os.version");
        return p == null ? "" : p.trim();
    }

    /** Firmware label for the mockup row: V1.0.0.338 when present. */
    private static String firmwareLabel() {
        String[] props = {"ro.build.display.id", "ro.build.id",
                "ro.vendor.build.id", "ro.product.build.id"};
        Pattern ver = Pattern.compile("V\\d+\\.\\d+\\.\\d+\\.\\d+");
        for (String prop : props) {
            String v = clean(TuneEngine.getProp(prop));
            Matcher m = ver.matcher(v);
            if (m.find()) return m.group();
        }
        String display = clean(TuneEngine.getProp("ro.build.display.id"));
        return display.isEmpty() ? "unknown" : display;
    }

    private static File cdspDir() {
        File base = new File("/sys/class/remoteproc");
        File[] entries = base.listFiles();
        if (entries == null) return null;
        for (File r : entries) {
            String name = readText(new File(r, "name"));
            if (name != null
                    && "32300000.remoteproc-cdsp".equals(name.trim())) {
                return r;
            }
        }
        return null;
    }

    private static String cdspState() {
        File r = cdspDir();
        if (r == null) return "absent";
        String state = readText(new File(r, "state"));
        return state == null || state.trim().isEmpty()
                ? "unreadable" : state.trim();
    }

    private static boolean moduleLoaded(String name) {
        String modules = readText(new File("/proc/modules"));
        return modules != null && (modules.contains("\n" + name + " ")
                || modules.startsWith(name + " "));
    }

    private static String fastRpcPerms(String node) {
        if (node == null || node.isEmpty()) return "absent";
        try {
            int mode = android.system.Os.stat(node).st_mode;
            if ((mode & 0170000) == 0) return "absent";
            StringBuilder sb = new StringBuilder();
            sb.append((mode & 0170000) == 0020000 ? 'c' : '-');
            int[] bits = {0400, 0200, 0100, 0040, 0020, 0010, 0004, 0002, 0001};
            char[] chars = {'r','w','x','r','w','x','r','w','x'};
            for (int i = 0; i < bits.length; i++)
                sb.append((mode & bits[i]) != 0 ? chars[i] : '-');
            return sb.toString();
        } catch (Exception e) {
            return "absent";
        }
    }

    /**
     * Turn the NPU on after the warning confirm. Async; callback
     * on the worker thread. Idempotent when already running (the
     * FastRPC permission/service steps still run, like upstream).
     */
    static void enable(Context ctx, Callback cb) {
        if (!BUSY.compareAndSet(false, true)) {
            if (cb != null) cb.done(false, "NPU turn-on is already working.");
            return;
        }
        final Context app = ctx.getApplicationContext();
        new Thread(() -> {
            boolean success = false;
            String message;
            try {
                message = enableSync(app);
                success = message == null;
                if (success) {
                    message = "NPU is ON until you restart. "
                            + "Apps can use the AI chip now.";
                }
            } catch (Exception e) {
                message = "NPU turn-on failed: "
                        + e.getClass().getSimpleName() + ": " + e.getMessage();
            }
            SharedPreferences prefs = app.getSharedPreferences(
                    PREFS, Context.MODE_PRIVATE);
            prefs.edit()
                    .putString(KEY_LAST_RESULT, message)
                    .putLong(KEY_LAST_EPOCH, System.currentTimeMillis() / 1000)
                    .apply();
            MemoryShield.appendLog(app, "NPU enable result: " + message);
            try { cached = probe(app); } catch (Exception ignored) { }
            BUSY.set(false);
            if (cb != null) cb.done(success, message);
        }, "coldtune-npu-enable").start();
    }

    /** Returns null on success, exact failure reason otherwise. */
    private static String enableSync(Context ctx) throws Exception {
        Status s = probe(ctx);
        cached = s;
        if (!s.supported) {
            return "NPU not turned on: " + s.gateReason
                    + ". Nothing was loaded.";
        }
        if (!TuneEngine.pServerAlive()) {
            return "NPU not turned on: PServer unavailable. "
                    + "Nothing was loaded.";
        }
        File dir = npuDir(ctx);
        if (dir == null) {
            return "NPU not turned on: app files folder unavailable.";
        }
        // Extract the bundled GPL module and verify its pinned hash
        // in Java before the root script re-verifies it again.
        File ko = new File(dir, s.moduleFile);
        extractAsset(ctx, "npu/" + s.moduleFile, ko);
        String sha = sha256(ko);
        if (!s.moduleSha.equals(sha)) {
            return "NPU not turned on: module file changed (SHA-256 "
                    + sha + "), not loaded.";
        }
        File result = new File(dir, "npu-result.txt");
        if (result.exists()) result.delete();
        File script = new File(dir, "npu-on.sh");
        writeText(script, scriptText(dir.getAbsolutePath(), s));
        script.setReadable(true, false);
        ko.setReadable(true, false);
        StringBuilder sink = new StringBuilder();
        boolean sent = TuneEngine.transactPServer(
                "sh " + script.getAbsolutePath(),
                line -> sink.append(line).append('\n'));
        if (!sent) {
            return "NPU not turned on: PServer did not accept the "
                    + "script. Nothing was loaded.";
        }
        // Script waits up to ~40 s internally; poll its result file.
        long deadline = System.currentTimeMillis() + 60_000;
        String content = "";
        while (System.currentTimeMillis() < deadline) {
            String read = readText(result);
            if (read != null) {
                content = read;
                if (content.contains("DONE ")) break;
            }
            Thread.sleep(500);
        }
        MemoryShield.appendLog(ctx, "NPU script result:\n"
                + (content.isEmpty() ? "(no result file)" : content.trim()));
        if (!content.contains("DONE ")) {
            return "NPU turn-on did not finish in time; check Save log. "
                    + "Last state: " + cdspState() + ".";
        }
        if (content.contains("DONE PASS")) {
            // Verify by readback, never trust the script alone.
            Status after = probe(ctx);
            cached = after;
            if (after.on && ("portal2".equals(s.profile) || after.ready))
                return null;
            return "NPU script reported success but CDSP state is "
                    + after.cdspState + ", FastRPC " + after.fastRpcNode
                    + " " + after.fastRpcPerms + ", cdsprpcd "
                    + after.cdsprpcd + ".";
        }
        String reason = "unknown step";
        for (String line : content.split("\n")) {
            if (line.startsWith("FAIL ")) reason = line.substring(5).trim();
        }
        return "NPU not turned on: " + reason;
    }

    private static File npuDir(Context ctx) {
        File base = TuneEngine.filesDir(ctx);
        if (base == null) base = ctx.getFilesDir();
        if (base == null) return null;
        File dir = new File(base, "npu");
        if (!dir.exists() && !dir.mkdirs()) return null;
        return dir;
    }

    private static void extractAsset(Context ctx, String asset, File out)
            throws Exception {
        File tmp = new File(out.getParentFile(), out.getName() + ".tmp");
        try (InputStream in = ctx.getAssets().open(asset);
             FileOutputStream fos = new FileOutputStream(tmp)) {
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) fos.write(buf, 0, n);
        }
        if (!tmp.renameTo(out)) {
            try (InputStream in = new FileInputStream(tmp);
                 FileOutputStream fos = new FileOutputStream(out)) {
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) > 0) fos.write(buf, 0, n);
            }
            tmp.delete();
        }
    }

    private static String sha256(File f) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-256");
        try (InputStream in = new FileInputStream(f)) {
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
        }
        StringBuilder sb = new StringBuilder();
        for (byte b : md.digest()) sb.append(String.format("%02x", b));
        return sb.toString();
    }

    /**
     * Root script: upstream O3P Tools steps (GPL-2.0 component,
     * see third_party/o3p-npu/settings/npu-on.sh) with ColdTune
     * result reporting. Every gate is re-checked here before
     * insmod; any mismatch refuses and loads nothing.
     */
    private static String scriptText(String dir, Status s) {
        if ("portal3".equals(s.profile)) return scriptTextPortal3(dir);
        return "#!/system/bin/sh\n"
                + "# ColdTune NPU turn-on: O3P Tools method by "
                + "The412Banner (GPL-2.0 module).\n"
                + "set +e\numask 000\n"
                + "DIR='" + dir + "'\n"
                + "KO=\"$DIR/npu_enable.ko\"\n"
                + "OUT=\"$DIR/npu-result.txt\"\n"
                + "KO_SHA=" + KO_SHA + "\n"
                + "KERNEL=" + KERNEL + "\n"
                + "say() { echo \"$*\" >> \"$OUT\"; }\n"
                + "fail() { say \"FAIL $*\"; say \"DONE FAIL\"; exit 1; }\n"
                + ": > \"$OUT\"; chmod 666 \"$OUT\" 2>/dev/null\n"
                + "cdsp_dir() { for r in /sys/class/remoteproc/remoteproc*; do "
                + "[ \"$(cat $r/name 2>/dev/null)\" = \"32300000.remoteproc-cdsp\" ] "
                + "&& { echo $r; return; }; done; }\n"
                + "cdsp_state() { r=$(cdsp_dir); [ -n \"$r\" ] && cat $r/state "
                + "|| echo absent; }\n"
                + "soc=$(getprop ro.soc.model); kr=$(uname -r)\n"
                + "say \"soc=$soc kernel=$kr state_before=$(cdsp_state)\"\n"
                + "if [ \"$soc\" != \"QCS8550\" ]; then "
                + "fail \"chip $soc is not QCS8550 (Portal 2 only), nothing loaded\"; fi\n"
                + "if [ \"$kr\" != \"$KERNEL\" ]; then "
                + "fail \"kernel $kr is not the tested $KERNEL (firmware V1.0.0.338 only), module NOT loaded\"; fi\n"
                + "st=$(cdsp_state)\n"
                + "if [ \"$st\" = \"running\" ]; then\n"
                + "  say \"NPU already ON\"\n"
                + "else\n"
                + "  if ! grep -q '^npu_enable ' /proc/modules; then\n"
                + "    [ -f \"$KO\" ] || fail \"module file missing at $KO\"\n"
                + "    sha=$(sha256sum \"$KO\" | cut -d' ' -f1)\n"
                + "    say \"module sha256=$sha\"\n"
                + "    [ \"$sha\" = \"$KO_SHA\" ] || "
                + "fail \"module file changed (SHA-256 $sha), not loaded\"\n"
                + "    mkdir -p /data/local/tmp/npu\n"
                + "    cp \"$KO\" /data/local/tmp/npu/npu_enable.ko "
                + "&& chmod 644 /data/local/tmp/npu/npu_enable.ko\n"
                + "    /system/bin/insmod /data/local/tmp/npu/npu_enable.ko; rc=$?\n"
                + "    say \"insmod rc=$rc\"\n"
                + "    [ $rc -eq 0 ] || fail \"insmod failed rc=$rc\"\n"
                + "  else\n"
                + "    say \"module already loaded\"\n"
                + "  fi\n"
                + "  i=0; while [ $i -lt 10 ] && [ -z \"$(cdsp_dir)\" ]; "
                + "do sleep 1; i=$((i+1)); done\n"
                + "  r=$(cdsp_dir)\n"
                + "  [ -n \"$r\" ] || fail \"no NPU processor entry after loading the module\"\n"
                + "  if [ \"$(cat $r/state)\" != \"running\" ]; then\n"
                + "    if [ -e /sys/kernel/boot_cdsp/boot ]; then "
                + "echo 1 > /sys/kernel/boot_cdsp/boot; "
                + "else echo start > $r/state; fi\n"
                + "    say \"start requested\"\n"
                + "  fi\n"
                + "  i=0; while [ $i -lt 30 ] && [ \"$(cdsp_state)\" != \"running\" ]; "
                + "do sleep 1; i=$((i+1)); done\n"
                + "  st=$(cdsp_state)\n"
                + "  say \"NPU state: $st\"\n"
                + "  [ \"$st\" = \"running\" ] || "
                + "fail \"CDSP state is $st after 30s, not running\"\n"
                + "fi\n"
                + "chmod 0666 /dev/adsprpc-smd 2>/dev/null; "
                + "say \"adsprpc-smd chmod rc=$? perms=$(ls -l /dev/adsprpc-smd 2>/dev/null | cut -c1-10)\"\n"
                + "setprop vendor.fastrpc.disable.cdsprpcd.daemon 0\n"
                + "start vendor.cdsprpcd 2>/dev/null\n"
                + "sleep 1\n"
                + "say \"cdsprpcd=$(getprop init.svc.vendor.cdsprpcd) state_after=$(cdsp_state)\"\n"
                + "say \"DONE PASS\"\n"
                + "exit 0\n";
    }


    /** Portal 3 root script: upstream O3P steps, stricter result.
     *  Refuses double load; success needs CDSP running, FastRPC
     *  node 0666 and cdsprpcd running. Manual tap only. */
    private static String scriptTextPortal3(String dir) {
        return "#!/system/bin/sh\n"
                + "# ColdTune Portal 3 NPU: yantalibal-null module,\n"
                + "# The412Banner/O3P packaging (GPL-2.0).\n"
                + "set +e\numask 000\n"
                + "DIR='" + dir + "'\n"
                + "KO=\"$DIR/enable_cdsp_own.ko\"\n"
                + "OUT=\"$DIR/npu-result.txt\"\n"
                + "KO_SHA=" + KO_SHA_P3 + "\n"
                + "KERNEL=" + KERNEL_P3 + "\n"
                + "say() { echo \"$*\" >> \"$OUT\"; }\n"
                + "fail() { say \"FAIL $*\"; say \"DONE FAIL\"; exit 1; }\n"
                + ": > \"$OUT\"; chmod 666 \"$OUT\" 2>/dev/null\n"
                + "cdsp_dir() { for r in /sys/class/remoteproc/remoteproc*; do "
                + "[ \"$(cat $r/name 2>/dev/null)\" = \"32300000.remoteproc-cdsp\" ] "
                + "&& { echo $r; return; }; done; }\n"
                + "cdsp_state() { r=$(cdsp_dir); [ -n \"$r\" ] && cat $r/state "
                + "|| echo absent; }\n"
                + "soc=$(getprop ro.soc.model); kr=$(uname -r); "
                + "fw=$(getprop ro.build.display.id)\n"
                + "say \"profile=portal3 soc=$soc kernel=$kr firmware=$fw "
                + "state_before=$(cdsp_state)\"\n"
                + "if [ \"$soc\" != \"CQ8725S\" ]; then "
                + "fail \"chip $soc is not CQ8725S (Portal 3), nothing loaded\"; fi\n"
                + "case \"$fw\" in *V1.0.0.259*) ;; *) "
                + "fail \"firmware $fw is not tested V1.0.0.259, module NOT loaded\";; esac\n"
                + "if [ \"$kr\" != \"$KERNEL\" ]; then "
                + "fail \"kernel $kr is not the tested $KERNEL (firmware V1.0.0.259 only), module NOT loaded\"; fi\n"
                + "st=$(cdsp_state)\n"
                + "if [ \"$st\" = \"running\" ]; then\n"
                + "  say \"NPU already ON\"\n"
                + "else\n"
                + "  if grep -q '^enable_cdsp_kcfi ' /proc/modules; then "
                + "fail \"module already loaded but CDSP is $st; restart, do not load twice\"; fi\n"
                + "  [ -f \"$KO\" ] || fail \"module file missing at $KO\"\n"
                + "  sha=$(sha256sum \"$KO\" | cut -d' ' -f1)\n"
                + "  say \"module sha256=$sha\"\n"
                + "  [ \"$sha\" = \"$KO_SHA\" ] || "
                + "fail \"module file changed (SHA-256 $sha), not loaded\"\n"
                + "  mkdir -p /data/local/tmp/npu\n"
                + "  cp \"$KO\" /data/local/tmp/npu/enable_cdsp_own.ko "
                + "&& chmod 644 /data/local/tmp/npu/enable_cdsp_own.ko\n"
                + "  /system/bin/insmod /data/local/tmp/npu/enable_cdsp_own.ko; rc=$?\n"
                + "  say \"insmod rc=$rc\"\n"
                + "  [ $rc -eq 0 ] || fail \"insmod failed rc=$rc\"\n"
                + "  i=0; while [ $i -lt 30 ] && [ \"$(cdsp_state)\" != \"running\" ]; "
                + "do sleep 1; i=$((i+1)); done\n"
                + "  st=$(cdsp_state); say \"NPU state: $st\"\n"
                + "  [ \"$st\" = \"running\" ] || "
                + "fail \"CDSP state is $st after 30s, not running; restart before retry\"\n"
                + "fi\n"
                + "[ -e /dev/fastrpc-cdsp ] || "
                + "fail \"CDSP running but /dev/fastrpc-cdsp is absent\"\n"
                + "chmod 0666 /dev/fastrpc-cdsp; rc=$?\n"
                + "perms=$(ls -l /dev/fastrpc-cdsp 2>/dev/null | cut -c1-10)\n"
                + "say \"fastrpc-cdsp chmod rc=$rc perms=$perms\"\n"
                + "[ \"$perms\" = \"crw-rw-rw-\" ] || "
                + "fail \"CDSP running but FastRPC perms are $perms, not crw-rw-rw-\"\n"
                + "start vendor.cdsprpcd 2>/dev/null\n"
                + "i=0; while [ $i -lt 5 ] && "
                + "[ \"$(getprop init.svc.vendor.cdsprpcd)\" != \"running\" ]; "
                + "do sleep 1; i=$((i+1)); done\n"
                + "helper=$(getprop init.svc.vendor.cdsprpcd)\n"
                + "say \"cdsprpcd=$helper state_after=$(cdsp_state)\"\n"
                + "[ \"$helper\" = \"running\" ] || "
                + "fail \"CDSP running but cdsprpcd is $helper, not running\"\n"
                + "say \"DONE PASS\"\n"
                + "exit 0\n";
    }

    static String reportSection(Context ctx) {
        StringBuilder sb = new StringBuilder();
        String ts = LogFmt.now();
        Status s = cached;
        sb.append(LogFmt.section("NPU"));
        sb.append(ts).append(" I/Npu: ").append(s.summary())
                .append(" busy=").append(BUSY.get())
                .append(" fingerprint=").append(Build.FINGERPRINT)
                .append('\n');
        sb.append(ts).append(" I/Npu: module=")
                .append(s.moduleFile.isEmpty() ? "none" : s.moduleFile)
                .append(" credit=The412Banner/O3P-Tools+yantalibal-null")
                .append(" license=GPL-2.0 sha256=")
                .append(s.moduleSha.isEmpty() ? "none" : s.moduleSha)
                .append('\n');
        String last = lastResult(ctx);
        sb.append(ts).append(" I/Npu: lastResult=")
                .append(last.isEmpty() ? "never-run" : last)
                .append(" lastEpoch=")
                .append(ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                        .getLong(KEY_LAST_EPOCH, 0))
                .append('\n');
        File dir = npuDir(ctx);
        String result = dir == null ? null
                : readText(new File(dir, "npu-result.txt"));
        sb.append(ts).append(" I/Npu: scriptResult=")
                .append(result == null || result.trim().isEmpty()
                        ? "absent" : result.trim().replace('\n', ' '))
                .append('\n');
        return sb.toString();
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
}
