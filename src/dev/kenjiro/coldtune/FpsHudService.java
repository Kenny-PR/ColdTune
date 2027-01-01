package dev.kenjiro.coldtune;

import android.animation.LayoutTransition;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.provider.Settings;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.ViewConfiguration;
import android.view.View;
import android.view.WindowManager;
import android.view.animation.DecelerateInterpolator;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.FileWriter;
import java.util.Locale;

/**
 * Numbers-only HUD (Kenjiro, 2026-12-31, code113): FPS left,
 * stacked GPU % (orange) + CPU % (cyan) numbers, temp right,
 * in a small corner pill. No bars, no animator; text updates
 * on the 500 ms tick only. For 3
 * seconds after
 * HUD enable, panel-close return, a mode change, an Auto step
 * change, or a fan change it expands inline in the same pill
 * adding RAM/Auto inline, then shrinks back.
 * This mini HUD replaces the old HUD entirely; no arc card. No mode name, no MHz.
 * Movable (Kenjiro 2026-12-31): drag the pill anywhere; only
 * touches starting on the pill are consumed, outside passes to
 * the game. Position persists across revival/reboot/update.
 *
 * Measurements are honest or "--": FPS from the one central
 * FpsMeter (same displayed value as the panel), CPU % from
 * /proc/stat total/idle deltas, GPU % from the Portal KGSL
 * gpu_busy_percentage node, direct first then privileged PServer
 * read of the same nodes (direct proved unreadable, code100
 * screenshot), gpubusy busy/total deltas as fallback candidate, RAM from RamClear, temp from Thermal.
 * All reads run on the existing 500 ms HUD loop thread; no new
 * timers and no main-thread file I/O. No smoothing: each value
 * is the raw delta over the last loop interval, clamped 0-100.
 */
public class FpsHudService extends Service {
    private WindowManager wm;
    private LinearLayout hud;
    private TextView fpsView;
    private TextView gpuPctView;
    private TextView cpuPctView;
    private TextView tempView;
    private TextView extraView;
    private FpsMeter meter;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private volatile boolean running;
    private Thread thread;
    private int appliedAccent = 0;
    private boolean hudAdded;
    private boolean expandedShown;
    private WindowManager.LayoutParams hudLp;
    private int anchorX = -1, anchorY = -1; // px, saved position
    private boolean dragging;
    private float downRawX, downRawY;
    private int downLpX, downLpY;
    private long expandUntilMs;
    private final Runnable addHudWhenPanelClosed = this::addHudWindow;

    private static volatile FpsHudService instance;
    private static volatile long lastEnsureStartMs;
    private static volatile boolean mainForeground;

    // ---- HUD diagnostics for Save log (static: survives service) ----
    private static volatile String hudDiag =
            "enabled=unknown source=never-sampled";
    /** Code113 numbers only: no bars exist. Kept so probe
     *  FPSdiag lines keep the barsAnimated field (always false). */
    static boolean barsAnimated(Context ctx) {
        return false;
    }

    static String hudSummary(Context ctx) {
        SharedPreferences sp = ctx.getSharedPreferences(
                "coldtune_prefs", Context.MODE_PRIVATE);
        return "enabled=" + FpsMeter.hudEnabled(ctx)
                + " barsAnimated=" + barsAnimated(ctx)
                + " posDp=" + sp.getInt("hudXdp", -1)
                + "," + sp.getInt("hudYdp", -1) + " " + hudDiag;
    }

    /** Reset to default top-left; live HUD moves at once. */
    static void resetPosition(Context ctx) {
        ctx.getSharedPreferences("coldtune_prefs", Context.MODE_PRIVATE)
                .edit().remove("hudXdp").remove("hudYdp").commit();
        FpsHudService live = instance;
        if (live != null) live.handler.post(() -> {
            live.anchorX = -1; live.anchorY = -1;
            live.applyAnchor(true);
        });
    }

    static void setMainForeground(boolean foreground) {
        mainForeground = foreground;
        FpsHudService live = instance;
        if (live != null) live.handler.post(live::refreshVisibility);
    }

    static void refreshVisibilitySoon() {
        FpsHudService live = instance;
        if (live != null) live.handler.post(live::refreshVisibility);
    }

    private boolean suppressed() {
        return mainForeground || QuickPanelService.isPanelOpen();
    }

    private void refreshVisibility() {
        if (hud == null || !running) return;
        if (suppressed()) {
            handler.removeCallbacks(addHudWhenPanelClosed);
            if (hudAdded) {
                hud.animate().cancel();
                try { wm.removeView(hud); } catch (Exception ignored) { }
                hudAdded = false;
            }
            handler.postDelayed(addHudWhenPanelClosed, 250);
        } else {
            addHudWindow();
        }
    }

    public static void start(Context c) {
        try { c.startForegroundService(new Intent(c, FpsHudService.class)); }
        catch (Exception ignored) { }
    }

    public static boolean ensureRunning(Context c) {
        if (!FpsMeter.hudEnabled(c) || !QuickPanel.hasOverlay(c)) {
            return false;
        }
        FpsHudService live = instance;
        if (live != null) {
            live.handler.post(live::addHudWindow);
            return true;
        }
        long now = System.currentTimeMillis();
        synchronized (FpsHudService.class) {
            if (instance != null) {
                FpsHudService l = instance;
                l.handler.post(l::addHudWindow);
                return true;
            }
            if (now - lastEnsureStartMs < 3_000L) return true;
            lastEnsureStartMs = now;
        }
        try {
            c.startForegroundService(new Intent(c, FpsHudService.class));
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    static boolean isRunning() { return instance != null; }

    public static void stop(Context c) {
        try { c.stopService(new Intent(c, FpsHudService.class)); }
        catch (Exception ignored) { }
    }

    @Override public IBinder onBind(Intent i) { return null; }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (!FpsMeter.hudEnabled(this) || !QuickPanel.hasOverlay(this)) {
            stopSelf(); return START_NOT_STICKY;
        }
        instance = this;
        Theme.load(this);
        NotificationManager nm = getSystemService(NotificationManager.class);
        if (nm != null) nm.createNotificationChannel(new NotificationChannel(
                "fps_hud", "FPS HUD", NotificationManager.IMPORTANCE_LOW));
        Intent open = new Intent(this, MainActivity.class);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open,
                PendingIntent.FLAG_IMMUTABLE);
        Notification n = new Notification.Builder(this, "fps_hud")
                .setSmallIcon(getResources().getIdentifier(
                        "ic_status_gauge", "drawable", getPackageName()))
                .setContentTitle("ColdTune · FPS HUD")
                .setContentText("FPS, GPU, CPU, RAM and temperature over your game")
                .setContentIntent(pi).setOngoing(true)
                .setColor(Theme.accent()).build();
        try { startForeground(77, n); }
        catch (Exception e) { stopSelf(); return START_NOT_STICKY; }
        if (hud == null) {
            wm = (WindowManager) getSystemService(WINDOW_SERVICE);
            hud = buildHud();
            meter = FpsMeter.acquire(this, "hud");
        }
        if (!running || thread == null || !thread.isAlive()) {
            running = true;
            thread = new Thread(this::loop, "fps-hud");
            thread.setDaemon(true);
            thread.start();
        }
        addHudWindow();
        return START_STICKY;
    }

    private void addHudWindow() {
        if (hud == null || hudAdded || !running) return;
        if (suppressed()) {
            handler.removeCallbacks(addHudWhenPanelClosed);
            handler.postDelayed(addHudWhenPanelClosed, 250);
            return;
        }
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                // Touchable only within pill bounds: drag to move.
                // Touches outside the window pass to the game;
                // touches starting on the pill are consumed.
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT);
        lp.setTitle("ColdTune FPS HUD"); // code112 probe layer id
        lp.gravity = Gravity.TOP | Gravity.START;
        loadAnchor();
        lp.x = anchorX;
        lp.y = anchorY;
        hudLp = lp;
        lp.windowAnimations = 0;
        boolean animate = QuickPanel.animationsEnabled(this);
        hud.setAlpha(animate ? 0f : 1f);
        hud.setTranslationY(animate ? -dp(6) : 0f);
        try { wm.addView(hud, lp); hudAdded = true; hud.post(() -> applyAnchor(false)); }
        catch (Exception e) { stopSelf(); return; }
        // Return/enable moment: expand inline for 3 s. Single pill,
        // single window (hudAdded guard above): no old HUD exists.
        expandedShown = false;
        if (extraView != null) extraView.setVisibility(View.GONE);
        expandUntilMs = System.currentTimeMillis() + 3000L;
        if (animate) {
            hud.animate().alpha(1f).translationY(0f).setDuration(300)
                    .setInterpolator(new DecelerateInterpolator()).start();
        }
    }


    private int defaultY() {
        int statusBar = 0;
        int sbId = getResources().getIdentifier(
                "status_bar_height", "dimen", "android");
        if (sbId != 0) statusBar = getResources()
                .getDimensionPixelSize(sbId);
        return statusBar + dp(8);
    }

    private void loadAnchor() {
        if (anchorX >= 0) return;
        SharedPreferences sp = getSharedPreferences(
                "coldtune_prefs", MODE_PRIVATE);
        int xdp = sp.getInt("hudXdp", -1);
        int ydp = sp.getInt("hudYdp", -1);
        anchorX = xdp >= 0 ? dp(xdp) : dp(12);
        anchorY = ydp >= 0 ? dp(ydp) : defaultY();
    }

    private void saveAnchor() {
        float d = getResources().getDisplayMetrics().density;
        getSharedPreferences("coldtune_prefs", MODE_PRIVATE).edit()
                .putInt("hudXdp", Math.round(anchorX / d))
                .putInt("hudYdp", Math.round(anchorY / d))
                .commit(); // survive kill/reboot/update
    }

    /** Clamp window fully on screen; expanded grows inward from
     *  nearest edge (anchor kept, shrink returns to anchor). */
    private void applyAnchor(boolean reset) {
        if (hud == null || hudLp == null) return;
        if (reset) { anchorX = dp(12); anchorY = defaultY(); }
        loadAnchor();
        DisplayMetrics dm = getResources().getDisplayMetrics();
        int w = hud.getWidth() > 0 ? hud.getWidth() : dp(175);
        int h = hud.getHeight() > 0 ? hud.getHeight() : dp(36);
        anchorX = Math.max(0, Math.min(anchorX, dm.widthPixels - dp(60)));
        anchorY = Math.max(0, Math.min(anchorY, dm.heightPixels - h));
        hudLp.x = Math.max(0, Math.min(anchorX, dm.widthPixels - w));
        hudLp.y = Math.max(0, Math.min(anchorY, dm.heightPixels - h));
        if (hudAdded) {
            try { wm.updateViewLayout(hud, hudLp); }
            catch (Exception ignored) { }
        }
    }

    private boolean onHudTouch(View v, MotionEvent e) {
        if (hudLp == null) return true;
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downRawX = e.getRawX(); downRawY = e.getRawY();
                downLpX = hudLp.x; downLpY = hudLp.y;
                dragging = false;
                return true;
            case MotionEvent.ACTION_MOVE: {
                float dx = e.getRawX() - downRawX;
                float dy = e.getRawY() - downRawY;
                if (!dragging && Math.hypot(dx, dy)
                        < ViewConfiguration.get(this)
                                .getScaledTouchSlop()) return true;
                if (!dragging) {
                    dragging = true;
                    if (QuickPanel.animationsEnabled(this)) {
                        hud.animate().scaleX(1.04f).scaleY(1.04f)
                                .setDuration(150).start();
                    }
                    applyTheme(hud, true); // glow stroke
                }
                DisplayMetrics dm = getResources().getDisplayMetrics();
                int w = hud.getWidth(), h = hud.getHeight();
                hudLp.x = Math.max(0, Math.min(downLpX + Math.round(dx),
                        dm.widthPixels - w));
                hudLp.y = Math.max(0, Math.min(downLpY + Math.round(dy),
                        dm.heightPixels - h));
                anchorX = hudLp.x; anchorY = hudLp.y;
                if (hudAdded) {
                    try { wm.updateViewLayout(hud, hudLp); }
                    catch (Exception ignored) { }
                }
                return true;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL:
                if (dragging) {
                    dragging = false;
                    hud.animate().scaleX(1f).scaleY(1f)
                            .setDuration(150).start();
                    applyTheme(hud, true);
                    saveAnchor();
                }
                return true; // tap on pill: consumed, no action
            default:
                return true;
        }
    }

    @Override public void onConfigurationChanged(Configuration c) {
        super.onConfigurationChanged(c);
        handler.post(() -> applyAnchor(false)); // rotation reclamp
    }

    // Numbers only (Kenjiro code113): dark pill, bold FPS number
    // + small FPS, stacked GPU/CPU label+% rows (orange/cyan %),
    // temp right; expand only adds RAM/Auto inline in the same
    // pill (radius softens). No bars, no arc card.
    private LinearLayout buildHud() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.HORIZONTAL);
        root.setGravity(Gravity.CENTER_VERTICAL);
        root.setPadding(dp(13), dp(8), dp(13), dp(8));
        if (QuickPanel.animationsEnabled(this)) {
            LayoutTransition lt = new LayoutTransition();
            lt.setDuration(300);
            lt.enableTransitionType(LayoutTransition.CHANGING);
            root.setLayoutTransition(lt);
        }
        fpsView = label("—", 19, Color.WHITE, true);
        root.addView(fpsView);
        TextView fpsWord = label("FPS", 12, Color.WHITE, false);
        LinearLayout.LayoutParams wordLp = wrap();
        wordLp.leftMargin = dp(4);
        root.addView(fpsWord, wordLp);

        LinearLayout numbers = new LinearLayout(this);
        numbers.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams numbersLp = wrap();
        numbersLp.leftMargin = dp(11);
        numbers.addView(usageRow(true));
        LinearLayout cpuRow = usageRow(false);
        LinearLayout.LayoutParams cpuRowLp = wrap();
        cpuRowLp.topMargin = dp(3);
        numbers.addView(cpuRow, cpuRowLp);
        root.addView(numbers, numbersLp);

        tempView = label("--°", 16, Color.WHITE, false);
        LinearLayout.LayoutParams tempLp = wrap();
        tempLp.leftMargin = dp(11);
        root.addView(tempView, tempLp);

        extraView = label("", 12, Color.WHITE, false);
        extraView.setVisibility(View.GONE);
        LinearLayout.LayoutParams extraLp = wrap();
        extraLp.leftMargin = dp(11);
        root.addView(extraView, extraLp);

        root.setOnTouchListener(this::onHudTouch);
        applyTheme(root, true);
        return root;
    }

    private LinearLayout.LayoutParams wrap() {
        return new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
    }

    /** Numbers row: label + % only (GPU orange, CPU cyan). */
    private LinearLayout usageRow(boolean gpu) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        TextView lab = label(gpu ? "GPU" : "CPU", 10,
                Color.argb(217, 255, 255, 255), false);
        lab.setMinWidth(dp(28));
        row.addView(lab);
        TextView pct = label("--%", 12,
                gpu ? 0xFFFF7A59 : 0xFF39D5FF, true);
        pct.setMinWidth(dp(36));
        LinearLayout.LayoutParams pctLp = wrap();
        pctLp.leftMargin = dp(4);
        row.addView(pct, pctLp);
        if (gpu) gpuPctView = pct; else cpuPctView = pct;
        return row;
    }

    private TextView label(String text, int sp, int color, boolean bold) {
        TextView v = new TextView(this);
        v.setText(text);
        v.setTextSize(sp);
        v.setTextColor(color);
        v.setTypeface(bold ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        v.setSingleLine(true);
        v.setIncludeFontPadding(false);
        return v;
    }

    private void applyTheme(LinearLayout root, boolean force) {
        // Widget pill: #0d0a18 dark, white 20% stroke. Alpha 235
        // (~92%) so launcher text never bleeds through (code100
        // screenshot); visually the same dark pill. Radius 999
        // tiny, softens to 16 expanded, exactly like the widget.
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.argb(235, 0x0D, 0x0A, 0x18));
        bg.setCornerRadius(dp(expandedShown ? 16 : 24));
        bg.setStroke(Math.max(1, dp(dragging ? 2 : 1)), dragging ? Theme.accent() : Color.argb(51, 255, 255, 255));
        root.setBackground(bg);
        appliedAccent = 1;
    }

    // ---------- usage sampling (loop thread only) ----------
    private long prevCpuTotal = -1, prevCpuIdle = -1;
    // Hold last valid usage up to 3 s through transient read
    // failures (Kenjiro: GPU % comes and goes). Disclosed in log;
    // -- only if no valid sample ever or failures exceed 3 s.
    private int lastValidGpu = -1, lastValidCpu = -1;
    private long lastValidGpuMs, lastValidCpuMs;
    private boolean gpuHeld, cpuHeld;
    private int gpuRaw = -1, cpuRaw = -1;
    private final java.util.ArrayDeque<String> gpuSamples =
            new java.util.ArrayDeque<>();

    private int heldGpu() {
        gpuRaw = gpuPercent();
        long now = System.currentTimeMillis();
        if (gpuRaw >= 0) {
            lastValidGpu = gpuRaw; lastValidGpuMs = now; gpuHeld = false;
        } else {
            gpuHeld = lastValidGpu >= 0 && now - lastValidGpuMs <= 3000L;
        }
        int shown = gpuRaw >= 0 ? gpuRaw : (gpuHeld ? lastValidGpu : -1);
        synchronized (gpuSamples) {
            gpuSamples.addLast("t=" + (now / 1000L % 100000L)
                    + " raw=" + gpuRaw + " shown=" + shown
                    + (gpuHeld ? " held ageMs=" + (now - lastValidGpuMs) : "")
                    + " src=" + gpuSource);
            while (gpuSamples.size() > 20) gpuSamples.removeFirst();
        }
        return shown;
    }

    private int heldCpu() {
        cpuRaw = cpuPercent();
        long now = System.currentTimeMillis();
        if (cpuRaw >= 0) {
            lastValidCpu = cpuRaw; lastValidCpuMs = now; cpuHeld = false;
            return cpuRaw;
        }
        cpuHeld = lastValidCpu >= 0 && now - lastValidCpuMs <= 3000L;
        return cpuHeld ? lastValidCpu : -1;
    }

    private String gpuSamplesDiag() {
        synchronized (gpuSamples) {
            return String.join(" | ", gpuSamples);
        }
    }
    private String cpuSource = "unread";
    private String gpuSource = "unread";
    private long prevGpuBusy = -1, prevGpuTotal = -1;

    private int cpuPercent() {
        try (BufferedReader r = new BufferedReader(
                new FileReader("/proc/stat"))) {
            String line = r.readLine();
            if (line == null || !line.startsWith("cpu ")) {
                cpuSource = "/proc/stat:bad-line";
                return -1;
            }
            String[] p = line.trim().split("\\s+");
            long total = 0, idle = 0;
            for (int i = 1; i < p.length; i++) {
                long v = Long.parseLong(p[i]);
                total += v;
                if (i == 4 || i == 5) idle += v; // idle + iowait
            }
            cpuSource = "/proc/stat";
            if (prevCpuTotal < 0 || total <= prevCpuTotal) {
                prevCpuTotal = total; prevCpuIdle = idle;
                return -1; // first sample: no delta yet
            }
            long dTotal = total - prevCpuTotal;
            long dIdle = idle - prevCpuIdle;
            prevCpuTotal = total; prevCpuIdle = idle;
            if (dTotal <= 0) return -1;
            long pct = Math.round(100.0 * (dTotal - dIdle) / dTotal);
            return (int) Math.max(0, Math.min(100, pct));
        } catch (Exception e) {
            cpuSource = "/proc/stat:" + e.getClass().getSimpleName();
            return -1;
        }
    }

    // Direct gpu_busy_percentage IS readable on Kenjiro's Portal
    // and returns e.g. "28 %" (log 2026-12-31); the code101 parser
    // rejected the space before %. Direct percent is preferred and
    // PServer is only a fallback if direct reads ever fail, off the
    // main thread on this loop, at most once per second, cached.
    private long lastPServerGpuMs;
    private int cachedPServerGpu = -1;
    private String gpuDirectError = "";
    private String gpuPServerError = "";

    private int gpuPercent() {
        String pct = readFirstLine(
                TuneEngine.KGSL_DIR + "/gpu_busy_percentage");
        if (pct != null) {
            int v = parseGpuPercent(pct);
            if (v >= 0) {
                gpuSource = "gpu_busy_percentage(direct)";
                gpuDirectError = "";
                return v;
            }
            gpuDirectError = "pct-parse:" + pct.trim();
        }
        String busy = readFirstLine(TuneEngine.KGSL_DIR + "/gpubusy");
        if (busy != null) {
            int v = parseGpubusy(busy);
            if (v >= 0) {
                gpuSource = "gpubusy-delta(direct)";
                return v;
            }
        }
        // Privileged fallback, cached 1 s (loop ticks every 500 ms).
        long now = System.currentTimeMillis();
        if (now - lastPServerGpuMs < 1000L) {
            if (cachedPServerGpu >= 0) {
                gpuSource = "pserver(cached)";
                return cachedPServerGpu;
            }
            gpuSource = "unreadable direct[" + gpuDirectError
                    + "] pserver[" + gpuPServerError + "]";
            return -1;
        }
        lastPServerGpuMs = now;
        cachedPServerGpu = gpuPercentPServer();
        if (cachedPServerGpu >= 0) return cachedPServerGpu;
        gpuSource = "unreadable direct[" + gpuDirectError
                + "] pserver[" + gpuPServerError + "]";
        return -1;
    }

    /** Parse a KGSL percent value: integer or decimal, optional
     *  spaces and optional trailing %. Portal returns "28 %".
     *  Returns clamped 0-100, or -1 if not a plain percent. */
    static int parseGpuPercent(String raw) {
        if (raw == null) return -1;
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("^\\s*(\\d+(?:\\.\\d+)?)\\s*%?\\s*$")
                .matcher(raw);
        if (!m.matches()) return -1;
        try {
            long v = Math.round(Double.parseDouble(m.group(1)));
            return (int) Math.max(0, Math.min(100, v));
        } catch (Exception e) {
            return -1;
        }
    }

    private int parseGpubusy(String busy) {
        try {
            String[] p = busy.trim().split("\\s+");
            if (p.length < 2) return -1;
            long b = Long.parseLong(p[0]);
            long t = Long.parseLong(p[1]);
            if (prevGpuTotal < 0 || t <= prevGpuTotal) {
                prevGpuBusy = b; prevGpuTotal = t;
                return -1; // first sample: no delta yet
            }
            long v = Math.round(100.0 * (b - prevGpuBusy)
                    / (t - prevGpuTotal));
            prevGpuBusy = b; prevGpuTotal = t;
            return (int) Math.max(0, Math.min(100, v));
        } catch (Exception e) {
            return -1;
        }
    }

    /** Root read via existing PServer path; script+token+readback
     *  file, same pattern as TuneEngine.privilegedSnapshot.
     *  Loop thread only; poll deadline 600 ms. */
    private int gpuPercentPServer() {
        try {
            File dir = TuneEngine.filesDir(this);
            if (dir == null) { gpuPServerError = "no-files-dir"; return -1; }
            String token = Long.toString(System.nanoTime());
            String out = dir.getAbsolutePath() + "/hud-gpu.txt";
            String tmp = dir.getAbsolutePath() + "/hud-gpu.tmp";
            String script = "#!/system/bin/sh\n"
                    + "P=$(cat " + TuneEngine.KGSL_DIR
                    + "/gpu_busy_percentage 2>/dev/null); PRC=$?\n"
                    + "B=$(cat " + TuneEngine.KGSL_DIR
                    + "/gpubusy 2>/dev/null); BRC=$?\n"
                    + "{ echo token=" + token + "; echo pct=$P;"
                    + " echo pctrc=$PRC; echo busy=$B; echo busyrc=$BRC; }"
                    + " > '" + tmp + "' 2>/dev/null\n"
                    + "mv '" + tmp + "' '" + out + "'\n";
            File scriptFile = new File(dir, "hud-gpu.sh");
            try (FileWriter w = new FileWriter(scriptFile)) {
                w.write(script);
            }
            if (!TuneEngine.transactPServer(
                    "sh " + scriptFile.getAbsolutePath(), null)) {
                gpuPServerError = "transact-failed";
                return -1;
            }
            long deadline = System.currentTimeMillis() + 600L;
            String content = null;
            while (System.currentTimeMillis() < deadline) {
                content = readWholeFile(out);
                if (content != null
                        && content.contains("token=" + token)) break;
                content = null;
                try { Thread.sleep(25); }
                catch (InterruptedException e) { return -1; }
            }
            if (content == null) {
                gpuPServerError = "readback-timeout";
                return -1;
            }
            String pctVal = null, busyVal = null, pctRc = "?", busyRc = "?";
            for (String line : content.split("\n")) {
                if (line.startsWith("pctrc=")) pctRc = line.substring(6).trim();
                else if (line.startsWith("pct=")) pctVal = line.substring(4).trim();
                else if (line.startsWith("busyrc=")) busyRc = line.substring(7).trim();
                else if (line.startsWith("busy=")) busyVal = line.substring(5).trim();
            }
            // Valid percent always wins; gpubusy is only consulted
            // when percent is absent/unparseable, so a gpubusy
            // first-sample can never mask a valid percent.
            String pctError = "";
            if (pctVal != null && !pctVal.isEmpty()) {
                int v = parseGpuPercent(pctVal);
                if (v >= 0) {
                    gpuSource = "gpu_busy_percentage(pserver)";
                    gpuPServerError = "";
                    return v;
                }
                pctError = "pct-parse:" + pctVal;
            }
            if (busyVal != null && !busyVal.isEmpty()) {
                int v = parseGpubusy(busyVal);
                if (v >= 0) {
                    gpuSource = "gpubusy-delta(pserver)";
                    gpuPServerError = "";
                    return v;
                }
                // First gpubusy sample has no delta; next 1 s read
                // produces the percent. Keep any pct parse error
                // visible instead of masking it.
                gpuPServerError = pctError.isEmpty()
                        ? "gpubusy-first-sample"
                        : pctError + " gpubusy-first-sample";
                return -1;
            }
            gpuPServerError = "pctrc=" + pctRc + " busyrc=" + busyRc
                    + " pct='" + pctVal + "' busy='" + busyVal + "'";
            return -1;
        } catch (Exception e) {
            gpuPServerError = e.getClass().getSimpleName()
                    + ":" + e.getMessage();
            return -1;
        }
    }

    private String readWholeFile(String path) {
        StringBuilder sb = new StringBuilder();
        try (BufferedReader r = new BufferedReader(new FileReader(path))) {
            String line;
            while ((line = r.readLine()) != null) sb.append(line).append('\n');
            return sb.toString();
        } catch (Exception e) {
            return null;
        }
    }

    private String readFirstLine(String path) {
        try (BufferedReader r = new BufferedReader(new FileReader(path))) {
            return r.readLine();
        } catch (Exception e) {
            gpuDirectError = path.substring(path.lastIndexOf('/') + 1)
                    + ":" + e.getClass().getSimpleName();
            return null;
        }
    }

    private int fanMode() {
        try {
            return Settings.System.getInt(
                    getContentResolver(), "fan_mode", -1);
        } catch (Exception e) {
            return -1;
        }
    }

    private void loop() {
        int lastMode = Integer.MIN_VALUE;
        int lastFan = Integer.MIN_VALUE;
        long lastAutoChange = 0L;
        while (running) {
            FpsMeter.ensureSampling("hud");
            FpsMeter.Snapshot s = meter != null ? meter.sample() : null;
            boolean auto = AutoFps.isEnabled(this) || AutoFps.running;
            int mode = ModeController.desiredMode(this);
            int fan = fanMode();
            long now = System.currentTimeMillis();
            boolean expand = now < expandUntilMs;
            if (lastMode != Integer.MIN_VALUE && mode != lastMode) expand = true;
            if (lastFan != Integer.MIN_VALUE && fan != lastFan) expand = true;
            if (AutoFps.lastChangeAtMs > lastAutoChange
                    && now - AutoFps.lastChangeAtMs < 3000L) expand = true;
            if (expand) expandUntilMs = Math.max(expandUntilMs, now + 3000L);
            lastMode = mode;
            lastFan = fan;
            lastAutoChange = Math.max(lastAutoChange, AutoFps.lastChangeAtMs);

            String fps = (s != null && s.displayFps > 0)
                    ? String.format(Locale.US, "%.0f", s.displayFps)
                    : "—";
            int gpu = heldGpu();
            int cpu = heldCpu();
            int ram = RamClear.ramPercent();
            double temp = Thermal.cpuCelsius(this);
            int step = AutoFps.step;
            boolean showExpanded = now < expandUntilMs;
            hudDiag = "cpuSource=" + cpuSource + " cpu=" + cpu
                    + " cpuRaw=" + cpuRaw + " cpuHeld=" + cpuHeld
                    + " gpuSource=" + gpuSource + " gpu=" + gpu
                    + " gpuRaw=" + gpuRaw + " gpuHeld=" + gpuHeld
                    + " ram=" + ram + " tempC=" + temp
                    + " barsAnimated=" + barsAnimated(this)
                    + " expanded=" + showExpanded
                    + " smoothing=hold3s-only"
                    + " gpuSamples20=[" + gpuSamplesDiag() + "]";
            handler.post(() -> render(fps, gpu, cpu, ram, temp,
                    auto, step, showExpanded));
            try { Thread.sleep(500); }
            catch (InterruptedException e) { return; }
        }
    }

    private void render(String fps, int gpu, int cpu, int ram,
                        double temp, boolean auto, int step,
                        boolean showExpanded) {
        if (hud == null) return;
        fpsView.setText(fps);
        gpuPctView.setText(gpu >= 0 ? gpu + "%" : "--%");
        cpuPctView.setText(cpu >= 0 ? cpu + "%" : "--%");
        tempView.setText(temp > 0
                ? String.format(Locale.US, "%.0f°", temp) : "--°");
        // Expand = same pill wider, RAM/Auto inline (widget extra).
        if (showExpanded != expandedShown) {
            expandedShown = showExpanded;
            extraView.setVisibility(showExpanded
                    ? View.VISIBLE : View.GONE);
            applyTheme(hud, true); // radius softens / returns
            hud.post(() -> applyAnchor(false)); // grow inward
        }
        if (showExpanded) {
            String extra = "RAM " + (ram >= 0 ? ram + "%" : "--%");
            if (auto) extra += " · Auto step " + (step + 1);
            extraView.setText(extra);
        }
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    @Override public void onDestroy() {
        if (instance == this) instance = null;
        running = false;
        handler.removeCallbacks(addHudWhenPanelClosed);
        if (thread != null) thread.interrupt();
        if (hud != null && wm != null && hudAdded) {
            try { wm.removeView(hud); } catch (Exception ignored) { }
        }
        hud = null;
        hudAdded = false;
        if (meter != null) { FpsMeter.release("hud"); meter = null; }
        super.onDestroy();
    }

}
