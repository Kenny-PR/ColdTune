package dev.kenjiro.coldtune;

import android.content.Context;
import android.os.Build;
import android.os.IBinder;
import android.os.Parcel;
import android.os.SystemClock;
import android.view.WindowManager;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * FPS meter v2 (own implementation, 2026-12-28).
 *
 * Why v2: the old meter divided one layer's totalFrames delta by our
 * wall clock between TimeStats dumps, then held a ghost value through
 * median+EMA smoothing. On a Shadow of the Tomb Raider recomp it sat
 * stuck at 37 FPS while the game itself said 20 or less.
 *
 * Primary signal: real present timestamps from
 * `dumpsys SurfaceFlinger --latency <layer>` for foreground-layer
 * candidates (probed, most recent present wins, SurfaceView/BLAST
 * preferred). FPS over a rolling 2 s window of presents:
 * (frames-1)/(last-first), with idle intervals >= 100 ms excluded
 * from the effective span (menu/loading gaps are not gameplay).
 * No median/EMA on the control signal: the 2 s window is the
 * smoothing. FPS is clamped to the panel refresh, never rejected.
 * Late = interval > target period + half a vsync (relative to the
 * Auto target, not a fixed 25 ms).
 *
 * Accuracy fix (code104, Kenjiro: HUD read much higher than the
 * game in DroidDeck): (1) layer choice is by surface class first
 * (SurfaceView/BLAST of the foreground package), never by raw
 * present count -- counting presents literally preferred the
 * fastest UI/activity layer over a slower game surface;
 * (2) FPS math includes every interval in the window, idle
 * >=100 ms gaps included, so hitches/pauses lower the reading
 * instead of being deleted from the average; (3) the global
 * TimeStats histogram is whole-screen (HUD/system/fastest layer
 * included) and is never displayed as game FPS -- HUD shows the
 * last real layer value briefly, then "--"; (4) display hold
 * shortened 5 s -> 2.5 s so a stale high value cannot linger.
 *
 * Display validity is separate from Auto validity (code78,
 * Minecraft Dungeons log: 144 ghost + 118 stale of 324 samples,
 * HUD blank in game, touch/exit/panel revived it). The HUD/panel
 * display any credible presenting signal: a ghost latency/global
 * window still displays its computed FPS (clamped to refresh),
 * and the last displayed value holds 5 s while re-probing;
 * "--" only after 5 s with no credible frames. Auto validity
 * (autoValid) stays strict: ghost/display-fallback/hold samples
 * are ghost=true, autoValid=false, and Auto holds, never decides
 * or climbs on them. Panel and HUD read the same snapshot, so
 * opening the panel cannot change display validity.
 *
 * Limitation: the global TimeStats histogram is whole-screen; it
 * cannot exclude ColdTune HUD/panel, system bars or touch/pointer
 * layers. That is why it is display-only fallback evidence and
 * never Auto evidence.
 *
 * Fallback: if --latency yields no usable timestamps at all, the
 * global TimeStats presentToPresent histogram (dump+clear per
 * window, bins < 100 ms snapped to vsync multiples, FPS =
 * 1000/mean interval, clamped to refresh). The active signal is
 * logged in every diagnostic line.
 *
 * Dash fix (code106, Windblown in DroidDeck, log 2026-12-31):
 * the game BLAST layer existed and presented, but its
 * actual-present column carried only 1-3 valid timestamps per
 * probe (the rest pending), so every window was ghost, the
 * meter engaged the whole-screen fallback, code104 correctly
 * refused to display that, and the HUD sat on "--" for minutes
 * while the game ran ~50 FPS. Fixes: (1) per layer, use the
 * densest valid timestamp column (actual preferred; desired /
 * ready when actual is sparse) -- still that one game layer,
 * slow intervals still counted; (2) a ghost latency window
 * with a displayable FPS is never discarded for the global
 * fallback dash; (3) com.odin.gameassistant (AYN overlay) is
 * not a foreground game package. Dash only when nothing
 * presents for >2.5 s.
 *
 * Layer TimeStats (code107, Windblown log 2026-12-31): the
 * densest-column hypothesis was false -- all three --latency
 * columns are sparse on the DroidDeck BLAST layer (valid
 * d8/a11/r8 of 127 rows), fg was fixed but HUD still dashed
 * 159/200 and sparse bursts showed a wrong ~110. New signal:
 * per-layer TimeStats totalFrames delta for the chosen game
 * SurfaceView/BLAST layer over the ~1 s dump window (never
 * the global histogram). --latency is trusted only when dense
 * (>=10 active intervals in the 2 s window) on a surface-tier
 * layer, or when no surface candidate exists. Layer choice
 * is surface tier first among presenting layers, so a 27 FPS
 * game surface beats a 90 FPS UI layer; a lower tier is used
 * only when the surface presented nothing in the window.
 *
 * Revert (code110, Kenjiro: "lets revert when it worked"):
 * code104-109 accuracy/dash fixes left Windblown dashed
 * 195/200. Display behavior restored to code98/pre-104:
 * fastest presenting layer wins, idle >=100 ms gaps excluded
 * from the average, global TimeStats histogram displayed as
 * fallback, 5 s display hold. Trade-off returns honestly:
 * DroidDeck readings can inflate (90 vs AYN 27) because the
 * fastest/UI layer and whole-screen frames count. Auto stays
 * strict where possible: global/fallback/ghost samples are
 * autoValid=false; only non-ghost latency feeds Auto.
 *
 * Concepts were studied from other projects (observe only, per
 * Kenjiro); all code here is ColdTune's own. The mechanisms
 * (--latency, TimeStats) are Android system diagnostics.
 */
public class FpsMeter {

    public static class LayerWindow {
        public String name;
        public long frames;          // presents in the window
        public double fps;           // clamped FPS shown / fed to Auto (-1 = stale)
        public double avgMs;         // mean active present interval
        public double p50Ms, p90Ms, p99Ms;
        public long late25;          // legacy field: late vs target threshold
        public long late50;          // intervals > 50 ms
        public long dropped = -1;
        public double dumpAvgFps = -1;
        public double rawFps;        // before refresh clamp
        public double histFps = -1;
        public double latePct;       // late / active intervals, target-relative
        public boolean ghost;        // idle/stale: not gameplay evidence
        public long idleIntervals;   // >=100 ms gaps in window (diag)
    }

    public static class Snapshot {
        public long atMs;
        public double windowSec;
        public LayerWindow main;
        public List<LayerWindow> top = new ArrayList<>();
        public String refreshStats = "";
        public String error = null;
        public double rawFps = -1;
        /** Kept for API compatibility; v2 has no smoothing, equals fps. */
        public double smoothedFps = -1;
        public boolean ghost = false;
        public boolean stale = false;
        /** v2 clamps instead of rejecting; always false. */
        public boolean rejected = false;
        public long frames = 0;
        public double windowMs = 0;  // present span of the window
        public double refreshHz = 120.0;
        public String signal = "none"; // latency | timestats-global | none
        public String diag = "";
        /** What HUD/panel show; >0 even on ghost fallback/hold. */
        public double displayFps = -1;
        /** Strict gameplay evidence for Auto; false on fallback/hold. */
        public boolean autoValid = false;
        public long wallAtMs = 0;
        /** Per-layer TimeStats evidence (code107 diag). */
        public long tsTotal = -1, tsDelta = -1;
        public String transInfo = "none", tsLayersInfo = "none";
        public double tsSpanMs = -1;
    }

    /** Result of reducing present timestamps to FPS/late. */
    static class Calc {
        double rawFps = -1, fps = -1, avgMs = -1, latePct = 0;
        /** Credible presenting FPS for display even when ghost. */
        double displayFps = -1;
        double p50 = -1, p90 = -1, p99 = -1, spanMs = 0;
        long frames = 0;
        int activeIntervals = 0, idleIntervals = 0, lateIntervals = 0;
        boolean ghost = true;
    }

    private static final long WINDOW_NS = 2_000_000_000L;
    private static final long STALE_MS = 1500L;
    /** Display hold: last displayed FPS stays up to 2.5 s while the
     *  layer is re-probed (ghost=true, autoValid=false). */
    private static final long HOLD_MS = 5000L; // code110 revert: code98 hold
    /** Re-probe every candidate at least this often, even while the
     *  locked layer looks valid: a touch-only UI layer can look
     *  alive on touch and then go silent while the real game
     *  surface presents underneath (Minecraft Dungeons, code76). */
    private static final long REPROBE_MS = 4000L;
    /** Locked layer silent this long -> probe all next sample. */
    private static final long LAYER_QUIET_MS = 800L;
    private static final double IDLE_MS = 100.0;

    private final Context ctx;
    private volatile boolean measuring = false;
    private volatile boolean timeStatsOn = false;
    private volatile boolean pendingReset = false;
    private volatile boolean trimRequested = false;
    private volatile int generation = 0;
    private boolean useFallback = false;
    private long sessionStartMs = 0;
    private int samples = 0;
    private final StringBuilder log = new StringBuilder();

    // Latency state
    private String foregroundPkg = "";
    private List<String> candidates = new ArrayList<>();
    private String currentLayer = "";
    private final TreeSet<Long> presents = new TreeSet<>();
    private long lastNewestPresent = -1;
    private long lastAdvanceUptimeMs = 0;
    private long lastProbeAllMs = 0;
    private int latencyEmptyStreak = 0;
    private int fallbackSamples = 0;
    // Loading-screen recovery (v1.9.1): consecutive ghost/stale/--
    // latency windows, and a force-reprobe latch so a menu->game
    // surface swap is re-resolved on the very next sample instead
    // of waiting out the old 5 s probe throttle.
    private int invalidStreak = 0;
    private boolean forceProbeAll = false;
    private String lastProbeReason = "start";
    // Code120 auto-reprobe: toggling HUD off/on grabbed the real
    // DroidDeck game FPS (17 vs VKD3D 22.7) because reset drops
    // the locked layer/candidates/presents and hysteresis. Do
    // that automatically on HUD start, foreground change, and
    // ghost/stale or implausibly-high-vs-surface readings.
    // Display hold is kept, so this cannot dash a presenting
    // game; display/Auto validity logic is otherwise unchanged.
    private static final long AUTO_REPROBE_COOLDOWN_MS = 5000L;
    private volatile String pendingAutoReprobeReason = "";
    private volatile int autoReprobeCount = 0;
    private volatile long lastAutoReprobeMs = 0;
    private volatile String lastAutoReprobeReason = "none";
    private double lastSurfaceLowFps = -1;
    private long lastSurfaceLowAtMs = 0;
    private long lastSampleAtMs = 0;

    // Last good reading, held only briefly (<= STALE_MS).
    private double lastGoodFps = -1, lastGoodRaw = -1, lastGoodLate = 0;
    private double lastGoodAvgMs = -1;
    private long lastGoodAtMs = 0;
    private String lastGoodLayer = "";
    private double lastDisplayFps = -1;
    private long lastDisplayAtMs = 0;
    private boolean probing = false;
    private String lastCandidateDiag = "none";
    private Map<String, String> lastColumnInfo = new java.util.HashMap<>();
    // Per-layer TimeStats state (code107): cumulative counters
    // from the last dump, keyed by base layer name (slices of
    // the same layer aggregated), plus per-layer histograms.
    private final Map<String, Long> prevLayerFrames = new java.util.HashMap<>();
    private final Map<String, TreeMap<Integer, Long>> prevLayerHist =
            new java.util.HashMap<>();
    private long prevTsDumpAtMs = 0;
    // Code108 menu-close lock: locked TimeStats game layer and
    // its baseline survive DroidDeck menu open/close, latency
    // recovery and counter-slice flips (log 2026-12-31: tsTotal
    // flipped 1310 -> static 9 -> 1348, dash on menu close).
    private String lockedTsKey = "", lockedTsName = "";
    private long lockedTsTotal = -1;
    private final Map<String, Integer> tsResetStreaks =
            new java.util.HashMap<>();
    private String lastDisplaySignal = "";
    // Code109 burst counter: DroidDeck SessionActivity totalFrames
    // stays static for many 1 s dumps, then jumps in a burst
    // (log 2026-12-31: 1260 static ~35 samples, then +60/+28/
    // +92/+146). FPS = burst delta / elapsed since the counter
    // last changed; between bursts the average holds up to
    // 10 s while the fg game layer is present (ghost for Auto
    // once stale >2 s), never dash on a single delta=0 dump.
    private String burstKey = "", burstName = "";
    private long burstChangeAtMs = 0, burstAtMs = 0;
    private double burstFps = -1;
    private static final long BURST_HOLD_MS = 10000L;
    private static final long BURST_MAX_SPAN_MS = 10000L;
    private String pendingTrans = "none";
    private long tsEnabledAtMs = 0;
    private List<String> excludedLayers = new ArrayList<>();
    // Code111 A/B bars probe: our own HUD layer is probed for
    // presents (measured, not computed) but removed before
    // pickLayer, so it can never be measured as the game.
    private String hudLayerName = "";
    private int hudPresents2s = -1;
    // Code112 probe diagnostics only (display logic unchanged):
    // last per-layer TimeStats evidence + clear-window tracking.
    // tsdump runs with -clear, so totalFrames is frames since
    // the last clear; deltaVsPrev is also logged so cumulative
    // vs cleared semantics are distinguishable from the log.
    private String lastTsLayersInfo = "none";
    private long lastTsLayersAtMs = 0;
    private long lastTsClearMs = 0;
    private long lastProbeTsMs = 0;
    private final Map<String, Long> probeTsPrev = new java.util.HashMap<>();

    // Session stats
    private double minFps = -1, maxFps = -1, sumFps = 0;
    private double minRawFps = -1, maxRawFps = -1, sumRawFps = 0;
    private int fpsSamples = 0, rawSamples = 0;
    private int ghostSamples = 0, staleSamples = 0, layerSwitches = 0;
    private int latencySamples = 0, timestatsSamples = 0;
    private String lastMainName = "", lastSignal = "none";
    private final java.util.ArrayDeque<String> diagLog = new java.util.ArrayDeque<>();

    private volatile Snapshot latest;
    private Thread samplerThread;
    private volatile boolean samplerRunning;
    private int nonce = 0;

    public FpsMeter(Context ctx) { this.ctx = ctx.getApplicationContext(); }

    public boolean isMeasuring() { return measuring; }
    public boolean isEnabledByUs() { return timeStatsOn; }

    /** Panel refresh is the physical FPS ceiling (Portal: 120 Hz). */
    public double refreshHz() {
        try {
            WindowManager wm = (WindowManager)
                    ctx.getSystemService(Context.WINDOW_SERVICE);
            if (wm != null && wm.getDefaultDisplay() != null) {
                float hz = wm.getDefaultDisplay().getRefreshRate();
                if (hz >= 30f && hz <= 240f) return hz;
            }
        } catch (Exception ignored) { }
        return 120.0;
    }

    /** Auto target (30/60/120) drives the late threshold. */
    private int targetFps() {
        int t = ctx.getSharedPreferences("coldtune_prefs", Context.MODE_PRIVATE)
                .getInt("autoFpsTarget", 60);
        return t == 30 || t == 120 ? t : 60;
    }

    private void log(String s) {
        synchronized (log) {
            log.append(new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date()))
               .append(' ').append(s).append('\n');
        }
    }

    /**
     * ANR fix (code87): start/stop never wait on the sampler.
     * The sampler thread owns all sampling state; start only flips
     * flags and queues the reset for the sampler to apply between
     * samples, stop only flips flags (the sampler itself runs the
     * TimeStats-disable script). Previously start/stop were
     * synchronized on this instance while the sampler held that
     * same lock through runScript() waits of up to 6 s, and the
     * static acquire/release held the class lock while calling
     * them -- so a main-thread hudEnabled() read (app open, panel
     * stats) could block >5 s behind a slow dumpsys/PServer queue
     * and Android killed ColdTune with an input ANR.
     */
    public String start() {
        if (measuring) return null;
        generation++;
        pendingReset = true;
        measuring = true;
        startSampler();
        return null;
    }

    /** Queue an auto-reprobe; sampler applies it (owns state).
     *  Periodic reasons obey 5 s cooldown; hud-start/fg-change
     *  are immediate, matching the manual toggle. */
    void requestAutoReprobe(String reason) {
        boolean immediate = "hud-start".equals(reason)
                || "fg-change".equals(reason);
        long now = SystemClock.uptimeMillis();
        if (!immediate && lastAutoReprobeMs > 0
                && now - lastAutoReprobeMs < AUTO_REPROBE_COOLDOWN_MS)
            return;
        if (pendingAutoReprobeReason.isEmpty() || immediate)
            pendingAutoReprobeReason = reason;
    }

    private void applyPendingAutoReprobe() {
        String reason = pendingAutoReprobeReason;
        if (reason == null || reason.isEmpty()) return;
        pendingAutoReprobeReason = "";
        autoReprobeCount++;
        lastAutoReprobeMs = SystemClock.uptimeMillis();
        lastAutoReprobeReason = reason;
        lastProbeReason = "auto-" + reason;
        // Mimic HUD toggle reset for layer identity only.
        candidates = new ArrayList<>();
        currentLayer = "";
        presents.clear();
        lastNewestPresent = -1;
        lastAdvanceUptimeMs = 0;
        invalidStreak = 0;
        useFallback = false;
        forceProbeAll = true;
        log("FPS auto-reprobe #" + autoReprobeCount
                + " reason=" + reason);
    }

    private void maybeAutoReprobe(Snapshot snap) {
        if (snap == null) return;
        String diag = snap.diag == null ? "" : snap.diag;
        if (diag.contains("verdict=ghost-display-fallback")
                || diag.contains("verdict=ghost-stale")
                || snap.stale) {
            requestAutoReprobe(snap.stale ? "stale" : "ghost");
        } else if (snap.displayFps > 75
                && lastSurfaceLowFps > 0 && lastSurfaceLowFps <= 35
                && SystemClock.uptimeMillis() - lastSurfaceLowAtMs < 6000L) {
            requestAutoReprobe("high-vs-surface");
        }
    }

    private void resetState() {
        useFallback = false;
        sessionStartMs = SystemClock.uptimeMillis();
        samples = 0;
        foregroundPkg = "";
        candidates = new ArrayList<>();
        currentLayer = "";
        presents.clear();
        lastNewestPresent = -1;
        lastAdvanceUptimeMs = 0;
        lastProbeAllMs = 0;
        latencyEmptyStreak = 0;
        fallbackSamples = 0;
        invalidStreak = 0;
        forceProbeAll = false;
        autoReprobeCount = 0;
        lastAutoReprobeMs = 0;
        lastAutoReprobeReason = "none";
        lastSurfaceLowFps = -1; lastSurfaceLowAtMs = 0;
        lastGoodFps = -1; lastGoodAtMs = 0; lastGoodLayer = "";
        lastDisplayFps = -1; lastDisplayAtMs = 0; probing = false;
        lastCandidateDiag = "none"; excludedLayers = new ArrayList<>();
        prevLayerFrames.clear(); prevLayerHist.clear();
        prevTsDumpAtMs = 0; tsEnabledAtMs = 0;
        lockedTsKey = ""; lockedTsName = ""; lockedTsTotal = -1;
        tsResetStreaks.clear(); lastDisplaySignal = "";
        burstKey = ""; burstName = ""; burstChangeAtMs = 0;
        burstAtMs = 0; burstFps = -1;
        pendingTrans = "none";
        minFps = maxFps = -1; sumFps = 0; fpsSamples = 0;
        minRawFps = maxRawFps = -1; sumRawFps = 0; rawSamples = 0;
        ghostSamples = 0; staleSamples = 0; layerSwitches = 0;
        latencySamples = 0; timestatsSamples = 0;
        synchronized (diagLog) { diagLog.clear(); }
        latest = null;
        lastMainName = ""; lastSignal = "none";
        log("FPS meter v2 start: --latency present timestamps, "
                + "2 s rolling window, no EMA/median");
    }

    public void stop() {
        measuring = false;
        generation++;
        Thread t = samplerThread;
        if (t != null) t.interrupt(); // wake waits; sampler rechecks flags
    }

    /** Emergency TimeStats off, even if not measuring. The sampler
     *  thread runs the disable script; this never blocks. */
    public String forceDisable() {
        stop();
        startSampler(); // ensure a thread exists to run tsdisable
        return null;
    }

    /**
     * Latest centrally-sampled snapshot (panel/HUD/Auto share one
     * 1 Hz stream). If the sampler itself stalls, the value is
     * dropped to stale instead of staying stuck on screen.
     */
    public Snapshot sample() {
        Snapshot snap = latest;
        long now = SystemClock.uptimeMillis();
        if (snap == null) {
            Snapshot empty = new Snapshot();
            empty.atMs = now;
            empty.stale = true;
            empty.ghost = true;
            empty.error = measuring ? "measuring" : "not measuring";
            return empty;
        }
        if (now - snap.atMs > 2500L) {
            // Sampler stalled (slow dumpsys under RAM pressure):
            // hold the last valid value for display up to HOLD_MS
            // (ghost=true keeps Auto from deciding on it), then
            // blank. Never blank a presenting game at 1.5-2 s.
            Snapshot stale = new Snapshot();
            stale.atMs = now;
            stale.ghost = true;
            stale.signal = snap.signal;
            stale.refreshHz = snap.refreshHz;
            double shown = snap.displayFps > 0 ? snap.displayFps
                    : snap.main != null ? snap.main.fps : -1;
            boolean hold = shown > 0 && now - snap.atMs <= HOLD_MS;
            stale.stale = !hold;
            stale.displayFps = hold ? shown : -1;
            stale.autoValid = false;
            stale.wallAtMs = System.currentTimeMillis();
            LayerWindow w = new LayerWindow();
            w.name = lastMainName;
            w.fps = hold ? shown : -1;
            w.avgMs = hold && snap.main != null ? snap.main.avgMs : -1;
            w.ghost = true;
            stale.main = w;
            stale.diag = "FPSdiag signal=" + snap.signal
                    + " layer=" + lastMainName
                    + " fg=" + foregroundPkg
                    + " frames=0 spanMs=0 raw=-1 fps=" + w.fps
                    + " displayed=" + stale.displayFps
                    + " autoValid=false late=-1 verdict="
                    + (hold ? "sampler-hold" : "stale-sampler")
                    + " barsAnimated=" + FpsHudService.barsAnimated(ctx)
                    + " hudPresents2s=" + hudPresents2s
                    + " hudLayer=" + (hudLayerName.isEmpty()
                            ? "none" : hudLayerName)
                    + " staleAgeMs=" + (now - snap.atMs)
                    + " consumers=" + consumerSummary()
                    + " tsLayers=[" + lastTsLayersInfo + "]"
                    + " candidates=[" + lastCandidateDiag + "]";
            return stale;
        }
        return snap;
    }

    private void startSampler() {
        synchronized (this) {
            if (samplerThread != null && samplerThread.isAlive()) return;
            samplerRunning = true;
            samplerThread = new Thread(() -> {
                while (true) {
                    try {
                        if (trimRequested) {
                            trimRequested = false;
                            candidates = new ArrayList<>();
                            presents.clear();
                            forceProbeAll = true;
                        }
                        if (!measuring) {
                            if (timeStatsOn) {
                                String err = runScript("tsdisable");
                                log(err == null ? "TimeStats off (-disable)"
                                        : "TimeStats disable failed: " + err);
                                if (err == null) timeStatsOn = false;
                            }
                            Thread.sleep(250);
                            continue;
                        }
                        if (pendingReset) {
                            pendingReset = false;
                            resetState();
                        }
                        long t0 = SystemClock.uptimeMillis();
                        int gen = generation;
                        Snapshot snap = sampleInternal();
                        maybeAutoReprobe(snap);
                        if (snap != null && gen == generation && measuring) {
                            latest = snap;
                        }
                        long wait = 1000L - (SystemClock.uptimeMillis() - t0);
                        Thread.sleep(Math.max(120L, wait));
                    } catch (InterruptedException e) {
                        // stop()/start() wake-up: loop and recheck flags.
                    } catch (Exception e) {
                        try { Thread.sleep(250); }
                        catch (InterruptedException ignored) { }
                    }
                }
            }, "coldtune-fps-sampler");
            samplerThread.setDaemon(true);
            samplerThread.start();
        }
    }

    // ---------------- sampling ----------------

    private Snapshot sampleInternal() {
        Snapshot snap = new Snapshot();
        snap.refreshHz = refreshHz();
        if (!measuring) {
            snap.atMs = SystemClock.uptimeMillis();
            snap.error = "not measuring";
            snap.stale = true; snap.ghost = true;
            return snap;
        }
        samples++;
        applyPendingAutoReprobe();
        String fg = QuickPanelService.foregroundPackage();
        if (fg == null) fg = "";
        // AYN assistant overlay is not the game (code106 log:
        // fg=com.odin.gameassistant over DroidDeck Windblown).
        if (isOverlayPackage(fg)) fg = foregroundPkg;
        if (!fg.isEmpty() && !fg.equals(foregroundPkg)) {
            foregroundPkg = fg;
            // New foreground app: drop the TimeStats lock (menu
            // open/close keeps the same fg, so lock survives it).
            lockedTsKey = ""; lockedTsName = ""; lockedTsTotal = -1;
            burstKey = ""; burstName = ""; burstFps = -1;
            burstChangeAtMs = 0; burstAtMs = 0;
            candidates = new ArrayList<>();
            currentLayer = "";
            presents.clear();
            lastNewestPresent = -1;
            lastAdvanceUptimeMs = 0;
            lastGoodFps = -1; lastGoodAtMs = 0;
            latencyEmptyStreak = 0;
            invalidStreak = 0;
            forceProbeAll = true;
            autoReprobeCount++;
            lastAutoReprobeMs = SystemClock.uptimeMillis();
            lastAutoReprobeReason = "fg-change";
            lastProbeReason = "auto-fg-change";
            log("FPS auto-reprobe #" + autoReprobeCount
                    + " reason=fg-change fg=" + fg);
            if (useFallback) {
                useFallback = false;
                if (timeStatsOn) { runScript("tsdisable"); timeStatsOn = false; }
                log("foreground changed; retrying --latency for " + fg);
            }
        }

        if (!useFallback) {
            Snapshot lat = sampleLatency(snap);
            if (lat == null) {
                // --latency signal unavailable outright.
                useFallback = true;
                fallbackSamples = 0;
                log("signal switch latency -> timestats-global "
                        + "(latency unavailable)");
                return finish(sampleGlobalTimeStats(snap));
            }
            if (isValid(lat)) {
                invalidStreak = 0;
                // Code108: keep TimeStats counters running while
                // measuring. Disabling on latency recovery reset
                // every per-layer counter and baseline, so the
                // next menu close dashed while re-warming. The
                // sampler still disables it when measuring stops.
                ensureTimeStatsOn();
                return finish(lat);
            }
            // Ghost/stale/-- window: first invalid window
            // pre-warms TimeStats; second switches display to
            // global TimeStats instead of sitting on "--".
            invalidStreak++;
            forceProbeAll = true;
            if (lat.displayFps > 0) {
                // Presenting game layer, ghost for Auto only:
                // display it, never trade it for a global dash.
                ensureTimeStatsOn();
                return finish(lat);
            }
            if (invalidStreak == 1) {
                ensureTimeStatsOn();
                return finish(lat);
            }
            useFallback = true;
            fallbackSamples = 0;
            log("signal switch latency -> timestats-global after "
                    + invalidStreak + " stale/ghost windows");
            return finish(sampleGlobalTimeStats(snap));
        }
        // Fallback engaged: keep re-probing --latency every
        // sample so we switch back when timestamps return;
        // until then display global TimeStats FPS (code98).
        fallbackSamples++;
        probing = true;
        Snapshot probe = sampleLatency(new Snapshot());
        probing = false;
        if (probe != null && probe.displayFps > 0 && !isValid(probe)) {
            // Ghost-but-presenting dense latency beats dash.
            forceProbeAll = true;
            return finish(probe);
        }
        if (probe != null && isValid(probe)) {
            useFallback = false;
            invalidStreak = 0;
            forceProbeAll = false;
            // Code108: TimeStats stays on (baseline survives).
            log("signal switch timestats-global -> latency layer="
                    + currentLayer);
            probe.refreshHz = snap.refreshHz;
            probe.diag = diagLine(probe, "ok");
            pushDiag(probe.diag);
            return finish(probe);
        }
        forceProbeAll = true;
        return finish(sampleGlobalTimeStats(snap));
    }

    static boolean isOverlayPackage(String pkg) {
        return pkg != null && (pkg.equals("com.odin.gameassistant")
                || pkg.contains("gameassistant"));
    }

    private static boolean isValid(Snapshot snap) {
        return snap != null && !snap.ghost && !snap.stale
                && snap.main != null && snap.main.fps > 0;
    }

    /** Enable+clear TimeStats once so a fallback dump has a window. */
    private boolean ensureTimeStatsOn() {
        if (timeStatsOn) return true;
        String err = runScript("tsenable");
        if (err != null) {
            log("TimeStats pre-warm failed: " + err);
            return false;
        }
        timeStatsOn = true;
        tsEnabledAtMs = SystemClock.uptimeMillis();
        lastTsClearMs = tsEnabledAtMs;
        probeTsPrev.clear();
        prevLayerFrames.clear(); prevLayerHist.clear(); prevTsDumpAtMs = 0;
        log("TimeStats pre-warmed (per-layer counters from zero)");
        return true;
    }

    /**
     * One --latency sample. Returns null only when the signal is
     * unavailable (no candidates, script failure, or no timestamp
     * rows at all across probes) so the caller can fall back.
     * A layer that exists but stopped presenting returns a stale
     * snapshot, never a stuck value; the caller counts consecutive
     * stale/ghost windows and engages the global fallback after 2
     * (v1.9.1 loading fix), while this method re-probes every
     * candidate with a fresh layer list on each stale sample.
     */
    private Snapshot sampleLatency(Snapshot snap) {
        long now = SystemClock.uptimeMillis();
        // Re-probe ALL candidates (with a fresh layer list) on
        // every sample while stale/ghost: menu->loading->game swaps
        // the presenting surface under the same package, and the
        // old 5 s throttle + cached candidate list left the meter
        // pinned to a dead menu layer showing "--".
        boolean quiet = lastAdvanceUptimeMs > 0
                && now - lastAdvanceUptimeMs > LAYER_QUIET_MS;
        boolean periodic = lastProbeAllMs == 0
                || now - lastProbeAllMs >= REPROBE_MS;
        boolean needProbeAll = forceProbeAll
                || currentLayer.isEmpty()
                || candidates.isEmpty() || quiet || periodic;
        lastProbeReason = forceProbeAll ? "forced"
                : currentLayer.isEmpty() ? "no-layer"
                : candidates.isEmpty() ? "no-candidates"
                : quiet ? "layer-quiet" : periodic ? "periodic" : "locked";
        if (needProbeAll) {
            List<String> previous = candidates;
            if (!refreshCandidates() && previous.isEmpty()) {
                if (++latencyEmptyStreak >= 2) return null;
                return staleSnapshot(snap, "latency", "no-layer");
            }
            if (candidates.isEmpty()) candidates = previous;
        }
        List<String> toProbe = needProbeAll
                ? new ArrayList<>(candidates)
                : java.util.Collections.singletonList(currentLayer);
        if (needProbeAll && !hudLayerName.isEmpty()
                && !toProbe.contains(hudLayerName))
            toProbe.add(hudLayerName); // probe-only, removed below
        if (needProbeAll) lastProbeAllMs = now;
        if (!writeCandidates(toProbe)) return null;
        String err = runScript("latency");
        snap.atMs = SystemClock.uptimeMillis();
        if (err != null) {
            log("latency script failed: " + err);
            if (++latencyEmptyStreak >= 2) return null;
            return staleSnapshot(snap, "latency", "script-error");
        }
        String text = readFile(latencyFile());
        LatencyParse parsed = parseLatencyFull(text);
        Map<String, List<Long>> byLayer = parsed.byLayer;
        lastColumnInfo = parsed.columnInfo;
        if (byLayer.isEmpty()) {
            // No timestamp rows at all: signal unavailable here.
            if (++latencyEmptyStreak >= 2) {
                log("latency unavailable (no timestamp rows); "
                        + "falling back to global TimeStats");
                useFallback = true;
                fallbackSamples = 0;
                return null;
            }
            return staleSnapshot(snap, "latency", "empty");
        }
        latencyEmptyStreak = 0;
        List<Long> hudPresents = null;
        if (needProbeAll && !hudLayerName.isEmpty()) {
            hudPresents = byLayer.remove(hudLayerName);
            if (hudPresents == null || hudPresents.isEmpty()) {
                hudPresents2s = 0;
            } else {
                long newestHp = hudPresents.get(hudPresents.size() - 1);
                int n = 0;
                for (long p : hudPresents)
                    if (p > newestHp - WINDOW_NS) n++;
                hudPresents2s = n;
            }
        }
        if (needProbeAll) {
            lastCandidateDiag = candidateDiag(byLayer, hudPresents);
            // Evidence for high-vs-surface auto-reprobe: a fresh
            // game-surface candidate presenting slowly while the
            // displayed (fastest/UI) reading is >75.
            lastSurfaceLowFps = -1;
            long freshestAll = -1;
            for (List<Long> ps : byLayer.values())
                if (!ps.isEmpty())
                    freshestAll = Math.max(freshestAll, ps.get(ps.size() - 1));
            for (Map.Entry<String, List<Long>> e : byLayer.entrySet()) {
                if (layerRank(e.getKey()) >= 3 || e.getValue().isEmpty())
                    continue;
                List<Long> ps = e.getValue();
                if (freshestAll - ps.get(ps.size() - 1) > 1_000_000_000L)
                    continue;
                int recent = 0;
                for (long pp : ps) if (pp > freshestAll - WINDOW_NS) recent++;
                double est = recent / 2.0;
                if (recent >= 4 && est <= 35
                        && (lastSurfaceLowFps < 0 || est < lastSurfaceLowFps))
                    lastSurfaceLowFps = est;
            }
            if (lastSurfaceLowFps > 0) lastSurfaceLowAtMs = now;
            // Code112 probe: per-layer TimeStats evidence on the
            // latency path too, at most every REPROBE_MS. Never
            // while probing/fallback: tsdump -clear would starve
            // the global display dump that follows. Display
            // logic and layer pick are untouched.
            if (!probing && !useFallback && timeStatsOn
                    && now - lastProbeTsMs >= REPROBE_MS
                    && runScript("tsdump") == null) {
                lastProbeTsMs = SystemClock.uptimeMillis();
                updateTsLayersDiag(readFile(dumpFile()),
                        lastProbeTsMs);
                snap.tsLayersInfo = lastTsLayersInfo;
            }
        }

        String chosen;
        List<Long> chosenPresents;
        if (needProbeAll) {
            chosen = pickLayer(byLayer);
            if (chosen == null) return staleSnapshot(snap, "latency", "no-presents");
            chosenPresents = byLayer.get(chosen);
            if (!chosen.equals(currentLayer)) {
                if (!currentLayer.isEmpty()) layerSwitches++;
                currentLayer = chosen;
                presents.clear();
                lastNewestPresent = -1;
                lastAdvanceUptimeMs = 0;
            }
        } else {
            chosen = currentLayer;
            chosenPresents = byLayer.get(chosen);
            if (chosenPresents == null || chosenPresents.isEmpty()) {
                forceProbeAll = true; // re-resolve all candidates next sample
                return staleSnapshot(snap, "latency", "layer-gone");
            }
        }

        long newest = chosenPresents.get(chosenPresents.size() - 1);
        if (newest > lastNewestPresent) {
            lastNewestPresent = newest;
            lastAdvanceUptimeMs = snap.atMs;
        }
        for (long p : chosenPresents) presents.add(p);
        long pruneBefore = lastNewestPresent - WINDOW_NS - 1_000_000_000L;
        while (!presents.isEmpty() && presents.first() < pruneBefore)
            presents.pollFirst();

        long sinceAdvance = lastAdvanceUptimeMs > 0
                ? snap.atMs - lastAdvanceUptimeMs : Long.MAX_VALUE;
        if (sinceAdvance > STALE_MS) {
            forceProbeAll = true;
            return staleSnapshot(snap, "latency", "stale");
        }

        // Estimate "now" in present-clock terms so the 2 s window
        // slides even between samples; old presents age out instead
        // of freezing the reading.
        long presentNow = lastNewestPresent
                + Math.max(0, sinceAdvance) * 1_000_000L;
        List<Long> window = new ArrayList<>();
        for (long p : presents) {
            if (p > presentNow - WINDOW_NS && p <= presentNow) window.add(p);
        }
        Calc calc = computeFromPresents(window, targetFps(), snap.refreshHz);
        // Code110 revert: no dense/surface display gate (that
        // dashed Windblown). Display always; Auto strictness
        // only: a UI/activity layer speaking while a surface
        // candidate exists is ghost for Auto, shown on HUD.
        if (layerRank(chosen) >= 3) {
            for (String cand : candidates) {
                if (layerRank(cand) < 3) { calc.ghost = true; break; }
            }
        }
        return snapshotFromCalc(snap, "latency", chosen, calc);
    }

    /** One per-layer TimeStats record, slices aggregated. */
    static class LayerTs {
        String name; String pkg = "";
        long totalFrames = 0;
        TreeMap<Integer, Long> hist = new TreeMap<>();
    }

    /**
     * Parse per-layer sections of a TimeStats dump. Format:
     * global block first (ignored -- whole-screen, never game
     * FPS), then records starting "layerName = <name>" with
     * "packageName = ...", "totalFrames = N" and histograms.
     * Duplicate layerName slices (refresh/render-rate) are
     * aggregated by base name, counters and histograms summed;
     * keeping only one slice was a known impossible-reading
     * cause. First totalFrames per record only (later fields
     * like totalTimelineFrames are different counters).
     */
    static Map<String, LayerTs> parseLayerTimeStats(String text) {
        Map<String, LayerTs> out = new java.util.LinkedHashMap<>();
        if (text == null || text.isEmpty()) return out;
        String[] parts = text.split("(?m)^layerName = ");
        Pattern totalPat = Pattern.compile("(?m)^totalFrames = (\\d+)");
        Pattern pkgPat = Pattern.compile("(?m)^packageName = (\\S+)");
        for (int i = 1; i < parts.length; i++) {
            String section = parts[i];
            int nl = section.indexOf('\n');
            String name = (nl >= 0 ? section.substring(0, nl) : section).trim();
            if (name.isEmpty()) continue;
            Matcher tm = totalPat.matcher(section);
            if (!tm.find()) continue;
            long total = Long.parseLong(tm.group(1));
            String key = baseName(name);
            LayerTs rec = out.get(key);
            if (rec == null) {
                rec = new LayerTs();
                rec.name = name;
                Matcher pm = pkgPat.matcher(section);
                if (pm.find()) rec.pkg = pm.group(1);
                out.put(key, rec);
            }
            rec.totalFrames += total;
            for (Map.Entry<Integer, Long> e
                    : parseGlobalHistogram(section).entrySet())
                rec.hist.put(e.getKey(),
                        rec.hist.getOrDefault(e.getKey(), 0L) + e.getValue());
        }
        return out;
    }

    /** Menu/launcher UI that must never speak as game FPS. */
    static boolean isNonGameUiLayer(String name) {
        if (name == null) return false;
        String n = name.toLowerCase(Locale.US);
        if (n.contains("launcher3") || n.contains("quicksteplauncher"))
            return true;
        // DroidDeck's own menu activity; a normal game's
        // MainActivity under another package stays eligible.
        return n.contains("droiddeck") && n.contains(".mainactivity");
    }

    /** Hold the last burst average between counter bursts. */
    private Snapshot burstHoldSnapshot(Snapshot snap, String why) {
        if (burstFps <= 0 || burstAtMs == 0) return null;
        long age = snap.atMs - burstAtMs;
        if (age < 0 || age > BURST_HOLD_MS) return null;
        if (isNonGameUiLayer(burstName)) return null;
        Calc calc = new Calc();
        calc.frames = 0;
        calc.spanMs = age;
        calc.rawFps = burstFps;
        calc.displayFps = burstFps;
        calc.avgMs = 1000.0 / burstFps;
        calc.ghost = true; // Auto never decides on a held burst
        snap.tsTotal = lockedTsTotal;
        snap.tsDelta = 0;
        snap.tsSpanMs = age;
        snap.transInfo = "burst-hold:" + why + " ageMs=" + age
                + " fps=" + String.format(Locale.US, "%.1f", burstFps);
        Snapshot out = snapshotFromCalc(snap, "timestats-layer",
                burstName, calc);
        // snapshotFromCalc refreshed lastDisplayAtMs; restore the
        // burst time so the 10 s hold cannot renew itself.
        lastDisplayAtMs = burstAtMs;
        out.transInfo = snap.transInfo;
        return out;
    }

    /**
     * Per-layer TimeStats sample (code107): FPS = totalFrames
     * delta of the chosen game layer / wall span between dumps
     * (~1 s), clamped to refresh, slow counts. Counters are
     * cumulative since enable+clear; tsdump no longer clears.
     * Choice among presenting layers is surface tier first
     * (27 FPS surface beats 90 FPS UI); lower tier only when
     * the surface presented nothing this window. Global
     * histogram is never used as game FPS.
     */
    private Snapshot sampleLayerTimeStats(Snapshot snap) {
        if (!timeStatsOn) {
            if (!ensureTimeStatsOn()) {
                snap.atMs = SystemClock.uptimeMillis();
                snap.error = "timestats enable failed";
                return staleSnapshot(snap, "timestats-layer", "enable-failed");
            }
            snap.atMs = SystemClock.uptimeMillis();
            return staleSnapshot(snap, "timestats-layer", "warming");
        }
        String err = runScript("tsdump");
        snap.atMs = SystemClock.uptimeMillis();
        if (err != null) {
            snap.error = err;
            return staleSnapshot(snap, "timestats-layer", "dump-failed");
        }
        Map<String, LayerTs> layers = parseLayerTimeStats(readFile(dumpFile()));
        if (layers.isEmpty())
            return staleSnapshot(snap, "timestats-layer", "no-layer-sections");

        boolean zeroBaseline = prevTsDumpAtMs == 0
                && tsEnabledAtMs > 0
                && snap.atMs - tsEnabledAtMs >= 400
                && snap.atMs - tsEnabledAtMs <= 4000;
        long prevAt = zeroBaseline ? tsEnabledAtMs : prevTsDumpAtMs;
        double spanMs = prevAt > 0 ? snap.atMs - prevAt : -1;

        // Snapshot current counters as next baseline, always.
        Map<String, Long> curFrames = new java.util.HashMap<>();
        Map<String, TreeMap<Integer, Long>> curHist = new java.util.HashMap<>();
        for (Map.Entry<String, LayerTs> e : layers.entrySet()) {
            curFrames.put(e.getKey(), e.getValue().totalFrames);
            curHist.put(e.getKey(), e.getValue().hist);
        }

        if (spanMs < 400 || spanMs > BURST_MAX_SPAN_MS) {
            prevLayerFrames.clear(); prevLayerFrames.putAll(curFrames);
            prevLayerHist.clear(); prevLayerHist.putAll(curHist);
            prevTsDumpAtMs = snap.atMs;
            Snapshot hold = prevAt == 0 ? null
                    : burstHoldSnapshot(snap, "span-out-of-range");
            if (hold != null) return hold;
            return staleSnapshot(snap, "timestats-layer",
                    prevAt == 0 ? "warming-baseline" : "span-out-of-range");
        }

        // Rank presenting layers: locked game layer first while
        // its counter increases (menu open/close must not swap
        // identity), else surface tier first, then delta.
        // Code108: a counter that goes DOWN is a slice flip or
        // layer recreation, never a baseline: keep the higher
        // baseline so the next full dump still yields the real
        // delta (log: 1310 -> static 9 -> 1348 delta=38). Only
        // accept a lower counter after 3 consecutive dumps.
        LayerTs best = null; long bestDelta = -1; int bestTier = -1;
        LayerTs bestIdle = null; int bestIdleTier = -1;
        StringBuilder tsLayers = new StringBuilder();
        boolean lockedSeen = false;
        for (Map.Entry<String, LayerTs> e : layers.entrySet()) {
            LayerTs rec = e.getValue();
            if (isSystemLayer(rec.name)) continue;
            if (isNonGameUiLayer(rec.name)) continue;
            boolean relevant = layerRank(rec.name) < 3
                    || (!foregroundPkg.isEmpty()
                            && (rec.name.contains(foregroundPkg)
                                    || rec.pkg.equals(foregroundPkg)));
            if (!relevant) continue;
            Long prev = zeroBaseline ? Long.valueOf(0)
                    : prevLayerFrames.get(e.getKey());
            if (prev == null) {
                if (tsLayers.length() < 220)
                    tsLayers.append(rec.name).append('=')
                            .append(rec.totalFrames).append("/new ");
                continue; // new layer: baseline next dump
            }
            long delta = rec.totalFrames - prev;
            if (tsLayers.length() < 220)
                tsLayers.append(rec.name).append('=')
                        .append(rec.totalFrames).append('/')
                        .append(delta).append(' ');
            boolean isLocked = e.getKey().equals(lockedTsKey);
            if (isLocked) lockedSeen = true;
            if (delta < 0) {
                int streak = tsResetStreaks.getOrDefault(e.getKey(), 0) + 1;
                tsResetStreaks.put(e.getKey(), streak);
                if (streak < 3) {
                    // Keep higher baseline in curFrames merge below.
                    curFrames.put(e.getKey(), prev);
                    if (isLocked) pendingTrans = "counter-reset-held:"
                            + rec.name + " " + prev + "->"
                            + rec.totalFrames + " streak=" + streak;
                    continue;
                }
                tsResetStreaks.remove(e.getKey());
                if (isLocked) pendingTrans = "counter-reset-accepted:"
                        + rec.name + " " + prev + "->" + rec.totalFrames;
                continue; // re-baselined by curFrames overwrite
            }
            tsResetStreaks.remove(e.getKey());
            int tier = layerTier(rec.name, foregroundPkg)
                    + (isLocked && delta > 0 ? 1000 : 0);
            if (delta > 0) {
                if (tier > bestTier
                        || (tier == bestTier && delta > bestDelta)) {
                    best = rec; bestDelta = delta; bestTier = tier;
                }
            } else {
                int idleTier = tier + (isLocked ? 1000 : 0);
                if (idleTier > bestIdleTier) {
                    bestIdle = rec; bestIdleTier = idleTier;
                }
            }
        }
        snap.tsLayersInfo = tsLayers.length() == 0
                ? "none" : tsLayers.toString().trim();
        if (!lockedTsKey.isEmpty() && !lockedSeen)
            pendingTrans = "locked-absent:" + lockedTsName
                    + " tsTotal=" + lockedTsTotal;
        TreeMap<Integer, Long> prevHist = best == null ? null
                : prevLayerHist.get(baseName(best.name));
        // Merge baselines: never overwrite a higher baseline
        // with a lower slice total; absent layers keep theirs
        // so a menu-close disappearance does not reset delta.
        for (Map.Entry<String, Long> e : curFrames.entrySet()) {
            Long old = prevLayerFrames.get(e.getKey());
            if (old == null || e.getValue() >= old
                    || !tsResetStreaks.containsKey(e.getKey()))
                prevLayerFrames.put(e.getKey(), e.getValue());
        }
        for (Map.Entry<String, TreeMap<Integer, Long>> e
                : curHist.entrySet())
            prevLayerHist.put(e.getKey(), e.getValue());
        prevTsDumpAtMs = snap.atMs;

        if (best == null) {
            // Counter static this dump: hold the burst average
            // up to 10 s while the fg game layer is present;
            // delta=0 on one 1 s dump is not a dash (code109).
            if (bestIdle != null || lockedSeen) {
                Snapshot hold = burstHoldSnapshot(snap, "delta0");
                if (hold != null) {
                    hold.tsLayersInfo = snap.tsLayersInfo;
                    return hold;
                }
            }
            snap.tsTotal = !lockedTsKey.isEmpty() && lockedSeen
                    ? lockedTsTotal
                    : bestIdle == null ? lockedTsTotal
                    : bestIdle.totalFrames;
            snap.tsDelta = 0; snap.tsSpanMs = spanMs;
            snap.transInfo = pendingTrans; pendingTrans = "none";
            Snapshot stale = staleSnapshot(snap, "timestats-layer",
                    "layer-no-frames");
            stale.tsTotal = snap.tsTotal; stale.tsDelta = 0;
            stale.tsSpanMs = spanMs;
            stale.transInfo = snap.transInfo;
            stale.tsLayersInfo = snap.tsLayersInfo;
            if (bestIdle != null && stale.main != null)
                stale.main.name = bestIdle.name;
            return stale;
        }

        // Burst math (code109): delta accumulated since the
        // counter last changed, divided by that actual elapsed
        // time (spans up to ~10 s), not by this 1 s dump span.
        String bestKey0 = baseName(best.name);
        long elapsedMs = bestKey0.equals(burstKey) && burstChangeAtMs > 0
                ? snap.atMs - burstChangeAtMs : (long) spanMs;
        if (elapsedMs < 400) elapsedMs = (long) spanMs;
        boolean longStatic = elapsedMs > BURST_MAX_SPAN_MS;
        double effSpanMs = longStatic ? spanMs : elapsedMs;
        double rawBurst = bestDelta / (effSpanMs / 1000.0);
        // Reject only implausible after span math: above refresh
        // (slice-reset return etc.) holds/re-baselines, no spike.
        if (rawBurst > snap.refreshHz * 1.25 + 5) {
            snap.tsTotal = best.totalFrames;
            snap.tsDelta = bestDelta; snap.tsSpanMs = effSpanMs;
            snap.transInfo = "ts-jump-held:" + best.name
                    + " tsTotal=" + best.totalFrames
                    + " delta=" + bestDelta
                    + " effSpanMs=" + (long) effSpanMs;
            burstKey = bestKey0; burstName = best.name;
            burstChangeAtMs = snap.atMs;
            Snapshot hold = burstHoldSnapshot(snap, "ts-jump");
            if (hold != null) {
                hold.tsLayersInfo = snap.tsLayersInfo;
                return hold;
            }
            Snapshot stale = staleSnapshot(snap, "timestats-layer",
                    "ts-jump");
            stale.tsTotal = snap.tsTotal; stale.tsDelta = bestDelta;
            stale.tsSpanMs = effSpanMs;
            stale.transInfo = snap.transInfo;
            stale.tsLayersInfo = snap.tsLayersInfo;
            if (stale.main != null) stale.main.name = best.name;
            return stale;
        }

        Calc calc = new Calc();
        calc.frames = bestDelta;
        calc.spanMs = effSpanMs;
        calc.rawFps = rawBurst;
        calc.displayFps = Math.min(snap.refreshHz, calc.rawFps);
        calc.avgMs = calc.rawFps > 0 ? 1000.0 / calc.rawFps : -1;
        calc.activeIntervals = (int) Math.min(Integer.MAX_VALUE, bestDelta);
        // Late % from this layer's histogram delta when present.
        calc.latePct = latePctFromHistDelta(prevHist, best.hist,
                targetFps(), snap.refreshHz);
        if (calc.latePct < 0) {
            double t = targetFps();
            calc.latePct = calc.rawFps >= t ? 0
                    : Math.min(100.0, (1.0 - calc.rawFps / t) * 100.0);
        }
        // Auto-valid only on a fresh, dense-enough burst; a
        // multi-second average is display-only ghost evidence.
        if (bestDelta >= 8 && effSpanMs <= 2000 && !longStatic) {
            calc.fps = calc.displayFps;
            calc.ghost = false;
        }
        burstKey = bestKey0; burstName = best.name;
        burstChangeAtMs = snap.atMs; burstAtMs = snap.atMs;
        burstFps = calc.displayFps;
        if (longStatic)
            pendingTrans = "burst-long-static:elapsedMs=" + elapsedMs
                    + " delta=" + bestDelta;
        snap.tsTotal = best.totalFrames;
        snap.tsDelta = bestDelta;
        snap.tsSpanMs = effSpanMs;
        String bestKey = baseName(best.name);
        if (!bestKey.equals(lockedTsKey)) {
            pendingTrans = "layer:" + (lockedTsName.isEmpty()
                    ? "none" : lockedTsName) + " tsTotal="
                    + lockedTsTotal + " -> " + best.name
                    + " tsTotal=" + best.totalFrames;
            log("FPS transition " + pendingTrans);
            lockedTsKey = bestKey;
        }
        lockedTsName = best.name;
        lockedTsTotal = best.totalFrames;
        snap.transInfo = pendingTrans; pendingTrans = "none";
        currentLayer = best.name;
        lastAdvanceUptimeMs = snap.atMs;
        return snapshotFromCalc(snap, "timestats-layer", best.name, calc);
    }

    /** Late fraction from per-layer histogram counter delta. */
    static double latePctFromHistDelta(TreeMap<Integer, Long> prev,
                                       TreeMap<Integer, Long> cur,
                                       int target, double refreshHz) {
        if (cur == null || cur.isEmpty()) return -1;
        double lateMs = lateThresholdMs(target, refreshHz);
        long total = 0, late = 0;
        for (Map.Entry<Integer, Long> e : cur.entrySet()) {
            long before = prev == null ? 0
                    : prev.getOrDefault(e.getKey(), 0L);
            long d = e.getValue() - before;
            if (d <= 0) continue;
            total += d;
            if (e.getKey() >= IDLE_MS || e.getKey() > lateMs) late += d;
        }
        if (total < 5) return -1;
        return 100.0 * late / total;
    }

    /** Global TimeStats fallback sample (code98 display path):
     *  dump+clear window, whole-screen histogram displayed,
     *  ghost for Auto. */
    private Snapshot sampleGlobalTimeStats(Snapshot snap) {
        if (!timeStatsOn) {
            if (!ensureTimeStatsOn()) {
                snap.atMs = SystemClock.uptimeMillis();
                snap.error = "timestats enable failed";
                return staleSnapshot(snap, "timestats-global", "enable-failed");
            }
            snap.atMs = SystemClock.uptimeMillis();
            return staleSnapshot(snap, "timestats-global", "warming");
        }
        String err = runScript("tsdump");
        snap.atMs = SystemClock.uptimeMillis();
        if (err != null) {
            snap.error = err;
            return staleSnapshot(snap, "timestats-global", "dump-failed");
        }
        String dumpText = readFile(dumpFile());
        updateTsLayersDiag(dumpText, snap.atMs);
        snap.tsLayersInfo = lastTsLayersInfo;
        Calc calc = computeFromGlobalHistogram(dumpText,
                targetFps(), snap.refreshHz);
        if (calc.displayFps <= 0)
            return staleSnapshot(snap, "timestats-global", "empty");
        return snapshotFromCalc(snap, "timestats-global",
                foregroundPkg.isEmpty() ? "global" : foregroundPkg, calc);
    }

    private Snapshot snapshotFromCalc(Snapshot snap, String signal,
                                      String layer, Calc calc) {
        snap.signal = signal;
        snap.frames = calc.frames;
        snap.windowMs = calc.spanMs;
        snap.windowSec = calc.spanMs / 1000.0;
        snap.rawFps = calc.rawFps;
        LayerWindow w = new LayerWindow();
        w.name = layer;
        w.frames = calc.frames;
        w.rawFps = calc.rawFps;
        w.avgMs = calc.avgMs;
        w.p50Ms = calc.p50; w.p90Ms = calc.p90; w.p99Ms = calc.p99;
        w.latePct = calc.latePct;
        w.late25 = calc.lateIntervals;
        w.ghost = calc.ghost;
        snap.main = w;
        w.idleIntervals = calc.idleIntervals;
        lastMainName = layer;
        lastSignal = signal;
        if ("timestats-global".equals(signal)) {
            // Code110 revert to code98: whole-screen histogram
            // IS displayed as fallback (can inflate in
            // DroidDeck), but never feeds Auto.
            snap.ghost = true;
            snap.autoValid = false;
            snap.stale = false;
            snap.displayFps = calc.displayFps;
            snap.smoothedFps = calc.displayFps;
            w.fps = calc.displayFps;
            w.ghost = true;
            lastDisplayFps = calc.displayFps;
            lastDisplayAtMs = snap.atMs;
            lastDisplaySignal = signal;
            snap.wallAtMs = System.currentTimeMillis();
            snap.diag = diagLine(snap, "global-display-fallback");
            if (!probing) { ghostSamples++; pushDiag(snap.diag); }
            return snap;
        }

        snap.wallAtMs = System.currentTimeMillis();
        if (calc.ghost || calc.fps <= 0) {
            forceProbeAll = true;
            // Display fallback: a ghost window with credible
            // presenting frames still displays its FPS. Auto
            // validity stays false; Auto holds on this sample.
            if (!probing) ghostSamples++;
            snap.ghost = true;
            snap.autoValid = false;
            if (calc.displayFps > 0) {
                w.fps = calc.displayFps;
                snap.displayFps = calc.displayFps;
                snap.smoothedFps = calc.displayFps;
                snap.stale = false;
                lastDisplayFps = calc.displayFps;
                lastDisplayAtMs = snap.atMs;
                lastDisplaySignal = signal;
                snap.diag = diagLine(snap, "ghost-display-fallback");
            } else if (lastDisplayFps > 0
                    && snap.atMs - lastDisplayAtMs <= HOLD_MS) {
                w.fps = lastDisplayFps;
                snap.displayFps = lastDisplayFps;
                snap.smoothedFps = lastDisplayFps;
                snap.stale = false;
                snap.diag = diagLine(snap, "ghost-display-hold");
            } else {
                snap.stale = true;
                w.fps = -1;
                snap.displayFps = -1;
                snap.smoothedFps = -1;
                snap.diag = diagLine(snap, "ghost-stale");
            }
            if (!probing) pushDiag(snap.diag);
            return snap;
        }

        w.fps = calc.fps;
        snap.displayFps = calc.fps;
        snap.autoValid = true;
        snap.smoothedFps = calc.fps;
        snap.ghost = false;
        snap.stale = false;
        if ("latency".equals(signal)) forceProbeAll = false;
        lastGoodFps = calc.fps;
        lastGoodRaw = calc.rawFps;
        lastGoodLate = calc.latePct;
        lastGoodAvgMs = calc.avgMs;
        lastGoodAtMs = snap.atMs;
        lastGoodLayer = layer;
        lastDisplayFps = calc.fps;
        lastDisplayAtMs = snap.atMs;
        lastDisplaySignal = signal;
        snap.diag = diagLine(snap, "ok");
        if (!probing) pushDiag(snap.diag);
        return snap;
    }

    private Snapshot staleSnapshot(Snapshot snap, String signal, String verdict) {
        if ("latency".equals(signal)) forceProbeAll = true;
        if (snap.atMs == 0) snap.atMs = SystemClock.uptimeMillis();
        snap.signal = signal;
        snap.ghost = true;
        snap.autoValid = false;
        snap.wallAtMs = System.currentTimeMillis();
        snap.rawFps = -1;
        snap.frames = 0;
        snap.windowMs = 0;
        // Display hold: stale evidence must not blank a presenting
        // game instantly (the code77 blank path). Hold the last
        // displayed FPS 5 s while re-probing; Auto ignores it.
        boolean hold = lastDisplayFps > 0
                && snap.atMs - lastDisplayAtMs <= HOLD_MS;
        snap.stale = !hold;
        snap.displayFps = hold ? lastDisplayFps : -1;
        snap.smoothedFps = snap.displayFps;
        LayerWindow w = new LayerWindow();
        w.name = currentLayer.isEmpty() ? lastMainName : currentLayer;
        w.fps = snap.displayFps;
        w.rawFps = -1;
        w.avgMs = -1;
        w.ghost = true;
        snap.main = w;
        lastSignal = signal;
        snap.diag = diagLine(snap, hold ? verdict + "-display-hold" : verdict);
        if (!probing) pushDiag(snap.diag);
        return snap;
    }

    /** Session accounting for every finished snapshot. */
    private Snapshot finish(Snapshot snap) {
        if ("latency".equals(snap.signal)) latencySamples++;
        else if (snap.signal.startsWith("timestats")) timestatsSamples++;
        if (snap.stale) staleSamples++;
        if (snap.main != null && snap.main.fps > 0 && !snap.ghost) {
            double fps = snap.main.fps;
            if (minFps < 0 || fps < minFps) minFps = fps;
            if (fps > maxFps) maxFps = fps;
            sumFps += fps; fpsSamples++;
            if (snap.rawFps > 0) {
                if (minRawFps < 0 || snap.rawFps < minRawFps) minRawFps = snap.rawFps;
                if (snap.rawFps > maxRawFps) maxRawFps = snap.rawFps;
                sumRawFps += snap.rawFps; rawSamples++;
            }
        }
        return snap;
    }

    private String diagLine(Snapshot snap, String verdict) {
        LayerWindow w = snap.main;
        long staleAge = lastAdvanceUptimeMs > 0
                ? Math.max(0, snap.atMs - lastAdvanceUptimeMs) : -1;
        String ts = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS",
                Locale.US).format(new Date(snap.wallAtMs > 0
                        ? snap.wallAtMs : System.currentTimeMillis()));
        return String.format(Locale.US,
                "%s FPSdiag signal=%s layer=%s fg=%s frames=%d spanMs=%.0f "
                        + "raw=%.1f fps=%.1f displayed=%.1f autoValid=%s "
                        + "late=%.1f%% target=%d refresh=%.0f verdict=%s "
                        + "consumers=%s staleAgeMs=%d reprobe=%s "
                        + "autoReprobe=%s#%d idle=%d "
                        + "tsTotal=%d tsDelta=%d tsSpanMs=%.0f "
                        + "barsAnimated=%s hudPresents2s=%d hudLayer=%s "
                        + "candAgeMs=%d tsAgeMs=%d "
                        + "trans=%s tsLayers=[%s] candidates=[%s]",
                ts, snap.signal,
                w == null ? "?" : w.name,
                foregroundPkg.isEmpty() ? "?" : foregroundPkg,
                snap.frames, snap.windowMs, snap.rawFps,
                w == null ? -1 : w.fps,
                snap.displayFps, snap.autoValid,
                w == null ? -1 : w.latePct,
                targetFps(), snap.refreshHz, verdict,
                consumerSummary(), staleAge, lastProbeReason,
                lastAutoReprobeReason, autoReprobeCount,
                w == null ? -1 : w.idleIntervals,
                snap.tsTotal, snap.tsDelta, snap.tsSpanMs,
                FpsHudService.barsAnimated(ctx), hudPresents2s,
                hudLayerName.isEmpty() ? "none" : hudLayerName,
                lastProbeAllMs > 0 ? snap.atMs - lastProbeAllMs : -1,
                lastTsLayersAtMs > 0
                        ? snap.atMs - lastTsLayersAtMs : -1,
                snap.transInfo,
                "none".equals(snap.tsLayersInfo)
                        ? lastTsLayersInfo : snap.tsLayersInfo,
                lastCandidateDiag);
    }

    /** Top probed candidates (full names, presents, score) plus
     *  top excluded layers with reasons, for every re-probe. */
    private String candidateDiag(Map<String, List<Long>> byLayer,
                                 List<Long> hudPresents) {
        long freshest = -1;
        for (List<Long> ps : byLayer.values())
            if (!ps.isEmpty())
                freshest = Math.max(freshest, ps.get(ps.size() - 1));
        if (hudPresents != null && !hudPresents.isEmpty())
            freshest = Math.max(freshest,
                    hudPresents.get(hudPresents.size() - 1));
        List<Map.Entry<String, List<Long>>> entries =
                new ArrayList<>(byLayer.entrySet());
        final long fr = freshest;
        entries.sort((a, b) -> Double.compare(
                layerScore(b.getKey(), b.getValue(), fr, foregroundPkg),
                layerScore(a.getKey(), a.getValue(), fr, foregroundPkg)));
        StringBuilder sb = new StringBuilder();
        // Code112 probe: ALL candidate layers, no top-5 cap.
        for (Map.Entry<String, List<Long>> e : entries)
            appendCandDiag(sb, e.getKey(), e.getValue(), fr, false);
        for (String cand : candidates) {
            if (!byLayer.containsKey(cand))
                appendCandDiag(sb, cand, null, fr, false);
        }
        if (!hudLayerName.isEmpty())
            appendCandDiag(sb, hudLayerName, hudPresents, fr, true);
        int ex = 0;
        for (String e : excludedLayers) {
            if (ex++ >= 5) break;
            if (sb.length() > 0) sb.append("; ");
            sb.append("excluded:").append(e);
        }
        return sb.length() == 0 ? "none" : sb.toString();
    }

    private void appendCandDiag(StringBuilder sb, String name,
                                List<Long> ps, long freshest,
                                boolean isHud) {
        if (sb.length() > 0) sb.append("; ");
        double est = -1;
        int recent = 0;
        if (ps != null && !ps.isEmpty()) {
            long newest = ps.get(ps.size() - 1);
            for (long p : ps)
                if (p > freshest - WINDOW_NS) recent++;
            if (ps.size() >= 2) {
                double span = (newest - ps.get(0)) / 1e9;
                if (span > 0) est = (ps.size() - 1) / span;
            }
        }
        String why = ps == null || ps.isEmpty() ? "no-presents"
                : freshest - ps.get(ps.size() - 1) > 1_000_000_000L
                        ? "stale>1s-behind-freshest"
                        : ps.size() < 4 ? "few-presents-display-only"
                        : "presenting";
        sb.append(name).append(" presents=")
          .append(ps == null ? 0 : ps.size())
          .append(" presents2s=").append(recent)
          .append(String.format(Locale.US, " fpsEst=%.1f", est))
          .append(" size=unknown")
          .append(" ").append(lastColumnInfo.getOrDefault(
                  name, "col=? valid=d?/a?/r? rows=?"))
          .append(" rank=").append(layerRank(name))
          .append(" verdict=").append(why)
          .append(String.format(Locale.US, " score=%.1f",
                  layerScore(name, ps, freshest, foregroundPkg)));
        if (isHud) sb.append(" hud=true");
    }

    /**
     * Code112 probe: per-layer TimeStats evidence from a dump.
     * Relevant layers only (foreground package, game surfaces,
     * our HUD), sorted by frames. Logs total, delta vs previous
     * dump, and both fps estimates with the clear window, so
     * cleared-vs-cumulative counter semantics stay readable.
     * Diagnostics only; never feeds display or Auto.
     */
    private void updateTsLayersDiag(String dumpText, long atMs) {
        Map<String, LayerTs> layers = parseLayerTimeStats(dumpText);
        long windowMs = lastTsClearMs > 0 ? atMs - lastTsClearMs : -1;
        lastTsClearMs = atMs;
        lastTsLayersAtMs = atMs;
        if (layers.isEmpty()) {
            lastTsLayersInfo = "none windowMs=" + windowMs;
            return;
        }
        List<LayerTs> rel = new ArrayList<>();
        for (LayerTs rec : layers.values()) {
            String low = rec.name.toLowerCase(Locale.US);
            boolean relevant = low.contains("surfaceview")
                    || low.contains("blast")
                    || low.contains("coldtune fps hud")
                    || (!foregroundPkg.isEmpty()
                            && (rec.name.contains(foregroundPkg)
                                    || rec.pkg.equals(foregroundPkg)));
            if (relevant) rel.add(rec);
        }
        rel.sort((a, b) -> Long.compare(b.totalFrames, a.totalFrames));
        StringBuilder sb = new StringBuilder();
        sb.append("windowMs=").append(windowMs);
        int n = 0;
        for (LayerTs rec : rel) {
            if (n++ >= 12) break;
            String key = baseName(rec.name);
            Long prev = probeTsPrev.get(key);
            long delta = prev == null ? -1 : rec.totalFrames - prev;
            double fpsTotal = windowMs > 0
                    ? rec.totalFrames / (windowMs / 1000.0) : -1;
            double fpsDelta = windowMs > 0 && delta >= 0
                    ? delta / (windowMs / 1000.0) : -1;
            sb.append("; ").append(rec.name)
              .append(" pkg=").append(rec.pkg.isEmpty() ? "?" : rec.pkg)
              .append(" total=").append(rec.totalFrames)
              .append(" delta=").append(delta)
              .append(String.format(Locale.US,
                      " fpsTotal=%.1f fpsDelta=%.1f",
                      fpsTotal, fpsDelta));
        }
        for (LayerTs rec : layers.values())
            probeTsPrev.put(baseName(rec.name), rec.totalFrames);
        lastTsLayersInfo = sb.toString();
    }

    private void pushDiag(String line) {
        synchronized (diagLog) {
            diagLog.addLast(line);
            while (diagLog.size() > 200) diagLog.removeFirst();
        }
    }

    // ---------------- layer candidates ----------------

    private boolean refreshCandidates() {
        String err = runScript("list");
        if (err != null) { log("layer list failed: " + err); return false; }
        String text = readFile(listFile());
        if (text == null || text.isEmpty()) return false;
        List<String> pkgMatches = new ArrayList<>();
        List<String> surfaceFallback = new ArrayList<>();
        List<String> otherFallback = new ArrayList<>();
        List<String> excluded = new ArrayList<>();
        String hudLayer = "";
        int hudScore = -1;
        for (String rawLine : text.split("\n")) {
            String name = rawLine.trim();
            if (name.isEmpty()) continue;
            String low = name.toLowerCase(Locale.US);
            String reason = null;
            if (isSystemLayer(name)) reason = "system-or-coldtune";
            else if (low.contains("background for")) reason = "background";
            else if (low.contains("splash")) reason = "splash";
            else if (low.contains("activityrecordinputsink")
                    || low.contains("inputconsumer")
                    || low.contains("input sink")
                    || low.contains("inputsink")) reason = "input-sink";
            else if (low.contains("windowtoken")) reason = "window-token";
            else if (low.contains("snapshot")) reason = "snapshot";
            else if (low.contains("touch") || low.contains("pointer")
                    || low.contains("cursor")) reason = "touch-pointer";
            if (reason != null) {
                // Code112: HUD layer is the titled overlay window,
                // never MainActivity/ActivityRecordInputSink
                // (code111 log picked the input sink, presents=0).
                int hs = hudLayerScore(low);
                if (hs > hudScore) { hudScore = hs; hudLayer = name; }
                if (excluded.size() < 20)
                    excluded.add(name + " reason=" + reason);
                continue;
            }
            int hs2 = hudLayerScore(low);
            if (hs2 > hudScore) { hudScore = hs2; hudLayer = name; }
            if (!foregroundPkg.isEmpty() && name.contains(foregroundPkg)) {
                pkgMatches.add(name);
            } else if (low.contains("surfaceview") || low.contains("blast")) {
                // Unknown presenting surface: a game launched via
                // DroidDeck/Winlator may draw under another package
                // while foreground stays the launcher. Always probe
                // these, even when package layers exist.
                surfaceFallback.add(name);
            } else {
                otherFallback.add(name);
            }
        }
        excludedLayers = excluded;
        hudLayerName = hudLayer;
        List<String> chosen = new ArrayList<>(pkgMatches);
        chosen.addAll(surfaceFallback);
        if (chosen.isEmpty()) chosen.addAll(otherFallback);
        chosen.sort((a, b) -> {
            int r = Integer.compare(layerRank(a), layerRank(b));
            if (r != 0) return r;
            boolean ap = !foregroundPkg.isEmpty() && a.contains(foregroundPkg);
            boolean bp = !foregroundPkg.isEmpty() && b.contains(foregroundPkg);
            return Boolean.compare(bp, ap);
        });
        if (chosen.size() > 12) chosen = new ArrayList<>(chosen.subList(0, 12));
        candidates = chosen;
        if (!candidates.isEmpty())
            log("FPS candidates for " + foregroundPkg + ": " + candidates);
        return !candidates.isEmpty();
    }

    /** HUD overlay layer score; -1 = never the HUD. */
    static int hudLayerScore(String low) {
        if (low == null || !low.contains("coldtune")) return -1;
        if (low.contains("activityrecordinputsink")
                || low.contains("inputsink")
                || low.contains("inputconsumer")
                || low.contains("mainactivity")
                || low.contains("quickpanel")
                || low.contains("background for")
                || low.contains("splash")
                || low.contains("snapshot")
                || low.contains("windowtoken")) return -1;
        if (low.contains("coldtune fps hud")) return 100;
        if (low.contains("fpshud")) return 90;
        if (low.contains("hud")) return 80;
        // Bare package overlay layer, e.g. "a1b2c3 dev.kenjiro.coldtune"
        if (!low.contains("activity") && !low.contains("service"))
            return 50;
        return -1;
    }

    private static int layerRank(String name) {
        String n = name.toLowerCase(Locale.US);
        boolean sv = n.contains("surfaceview");
        boolean blast = n.contains("blast");
        if (sv && blast) return 0;
        if (sv) return 1;
        if (blast) return 2;
        return 3;
    }

    /**
     * Pick by probing: among candidates whose newest present is
     * recent (within 500 ms of the freshest), prefer the game
     * surface class (SurfaceView/BLAST) over activity/UI layers.
     * A UI layer presenting at 37 must not hide a game surface
     * presenting at 20.
     */
    String pickLayer(Map<String, List<Long>> byLayer) {
        long freshest = -1;
        for (List<Long> ps : byLayer.values()) {
            if (!ps.isEmpty())
                freshest = Math.max(freshest, ps.get(ps.size() - 1));
        }
        if (freshest < 0) return null;
        String best = null;
        double bestScore = -1;
        for (Map.Entry<String, List<Long>> e : byLayer.entrySet()) {
            double score = layerScore(e.getKey(), e.getValue(), freshest, foregroundPkg);
            if (score > bestScore) { bestScore = score; best = e.getKey(); }
        }
        if (best == null) return null;
        // Hysteresis: keep the locked layer while it still presents
        // steadily; switch only to a clearly better surface (game
        // surface class, or far more recent presents). This stops
        // flapping between equal layers on every periodic probe,
        // while still escaping a touch-only UI layer that went
        // quiet: its score collapses as its presents age out.
        List<Long> cur = byLayer.get(currentLayer);
        if (cur != null && !best.equals(currentLayer)) {
            boolean curFresh = !cur.isEmpty()
                    && freshest - cur.get(cur.size() - 1) <= 500_000_000L;
            double curScore = layerScore(currentLayer, cur, freshest,
                    foregroundPkg);
            if (curFresh && curScore >= bestScore * 0.8) {
                return currentLayer;
            }
        }
        return best;
    }

    /** Surface-class tier: game surface of the foreground
     *  package first, any game surface next, UI/activity last.
     *  Present COUNT must never dominate: a UI layer presenting
     *  at 120 is not the game running at 30 (code104). */
    static int layerTier(String name, String fgPkg) {
        int tier = (3 - layerRank(name)) * 10;
        if (fgPkg != null && !fgPkg.isEmpty() && name.contains(fgPkg))
            tier += 5;
        return tier;
    }

    /**
     * Candidate score (code98, restored code110): present
     * count in the window dominates, recency next, surface
     * rank/foreground package as small tiebreaks. A layer
     * whose newest present is >1 s behind freshest scores 0.
     */
    static double layerScore(String name, List<Long> presentsNs,
                             long freshestNs, String fgPkg) {
        if (presentsNs == null || presentsNs.isEmpty()) return 0;
        long newest = presentsNs.get(presentsNs.size() - 1);
        if (freshestNs - newest > 1_000_000_000L) return 0;
        int recent = 0;
        for (long p : presentsNs)
            if (p > freshestNs - WINDOW_NS) recent++;
        double recency = 1.0 - Math.min(1.0,
                (freshestNs - newest) / 1_000_000_000.0);
        // Code110 revert (code98): present count dominates --
        // fastest presenting layer wins; rank/fg only tiebreak.
        double rankBonus = (3 - layerRank(name)) * 2.0
                + (fgPkg != null && !fgPkg.isEmpty()
                        && name.contains(fgPkg) ? 1.0 : 0.0);
        return recent * 10.0 + recency * 5.0 + rankBonus;
    }

    static boolean isSystemLayer(String name) {
        String n = name.toLowerCase(Locale.US);
        return n.contains("systemui") || n.contains("statusbar")
                || n.contains("navigationbar") || n.contains("inputmethod")
                || n.contains("screendecor")
                || n.contains("dev.kenjiro.coldtune")
                || n.contains("coldtune") || n.contains("fpshud")
                || n.contains("quickpanel")
                || n.contains("gameassistant")
                || n.contains("com.odin.game")
                || n.contains("notification") || n.contains("wallpaper");
    }

    static String baseName(String name) {
        return name == null ? "" : name.replaceAll("#\\d+", "#")
                .replaceAll("@\\d+", "@");
    }

    // ---------------- FPS math (own implementation) ----------------

    /** Late threshold: target period + half a vsync, in ms. */
    static double lateThresholdMs(int target, double refreshHz) {
        double period = 1000.0 / Math.max(1, target);
        double halfVsync = refreshHz > 0 ? 500.0 / refreshHz : 0;
        return period + halfVsync;
    }

    /**
     * FPS from present timestamps (ns, ascending) in the window.
     * FPS = (frames-1)/(last-first) over ALL intervals, idle
     * >=100 ms gaps included (code104): deleting long intervals
     * from the average inflated hitchy gameplay (bursts at 60
     * separated by pauses read as a clean 60). Idle gaps still
     * mark the window ghost for Auto when they dominate, and
     * count as late, but they no longer raise the displayed
     * number. Raw FPS is clamped to refresh, never rejected.
     */
    static Calc computeFromPresents(List<Long> presentsNs, int target,
                                    double refreshHz) {
        Calc c = new Calc();
        if (presentsNs == null || presentsNs.size() < 2) return c;
        c.frames = presentsNs.size();
        c.spanMs = (presentsNs.get(presentsNs.size() - 1)
                - presentsNs.get(0)) / 1_000_000.0;
        double lateMs = lateThresholdMs(target, refreshHz);
        List<Double> active = new ArrayList<>();
        double activeSpanMs = 0;
        for (int i = 1; i < presentsNs.size(); i++) {
            double ms = (presentsNs.get(i) - presentsNs.get(i - 1)) / 1_000_000.0;
            if (ms <= 0) continue;
            if (ms >= IDLE_MS) { c.idleIntervals++; continue; }
            active.add(ms);
            activeSpanMs += ms;
            if (ms > lateMs) c.lateIntervals++;
        }
        c.activeIntervals = active.size();
        if (c.spanMs > 0 && presentsNs.size() >= 2) {
            // Even a very slow presenting layer displays its real
            // low rate (ghost for Auto); dash is for no presents.
            double slow = (presentsNs.size() - 1) / (c.spanMs / 1000.0);
            c.displayFps = refreshHz > 0 ? Math.min(refreshHz, slow) : slow;
            c.rawFps = slow;
            c.avgMs = c.spanMs / Math.max(1, presentsNs.size() - 1);
        }
        if (c.activeIntervals < 3 || activeSpanMs <= 0) return c;
        // Code110 revert (code98): idle >=100 ms gaps excluded
        // from the average (inflates hitchy gameplay; that is
        // the accepted trade-off for a number that shows).
        c.avgMs = activeSpanMs / c.activeIntervals;
        c.rawFps = 1000.0 / c.avgMs;
        c.displayFps = refreshHz > 0
                ? Math.min(refreshHz, c.rawFps) : c.rawFps;
        if (c.activeIntervals < 4) return c; // display-only burst
        if (c.idleIntervals >= 2 && !steadyDespiteGaps(
                c.activeIntervals, activeSpanMs, c.idleIntervals)) {
            // Idle gaps dominate: ghost for Auto, but displayFps
            // above keeps the HUD showing presenting frames.
            return c;
        }
        c.fps = c.displayFps;
        // Idle gaps count as late so Auto never downshifts on a
        // hitchy window it would otherwise read as clean.
        c.latePct = 100.0 * (c.lateIntervals + c.idleIntervals)
                / Math.max(1, c.activeIntervals + c.idleIntervals);
        java.util.Collections.sort(active);
        c.p50 = percentile(active, 0.50);
        c.p90 = percentile(active, 0.90);
        c.p99 = percentile(active, 0.99);
        c.ghost = false;
        return c;
    }

    /** Steady gameplay despite >=100 ms gaps: enough active frames
     *  covering most of the window. Pure; simulated in tests. */
    static boolean steadyDespiteGaps(int activeIntervals,
                                     double activeSpanMs,
                                     int idleIntervals) {
        return activeIntervals >= 15 && activeSpanMs >= 900.0
                && idleIntervals <= Math.max(2, activeIntervals / 8);
    }

    private static double percentile(List<Double> sorted, double q) {
        if (sorted.isEmpty()) return -1;
        int idx = (int) Math.ceil(q * sorted.size()) - 1;
        return sorted.get(Math.max(0, Math.min(sorted.size() - 1, idx)));
    }

    /**
     * Parse `dumpsys SurfaceFlinger --latency` sections written by
     * our script: "===LAYER <name>" then refresh period line, then
     * rows of three ns timestamps (desired, actual present, ready).
     * Column 2 is the real present time; 0 / Long.MAX_VALUE are
     * pending frames and are dropped. Returns only layers with at
     * least one valid present.
     */
    /** Per-layer column evidence from the last parse, for diag. */
    static class LatencyParse {
        Map<String, List<Long>> byLayer = new java.util.LinkedHashMap<>();
        Map<String, String> columnInfo = new java.util.HashMap<>();
    }

    static Map<String, List<Long>> parseLatency(String text) {
        return parseLatencyFull(text).byLayer;
    }

    /**
     * Column choice per layer (code106): actual-present (col 2)
     * is preferred, but some container BLAST layers (DroidDeck
     * SessionActivity) leave it pending on almost every row --
     * 1-3 valid of ~128 -- while desired-present (col 1) is
     * dense. Using only col 2 there reads a presenting game as
     * dead. Pick the densest valid column per layer; actual
     * wins ties and wins whenever it holds at least half the
     * densest column, so normal layers are unchanged.
     */
    static LatencyParse parseLatencyFull(String text) {
        LatencyParse out = new LatencyParse();
        if (text == null || text.isEmpty()) return out;
        String layer = null;
        List<TreeSet<Long>> cols = newCols();
        int rows = 0;
        for (String rawLine : text.split("\n")) {
            String line = rawLine.trim();
            if (line.startsWith("===LAYER ")) {
                finishLayer(out, layer, cols, rows);
                layer = line.substring("===LAYER ".length()).trim();
                cols = newCols();
                rows = 0;
                continue;
            }
            if (layer == null || line.isEmpty()) continue;
            String[] parts = line.split("\\s+");
            try {
                if (parts.length == 1) {
                    Long.parseLong(parts[0]); // refresh period line
                    continue;
                }
                if (parts.length < 2) continue;
                rows++;
                for (int i = 0; i < Math.min(3, parts.length); i++) {
                    long v = Long.parseLong(parts[i]);
                    if (v > 0 && v != Long.MAX_VALUE) cols.get(i).add(v);
                }
            } catch (NumberFormatException ignored) {
                // Non-numeric noise in the dump; skip the line.
            }
        }
        finishLayer(out, layer, cols, rows);
        return out;
    }

    private static List<TreeSet<Long>> newCols() {
        List<TreeSet<Long>> cols = new ArrayList<>();
        for (int i = 0; i < 3; i++) cols.add(new TreeSet<>());
        return cols;
    }

    private static void finishLayer(LatencyParse out, String layer,
                                    List<TreeSet<Long>> cols, int rows) {
        if (layer == null) return;
        int[] n = {cols.get(0).size(), cols.get(1).size(), cols.get(2).size()};
        int densest = Math.max(n[0], Math.max(n[1], n[2]));
        int pick = 1;
        if (n[1] * 2 < densest) pick = n[0] >= n[2] ? 0 : 2;
        String[] names = {"desired", "actual", "ready"};
        out.columnInfo.put(layer, "col=" + names[pick]
                + " valid=d" + n[0] + "/a" + n[1] + "/r" + n[2]
                + " rows=" + rows);
        if (!cols.get(pick).isEmpty())
            out.byLayer.put(layer, new ArrayList<>(cols.get(pick)));
    }

    private static final Pattern HIST_PAIR = Pattern.compile("(\\d+)ms=(\\d+)");

    /**
     * Fallback: global TimeStats presentToPresent histogram from a
     * dump+clear window. Diagnostic only (code104): whole-screen,
     * never displayed as game FPS and always ghost for Auto.
     * Bins >= 100 ms count at face value instead of being
     * deleted, and active bins snap UP to a vsync multiple (bin
     * labels are floors; snapping to nearest could snap down and
     * inflate). FPS = 1000 / weighted mean, clamped to refresh.
     */
    static Calc computeFromGlobalHistogram(String text, int target,
                                           double refreshHz) {
        Calc c = new Calc();
        if (text == null || text.isEmpty()) return c;
        String global = text;
        int layerIdx = text.indexOf("layerName = ");
        if (layerIdx >= 0) global = text.substring(0, layerIdx);
        TreeMap<Integer, Long> hist = parseGlobalHistogram(global);
        if (hist.isEmpty()) return c;
        double vsyncMs = refreshHz > 0 ? 1000.0 / refreshHz : 8.333;
        double lateMs = lateThresholdMs(target, refreshHz);
        long activeFrames = 0, idleFrames = 0, lateFrames = 0;
        double weightedMs = 0;
        List<Double> expanded = new ArrayList<>();
        for (Map.Entry<Integer, Long> e : hist.entrySet()) {
            int bin = e.getKey();
            long count = e.getValue();
            if (count <= 0) continue;
            if (bin >= IDLE_MS) {
                idleFrames += count; // code98: idle bins excluded
                continue;
            }
            double snapped = Math.max(vsyncMs,
                    Math.round(bin / vsyncMs) * vsyncMs);
            activeFrames += count;
            weightedMs += snapped * count;
            if (snapped > lateMs) lateFrames += count;
            if (expanded.size() < 400) {
                for (long i = 0; i < Math.min(count, 400); i++)
                    expanded.add(snapped);
            }
        }
        c.frames = activeFrames + idleFrames;
        c.activeIntervals = (int) Math.min(Integer.MAX_VALUE, activeFrames);
        c.idleIntervals = (int) Math.min(Integer.MAX_VALUE, idleFrames);
        c.lateIntervals = (int) Math.min(Integer.MAX_VALUE, lateFrames);
        if (activeFrames < 3 || weightedMs <= 0) return c;
        c.avgMs = weightedMs / Math.max(1, activeFrames);
        c.spanMs = weightedMs;
        c.rawFps = 1000.0 / c.avgMs;
        c.displayFps = refreshHz > 0
                ? Math.min(refreshHz, c.rawFps) : c.rawFps;
        if (activeFrames < 5) return c; // display-only burst
        if (idleFrames >= 2 && !steadyDespiteGaps(
                (int) Math.min(Integer.MAX_VALUE, activeFrames),
                weightedMs,
                (int) Math.min(Integer.MAX_VALUE, idleFrames))) {
            return c; // ghost for Auto; displayFps keeps HUD alive
        }
        c.fps = c.displayFps;
        c.latePct = 100.0 * (lateFrames + idleFrames)
                / Math.max(1, activeFrames + idleFrames);
        java.util.Collections.sort(expanded);
        c.p50 = percentile(expanded, 0.50);
        c.p90 = percentile(expanded, 0.90);
        c.p99 = percentile(expanded, 0.99);
        // c.ghost stays true: global is display fallback only,
        // never Auto evidence (code78/98, restored code110).
        return c;
    }

    /** Only the first global presentToPresent histogram, exactly once. */
    private static TreeMap<Integer, Long> parseGlobalHistogram(String block) {
        TreeMap<Integer, Long> hist = new TreeMap<>();
        boolean inHist = false;
        boolean done = false;
        for (String rawLine : block.split("\n")) {
            String t = rawLine.trim();
            String low = t.toLowerCase(Locale.US).replace(" ", "");
            if (low.contains("histogramisasbelow")) {
                boolean presentToPresent = low.contains("presenttopresent")
                        || low.contains("present2present");
                inHist = presentToPresent && !done;
                if (inHist) done = true;
                continue;
            }
            if (inHist) {
                Matcher m = HIST_PAIR.matcher(t);
                boolean any = false;
                while (m.find()) {
                    any = true;
                    int ms = Integer.parseInt(m.group(1));
                    long count = Long.parseLong(m.group(2));
                    hist.put(ms, hist.getOrDefault(ms, 0L) + count);
                }
                if (!any && !t.isEmpty()) inHist = false;
            }
        }
        return hist;
    }

    // ---------------- shared instance / reporting ----------------

    private static FpsMeter shared;
    private static int refs;
    /** Guards shared/refs/consumers only, held for microseconds.
     *  Never held while start()/stop() run (code87 ANR fix). */
    private static final Object REF_LOCK = new Object();
    private static final java.util.TreeMap<String, Integer> consumers =
            new java.util.TreeMap<>();
    public static FpsMeter acquire(Context c) {
        return acquire(c, "unknown");
    }
    /** Named consumer (panel/hud/auto): one central sampler is
     *  shared; sampling runs while any consumer holds a reference,
     *  so HUD-only keeps the same 1 Hz cadence as the panel. */
    public static FpsMeter acquire(Context c, String who) {
        FpsMeter m;
        synchronized (REF_LOCK) {
            if (shared == null) shared = new FpsMeter(c);
            refs++;
            consumers.put(who, consumers.getOrDefault(who, 0) + 1);
            m = shared;
        }
        if ("hud".equals(who)) m.requestAutoReprobe("hud-start");
        if (!m.measuring) m.start();
        return m;
    }
    /** HUD/panel heartbeat: if the sampler thread died or a
     *  refcount race stopped measuring while a consumer is still
     *  on screen, restart sampling instead of sitting on "--"
     *  until something else (panel open, touch) revives it. */
    public static void ensureSampling(String who) {
        FpsMeter m;
        String cons;
        synchronized (REF_LOCK) {
            if (shared == null || !consumers.containsKey(who)) return;
            m = shared;
            cons = consumers.toString();
        }
        if (!m.measuring) {
            m.log("sampler restarted by " + who
                    + " (was stopped with consumers " + cons + ")");
            m.start();
        } else if (m.samplerThread == null || !m.samplerThread.isAlive()) {
            m.log("sampler thread restarted by " + who);
            m.startSampler();
        }
    }
    static String consumerSummary() {
        synchronized (REF_LOCK) {
            return consumers.isEmpty() ? "none" : consumers.toString();
        }
    }
    /** Shed meter state under memory pressure (90% RAM survival):
     *  diagnostics/log/candidates/presents go; session counters
     *  stay so Copy report keeps its summary. Safe while measuring
     *  (sampler rebuilds candidates/presents next window) and
     *  never touches an open panel. */
    public static void trimMemory() {
        FpsMeter m;
        synchronized (REF_LOCK) { m = shared; }
        if (m == null) return;
        // Keep last-200 diag history; it is the evidence trail.
        synchronized (m.log) {
            if (m.log.length() > 4096) {
                m.log.delete(0, m.log.length() - 4096);
            }
        }
        // Sampler-owned state is shed by the sampler itself.
        m.trimRequested = true;
    }

    public static void release() { release("unknown"); }
    public static void release(String who) {
        FpsMeter toStop = null;
        synchronized (REF_LOCK) {
            if (refs > 0) refs--;
            Integer n = consumers.get(who);
            if (n != null) {
                if (n <= 1) consumers.remove(who);
                else consumers.put(who, n - 1);
            }
            if (refs == 0) toStop = shared;
        }
        if (toStop != null) toStop.stop();
    }
    public static String sessionSummary() {
        FpsMeter shared;
        synchronized (REF_LOCK) { shared = FpsMeter.shared; }
        if (shared == null || shared.samples == 0) return "";
        double rawAvg = shared.rawSamples > 0
                ? shared.sumRawFps / shared.rawSamples : -1;
        double avg = shared.fpsSamples > 0
                ? shared.sumFps / shared.fpsSamples : -1;
        return String.format(Locale.US,
            "FPS session (meter v2): avg %.1f · min %.1f · max %.1f | "
            + "raw avg %.1f · min %.1f · max %.1f (%d samples, %d ghost, "
            + "%d stale, %d layer switches) · signal latency=%d "
            + "timestats-layer=%d last=%s · layer %s",
            avg, shared.minFps, shared.maxFps,
            rawAvg, shared.minRawFps, shared.maxRawFps,
            shared.samples, shared.ghostSamples, shared.staleSamples,
            shared.layerSwitches, shared.latencySamples,
            shared.timestatsSamples, shared.lastSignal,
            shared.lastMainName);
    }
    public static String diagSummary() {
        FpsMeter m;
        synchronized (REF_LOCK) { m = shared; }
        if (m == null) return "";
        synchronized (m.diagLog) {
            if (m.diagLog.isEmpty()) return "";
            StringBuilder sb = new StringBuilder("FPS diagnostics (last "
                    + m.diagLog.size() + "):\n");
            for (String l : m.diagLog) sb.append(l).append('\n');
            return sb.toString();
        }
    }
    public static boolean hudEnabled(Context c) {
        return c.getSharedPreferences("coldtune_prefs", Context.MODE_PRIVATE)
                .getBoolean("fpsHud", false);
    }
    public static void setHudEnabled(Context c, boolean on) {
        c.getSharedPreferences("coldtune_prefs", Context.MODE_PRIVATE).edit()
                .putBoolean("fpsHud", on).apply();
    }

    public String buildReport(float displayHz) {
        StringBuilder sb = new StringBuilder();
        sb.append("ColdTune FPS meter v2 report\n");
        sb.append("Date: ").append(new SimpleDateFormat(
                "yyyy-MM-dd HH:mm:ss", Locale.US).format(new Date())).append('\n');
        sb.append("Device: ").append(Build.MANUFACTURER).append(' ')
          .append(Build.MODEL).append(" (").append(Build.DEVICE)
          .append("), Android ").append(Build.VERSION.RELEASE)
          .append(" SDK ").append(Build.VERSION.SDK_INT).append('\n');
        sb.append(String.format(Locale.US, "Panel refresh: %.1f Hz\n\n", displayHz));
        long durSec = sessionStartMs > 0
                ? (SystemClock.uptimeMillis() - sessionStartMs) / 1000 : 0;
        sb.append("Session: ").append(durSec).append(" s · samples ")
          .append(samples).append(" · measuring ").append(measuring)
          .append("\n").append(sessionSummary()).append("\n\n");
        sb.append("Signal: --latency present timestamps, fastest "
                + "presenting layer (rolling 2 s, idle gaps excluded, "
                + "clamp to refresh), else global TimeStats histogram "
                + "display fallback (ghost for Auto). Code110 revert "
                + "to code98 display behavior.\n\n");
        sb.append("== FPS diagnostics (last windows)\n");
        for (String l : diagLog) sb.append(l).append('\n');
        sb.append("\n== Log\n");
        synchronized (log) { sb.append(log); }
        return sb.toString();
    }

    /** Short layer name for HUD/report. */
    public static String shortName(String name) {
        if (name == null || name.isEmpty()) return "?";
        String n = name;
        int slash = n.indexOf('/');
        if (slash > 0) {
            int open = n.lastIndexOf('[', slash);
            if (open >= 0) n = n.substring(open + 1, slash);
        }
        n = n.replaceAll("#\\d+$", "").replaceAll("@\\d+.*$", "");
        if (n.length() > 28) n = n.substring(0, 28);
        return n;
    }

    // ---------------- PServer ----------------

    private File extDir() { return ctx.getExternalFilesDir(null); }
    private File scriptFile() { return new File(extDir(), "fps-meter.sh"); }
    private File dumpFile() { return new File(extDir(), "fps-dump.txt"); }
    private File listFile() { return new File(extDir(), "fps-layers.txt"); }
    private File latencyFile() { return new File(extDir(), "fps-latency.txt"); }
    private File candidatesFile() { return new File(extDir(), "fps-candidates.txt"); }
    private File doneFile() { return new File(extDir(), "fps-done.txt"); }

    private boolean writeCandidates(List<String> layers) {
        try {
            StringBuilder sb = new StringBuilder();
            for (String layer : layers) sb.append(layer).append('\n');
            try (FileOutputStream o = new FileOutputStream(candidatesFile())) {
                o.write(sb.toString().getBytes(StandardCharsets.UTF_8));
            }
            return true;
        } catch (Exception e) {
            log("candidates write failed: " + e.getMessage());
            return false;
        }
    }

    /**
     * Run one script action via PServer and wait for its done
     * marker (action + nonce, so a stale marker cannot pass).
     * Output goes to files: dumps are too large for the shell
     * channel. Returns null on success, error text otherwise.
     */
    private String runScript(String action) {
        try {
            if (extDir() == null) return "no external dir";
            writeScript();
            File done = doneFile();
            if (done.exists()) done.delete();
            int n = ++nonce;
            String cmd = "sh " + scriptFile().getAbsolutePath()
                    + " " + action + " " + n;
            if (cmd.getBytes(StandardCharsets.UTF_8).length > 255)
                return "command too long for PServer";
            if (!pserverTransact(cmd)) return "PServer did not accept command";
            long deadline = SystemClock.uptimeMillis() + 3000;
            while (SystemClock.uptimeMillis() < deadline) {
                if (done.exists()) {
                    String d = readFile(done);
                    if (d != null && d.contains(action + " " + n)) return null;
                }
                Thread.sleep(40);
            }
            return "no response in 3 s (action " + action + ")";
        } catch (Exception e) {
            return e.getClass().getSimpleName() + ": " + e.getMessage();
        }
    }

    private void writeScript() throws Exception {
        String dump = dumpFile().getAbsolutePath();
        String list = listFile().getAbsolutePath();
        String lat = latencyFile().getAbsolutePath();
        String cand = candidatesFile().getAbsolutePath();
        String done = doneFile().getAbsolutePath();
        String body = "#!/system/bin/sh\n"
                + "case \"$1\" in\n"
                + "list) dumpsys SurfaceFlinger --list > \"" + list + ".tmp\" 2>/dev/null; "
                + "mv \"" + list + ".tmp\" \"" + list + "\" ;;\n"
                + "latency) : > \"" + lat + ".tmp\"; "
                + "while IFS= read -r layer; do "
                + "[ -n \"$layer\" ] || continue; "
                + "echo \"===LAYER $layer\" >> \"" + lat + ".tmp\"; "
                + "dumpsys SurfaceFlinger --latency \"$layer\" >> \""
                + lat + ".tmp\" 2>/dev/null; "
                + "done < \"" + cand + "\"; "
                + "mv \"" + lat + ".tmp\" \"" + lat + "\" ;;\n"
                + "tsenable) dumpsys SurfaceFlinger --timestats -enable -clear "
                + ">/dev/null 2>&1 ;;\n"
                + "tsdump) dumpsys SurfaceFlinger --timestats -dump -clear > \""
                + dump + ".tmp\" 2>/dev/null; "
                + "mv \"" + dump + ".tmp\" \"" + dump + "\" ;;\n"
                + "tsdisable) dumpsys SurfaceFlinger --timestats -disable "
                + ">/dev/null 2>&1 ;;\n"
                + "esac\n"
                + "echo \"$1 $2 ok\" > \"" + done + "\"\n";
        try (FileOutputStream o = new FileOutputStream(scriptFile())) {
            o.write(body.getBytes(StandardCharsets.UTF_8));
        }
    }

    private boolean pserverTransact(String command) {
        try {
            Class<?> sm = Class.forName("android.os.ServiceManager");
            Method check = sm.getMethod("checkService", String.class);
            IBinder binder = (IBinder) check.invoke(null, "PServerBinder");
            if (binder == null || !binder.isBinderAlive()) return false;
            Parcel data = Parcel.obtain();
            Parcel reply = Parcel.obtain();
            try {
                data.writeInt(2);
                data.writeString(command);
                data.writeString("0");
                return binder.transact(0, data, reply, 0);
            } finally {
                data.recycle();
                reply.recycle();
            }
        } catch (Exception e) { return false; }
    }

    private static String readFile(File f) {
        try (BufferedReader br = new BufferedReader(new InputStreamReader(
                new FileInputStream(f), StandardCharsets.UTF_8))) {
            StringBuilder s = new StringBuilder();
            String l;
            while ((l = br.readLine()) != null) s.append(l).append('\n');
            return s.toString();
        } catch (Exception e) { return null; }
    }
}
