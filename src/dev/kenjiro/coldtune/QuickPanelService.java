package dev.kenjiro.coldtune;

import android.accessibilityservice.AccessibilityService;
import android.animation.ValueAnimator;
import android.content.Context;
import android.content.res.ColorStateList;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Shader;
import android.graphics.PixelFormat;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioManager;
import android.net.Uri;
import android.os.BatteryManager;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.ForegroundColorSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.animation.PathInterpolator;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Quick panel over games. Triggers: M1/M2 rear buttons, L3+R3
 * both-sticks combo, and an optional floating button (code71).
 *
 * Proven on Kenjiro's Portal (diagnostic 2026-12-28): M1 arrives as
 * KEYCODE_BUTTON_Z (101, scan 309) and M2 as KEYCODE_BUTTON_C (98,
 * scan 306) through AccessibilityService key filtering, in launcher
 * and in game. This service intercepts only enabled panel trigger
 * keys, and only while the feature is enabled in Settings and the
 * overlay permission is granted; a single L3 or R3 always passes
 * through to the game, and every other key is untouched. It never
 * reads window content. When the feature is off or a permission is
 * revoked, all buttons keep their stock behavior.
 *
 * Panel v2: Aurora Premium floating overlay from the LEFT (right edge
 * is AYN's floating bar), header clock/battery, hero temp + mode +
 * compact hero (temp, FPS, RAM, mode), 2x2 mode grid with direct apply
 * through ModeController/TuneEngine (engine write paths unchanged),
 * Fan and LED Sticks as single menu rows (current value shown) that
 * open their own submenus, so the main panel stays simple; both write
 * via PServer (proven on Kenjiro's Portal), brightness + volume
 * sliders, screenshot + open-app actions. 60/120Hz omitted until
 * verified. B/Back, any enabled trigger or tapping outside closes it.
 */
public class QuickPanelService extends AccessibilityService {

    private static final int KEY_M1 = KeyEvent.KEYCODE_BUTTON_Z; // 101
    private static final int SCAN_M1 = 309;
    private static final int KEY_M2 = KeyEvent.KEYCODE_BUTTON_C; // 98
    private static final int SCAN_M2 = 306;
    private static final int KEY_L3 = KeyEvent.KEYCODE_BUTTON_THUMBL; // 106
    private static final int KEY_R3 = KeyEvent.KEYCODE_BUTTON_THUMBR; // 107
    private final PanelTriggerCombo stickCombo = new PanelTriggerCombo();
    private FloatingButtonView floatingView;
    private WindowManager.LayoutParams floatingParams;
    private ValueAnimator floatingAnimator;

    private static final PathInterpolator EASE = new PathInterpolator(0.22f, 1f, 0.36f, 1f);

    private static QuickPanelService instance;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private WindowManager wm;
    private FrameLayout rootView;
    private View scrimView;
    private LinearLayout panelView;
    private RingView ring;
    // Ring/A single source of truth (same stale-focus bug class as
    // Settings): Android focus is best-effort, this is truth.
    private View selectedPanelView;
    private final LinearLayout[] modeRows = new LinearLayout[5];
    private TextView autoCardSub;
    private final Icons.IconView[] checkViews = new Icons.IconView[5];
    private final Icons.IconView[] modeIconViews = new Icons.IconView[5];
    private TextView headerClockView;
    private TextView bigTempView;
    private TextView tempLabelView;
    private TextView heroMetaView;
    private Icons.StepDotsView heroDotsView;
    private long heroDotsChangeAtMs = -1L;
    private TextView fpsView;
    private TextView heroRamView;
    private FpsMeter fpsMeter;
    private Thread fpsThread;
    private volatile boolean fpsRunning;
    private TextView ledRowValue;
    private LinearLayout hudButton;
    private Icons.IconView hudButtonIcon;
    private TextView hudButtonLabel;
    private View ledMenuRow;
    private boolean ledBusy;
    private int ledChoice = -1;
    // LED palette state: base RGB + general brightness scaling.
    private final int[] ledRgb = {74, 222, 128};
    private int ledBrightness = 100;
    private boolean ledCustom;
    private boolean paletteOpen;
    private boolean fanOpen;
    private LinearLayout fanView;
    private View fanMenuRow;
    private TextView fanRowValue;
    private final LinearLayout[] fanRows = new LinearLayout[3];
    private final Icons.IconView[] fanChecks = new Icons.IconView[3];
    private Icons.IconView fanTitleIcon;
    private TextView headerBatteryView;
    private ScrollView mainScroll;
    private int swapGeneration;
    private LinearLayout paletteView;
    private View ledPreview;
    private TextView ledRgbText;
    private final SeekBar[] ledBars = new SeekBar[4]; // R G B Brightness
    private final TextView[] ledBarValues = new TextView[4];
    private final View[] swatchViews = new View[SWATCH_RGB.length];
    private Runnable ledApplyPending;
    private boolean ledSyncing;
    private static final int[][] SWATCH_RGB = {
            {255,0,0},{255,64,0},{255,128,0},{255,191,0},{255,255,0},{170,255,0},
            {0,255,64},{0,255,128},{74,222,128},{0,255,191},{0,255,255},{34,211,238},
            {0,170,255},{0,128,255},{0,64,255},{64,0,255},{128,0,255},{191,0,255},
            {255,0,255},{255,0,170},{255,0,128},{255,105,180},{255,255,255},{255,214,170}};
    private static final String[] SWATCH_NAMES = {
            "Red","Red orange","Orange","Amber","Yellow","Lime",
            "Green","Mint green","Aurora","Turquoise","Pure cyan","Cyan",
            "Sky blue","Blue","Strong blue","Violet","Purple","Violet magenta",
            "Magenta","Hot pink","Pink","Light pink","White","Warm white"};
    private static final String[] LED_NAMES = {"Off", "Aurora", "Cyan", "White"};
    private static final int[][] LED_RGB = {
            {0, 0, 0}, {74, 222, 128}, {34, 211, 238}, {255, 255, 255}};
    private static final String LED_NODE_L = "/sys/class/sn3112l/led/brightness";
    private static final String LED_NODE_R = "/sys/class/sn3112r/led/brightness";
    private static long panelSessionStartMs;
    private TextView statusView;
    private int fanMode = -1;
    private boolean fanBusy;
    private static final int[] FAN_VALUES = {1, 4, 5};
    private static final String[] FAN_NAMES = {"Quiet", "Smart", "Sport"};
    private int prevActiveMode = -2;
    private String lastModeLine = "";
    private String lastTempText = "";
    private ValueAnimator applyingAnimator;
    private final java.util.List<View> panelSections = new java.util.ArrayList<>();
    private boolean panelOpen;
    private boolean closing;
    private boolean busy;
    private boolean ramBusy;
    private static volatile String foregroundPackage = "";
    private static volatile long foregroundPackageAtMs;
    // Latest window-state package of ANY kind (launcher, ColdTune,
    // game). RAM Clear excludes only this current top app: once the
    // user leaves a game, the top changes and the game is clearable
    // again (Kenjiro 2026-12-28: Clear RAM never closed the game he
    // had just left because the remembered package was kept forever).
    private static volatile String currentTopPackage = "";
    private static volatile long currentTopAtMs;

    public static String foregroundPackage() { return foregroundPackage; }
    static boolean isBound() { return instance != null; }

    /** MainActivity resumed: ColdTune itself is now in front. */
    public static void noteCurrentTop(String pkg) {
        if (pkg != null && !pkg.isEmpty()) {
            currentTopPackage = pkg;
            currentTopAtMs = System.currentTimeMillis();
        }
        refreshFloating();
    }

    /** MainActivity paused: floating button may show over the game. */
    public static void noteMainPaused() {
        currentTopPackage = "";
        currentTopAtMs = System.currentTimeMillis();
        refreshFloating();
    }

    /** Recreate/refresh/remove the floating button from prefs. */
    public static void refreshFloating() {
        QuickPanelService s = instance;
        if (s != null) s.handler.post(s::ensureFloating);
    }

    /**
     * Package currently in front, for RAM Clear exclusion. The
     * latest window-state event wins regardless of age (a game in
     * front for 10 minutes sends no new events); its timestamp only
     * orders it against the remembered app. With no top event ever,
     * the remembered app counts only while recent (15 s).
     */
    public static String currentForegroundPackage() {
        String top = currentTopPackage;
        if (!top.isEmpty()) return top;
        if (!foregroundPackage.isEmpty()
                && System.currentTimeMillis() - foregroundPackageAtMs
                        < 15000) {
            return foregroundPackage;
        }
        return "";
    }
    private int activeMode = -1;
    private int tickCount;
    private boolean detecting;

    private final Runnable ticker = new Runnable() {
        @Override public void run() {
            if (!panelOpen) return;
            tickCount++;
            updateStats();
            if (!busy && (activeMode < 0 || tickCount % 5 == 0)) refreshActiveMode();
            handler.postDelayed(this, 1000);
        }
    };

    /** HUD window waits behind this panel instead of covering it. */
    public static boolean isPanelOpen() {
        QuickPanelService s = instance;
        return s != null && (s.panelOpen || s.closing);
    }

    public static void closeIfOpen() {
        QuickPanelService s = instance;
        if (s != null) s.handler.post(s::closePanel);
    }

    /** OPEN_PANEL wake press: true if the accessibility service is
     *  bound (panel opening or already open), false if not bound
     *  yet so the caller can keep waiting briefly. */
    public static boolean openIfClosed() {
        QuickPanelService s = instance;
        if (s == null) return false;
        if (!s.panelOpen && !s.closing) {
            QuickPanel.noteTrigger(s, "wake-press");
            s.handler.post(s::openPanel);
        }
        return true;
    }

    // ---------- accessibility lifecycle ----------

    @Override protected void onServiceConnected() {
        instance = this;
        wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        // The system rebinds accessibility after a process kill, so
        // this is a revival path for Cache Guard (DroidDeck memory
        // pressure killed ColdTune, 2026-12-28). Refresh the
        // survival service even if it claims to be running: after
        // a spike kill the accessibility bind may be the first
        // thing back, and refresh re-arms the fallback alarm and
        // re-ensures the detached revival watchdog. (The watchdog
        // is primary now; this bind can lag until something else,
        // like a tile tap, binds the process.)
        MemoryShield.reconcile(this, "accessibility rebind", false);
        if (ColdTuneService.panelSurvival(this)
                || CacheGuard.isEnabled(this)
                || MemoryShield.isEnabled(this)) {
            RestartReceiver.arm(this);
            RevivalWatchdog.ensure(this, true, null);
            try { ColdTuneService.refresh(this); }
            catch (Exception ignored) { }
        }
        // Accessibility rebind is also an FPS HUD revival path: if
        // it was left on, restart it now (panel is closed here).
        FpsHudService.ensureRunning(this);
        ensureFloating();
    }

    /** Revive the survival foreground service (Quick Panel and/or
     *  Cache Guard). Called on accessibility rebind — the system's
     *  own revival after an LMK kill — on every M1/M2 press, and on
     *  panel open, so a dead service is restarted at the first
     *  moment the user reaches for the panel. */
    private void reviveGuard(String why) {
        if (ColdTuneService.panelSurvival(this)
                || CacheGuard.isEnabled(this)
                || MemoryShield.isEnabled(this)) {
            // Keep the detached watchdog launched even when the
            // service is alive; refresh the service itself only
            // when it is gone, to avoid FGS churn on every press.
            RevivalWatchdog.ensure(this, false, null);
            if (!ColdTuneService.running) {
                try { ColdTuneService.refresh(this); }
                catch (Exception ignored) { }
            }
        }
    }

    /** Shed the closed panel's views under memory pressure. The
     *  panel rebuilds from scratch on every open, so dropping the
     *  hierarchy costs nothing and shrinks our footprint exactly
     *  when LMK is choosing victims. Never touches an open panel. */
    static void trimMemory() {
        QuickPanelService s = instance;
        if (s != null) s.handler.post(s::trimMemoryNow);
    }

    private void trimMemoryNow() {
        if (panelOpen || closing) return;
        // Floating button is tiny; drop it under pressure and let
        // it recreate cleanly a moment later if still enabled.
        removeFloating();
        handler.postDelayed(this::ensureFloating, 2000);
        stopFps();
        fpsMeter = null;
        rootView = null;
        scrimView = null;
        panelView = null;
        ring = null;
        mainScroll = null;
        fanView = null;
        paletteView = null;
        autoCardSub = null;
        headerClockView = null;
        bigTempView = null;
        heroMetaView = null;
        heroDotsView = null;
        fpsView = null;
        heroRamView = null;
        ledRowValue = null;
        hudButton = null;
        hudButtonIcon = null;
        hudButtonLabel = null;
        ledMenuRow = null;
        fanMenuRow = null;
        fanRowValue = null;
        fanTitleIcon = null;
        headerBatteryView = null;
        ledPreview = null;
        ledRgbText = null;
        statusView = null;
        applyingAnimator = null;
        panelSections.clear();
        java.util.Arrays.fill(modeRows, null);
        java.util.Arrays.fill(checkViews, null);
        java.util.Arrays.fill(modeIconViews, null);
        java.util.Arrays.fill(fanRows, null);
        java.util.Arrays.fill(fanChecks, null);
        java.util.Arrays.fill(ledBars, null);
        java.util.Arrays.fill(ledBarValues, null);
        java.util.Arrays.fill(swatchViews, null);
    }

    @Override public void onTrimMemory(int level) {
        super.onTrimMemory(level);
        if (level >= TRIM_MEMORY_RUNNING_MODERATE) trimMemoryNow();
    }

    @Override public void onAccessibilityEvent(AccessibilityEvent event) {
        // No window content is read. Only package names from
        // window-state events: the remembered foreground app (Auto /
        // FPS layer) and the current top package (RAM Clear keeps
        // only what is in front right now). ColdTune's own overlay
        // windows and SystemUI shades over a game must not replace
        // either one, or Clear RAM could close the game underneath;
        // MainActivity.onResume reports ColdTune as top explicitly.
        if (event != null
                && event.getEventType()
                        == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                && event.getPackageName() != null) {
            String pkg = event.getPackageName().toString();
            if (!pkg.isEmpty() && !pkg.equals(getPackageName())
                    && !pkg.equals("android")
                    && !pkg.equals("com.android.systemui")) {
                currentTopPackage = pkg;
                currentTopAtMs = System.currentTimeMillis();
                foregroundPackage = pkg;
                foregroundPackageAtMs = currentTopAtMs;
                AutoFps.noteForeground(this, pkg);
                MemoryShield.noteForeground(this, pkg);
                ensureFloating();
            }
        }
    }

    @Override public void onInterrupt() { }

    @Override public boolean onUnbind(Intent intent) {
        removeFloating();
        closePanelNow();
        if (instance == this) instance = null;
        return super.onUnbind(intent);
    }

    @Override public void onDestroy() {
        removeFloating();
        closePanelNow();
        if (instance == this) instance = null;
        // If we are being torn down under pressure while the panel
        // is enabled, leave the watchdog armed: the alarm and the
        // accessibility rebind race to revive us.
        if (ColdTuneService.panelSurvival(this)
                || CacheGuard.isEnabled(this)) {
            CacheGuard.beat(this);
            RestartReceiver.arm(this);
            RevivalWatchdog.ensure(this, true, null);
        }
        super.onDestroy();
    }

    private static boolean isM1M2(KeyEvent e) {
        int scan = e.getScanCode();
        if (e.getKeyCode() == KEY_M1) return scan == 0 || scan == SCAN_M1;
        if (e.getKeyCode() == KEY_M2) return scan == 0 || scan == SCAN_M2;
        return false;
    }

    @Override protected boolean onKeyEvent(KeyEvent event) {
        boolean m1m2 = isM1M2(event);
        boolean stick = event.getKeyCode() == KEY_L3
                || event.getKeyCode() == KEY_R3;
        if (!m1m2 && !stick) return false; // everything else passes through
        if (!QuickPanel.isEnabled(this) || !QuickPanel.hasOverlay(this)) {
            // Feature off or permission revoked: panel stops cleanly
            // and every button keeps stock behavior.
            stickCombo.reset();
            if (panelOpen) handler.post(this::closePanelNow);
            removeFloating();
            return false;
        }
        if (m1m2) {
            if (!QuickPanel.triggerM1M2(this)) return false;
            if (event.getAction() == KeyEvent.ACTION_DOWN
                    && event.getRepeatCount() == 0) {
                reviveGuard("M1/M2 press");
                handler.post(() -> togglePanel("m1m2"));
            }
            return true; // consume DOWN+UP so the game never sees M1/M2
        }
        // L3/R3: single stick clicks always reach the game; only
        // the both-sticks combo toggles (see PanelTriggerCombo).
        if (!QuickPanel.triggerSticks(this)) {
            stickCombo.reset();
            return false;
        }
        int result = stickCombo.onKey(
                event.getKeyCode() == KEY_L3,
                event.getAction() == KeyEvent.ACTION_DOWN,
                event.getRepeatCount() > 0,
                event.getEventTime());
        if (result == PanelTriggerCombo.TOGGLE) {
            reviveGuard("L3+R3 press");
            handler.post(() -> togglePanel("l3r3"));
            return true;
        }
        return result == PanelTriggerCombo.CONSUME;
    }

    // ---------- panel open/close ----------

    private void togglePanel(String source) {
        QuickPanel.noteTrigger(this, source);
        MemoryShield.appendLog(this, "Panel trigger source=" + source
                + " action=" + (panelOpen ? "close" : "open") + ".");
        if (panelOpen) closePanel();
        else openPanel();
    }

    private void openPanel() {
        if (panelOpen || closing) return;
        reviveGuard("panel open");
        if (!QuickPanel.isEnabled(this) || !QuickPanel.hasOverlay(this)) return;
        removeFloating(); // never cover the panel itself
        if (wm == null) wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        Theme.load(this); // panel follows the chosen theme / LED accent
        buildPanel();
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.windowAnimations = 0; // own animation only, no system exit flash
        try {
            wm.addView(rootView, lp);
        } catch (Exception e) {
            rootView = null;
            return;
        }
        panelOpen = true;
        tickCount = 0;
        if (panelSessionStartMs == 0) panelSessionStartMs = System.currentTimeMillis();
        android.content.SharedPreferences prefs =
                getSharedPreferences("coldtune_prefs", MODE_PRIVATE);
        ledChoice = prefs.getInt("ledChoice", -1);
        ledCustom = prefs.getBoolean("ledCustom", false);
        ledRgb[0] = prefs.getInt("ledR", 74);
        ledRgb[1] = prefs.getInt("ledG", 222);
        ledRgb[2] = prefs.getInt("ledB", 128);
        ledBrightness = prefs.getInt("ledBrightness", 100);
        paletteOpen = false;
        fanOpen = false;
        boolean animate = QuickPanel.animationsEnabled(this);
        panelView.setTranslationX(animate ? -dp(432) : 0f);
        panelView.setAlpha(animate ? 0f : 1f);
        if (scrimView != null) scrimView.setAlpha(animate ? 0f : 1f);
        if (animate) {
            if (scrimView != null) scrimView.animate().alpha(1f).setDuration(300).setInterpolator(EASE).start();
            panelView.animate().alpha(1f).setDuration(300).setInterpolator(EASE).start();
            panelView.animate().translationX(0f).setDuration(460)
                    .setInterpolator(EASE).start();
            for (int i = 0; i < panelSections.size(); i++) {
                View sec = panelSections.get(i);
                sec.setAlpha(0f);
                sec.setTranslationY(dpf(14));
                sec.animate().alpha(1f).translationY(0f).setDuration(380)
                        .setStartDelay(60L * i).setInterpolator(EASE).start();
            }
        }
        if (activeMode < 0) {
            int desired = ModeController.desiredMode(this);
            if (desired >= 0) activeMode = desired;
        }
        ModeController.ensureDesiredMode(this, "panel open");
        updateStats();
        refreshFan();
        refreshLed();
        refreshActiveMode();
        handler.removeCallbacks(ticker);
        handler.postDelayed(ticker, 1000);
        startFps();
        panelView.post(() -> {
            int focus = activeMode >= 0 ? activeMode : 1;
            focusPanelView(modeRows[focus]);
        });
    }

    private void closePanel() {
        if (!panelOpen || closing) return;
        closing = true;
        handler.removeCallbacks(ticker);
        boolean animate = QuickPanel.animationsEnabled(this);
        if (!animate || rootView == null) {
            closePanelNow();
            return;
        }
        // One synchronized exit (v1.9.7 flicker fix): previously the
        // root faded in 300 ms and removed the window while the panel
        // slide (340 ms) and staggered sections (up to ~375 ms) were
        // still visible, cutting them off mid-frame = home flicker.
        // Fading the full-screen translucent root also forced a
        // whole-surface redraw. Now only the scrim and panel fade,
        // everything ends together at 280 ms, and the window is
        // removed in the end action of that same animation.
        for (View sec : panelSections) {
            sec.animate().cancel();
            sec.animate().alpha(0f).translationY(dpf(10)).setDuration(180)
                    .setInterpolator(EASE).start();
        }
        if (scrimView != null) {
            scrimView.animate().cancel();
            scrimView.animate().alpha(0f).setDuration(280)
                    .setInterpolator(EASE).start();
        }
        panelView.animate().cancel();
        panelView.animate().translationX(-dp(432)).alpha(0f).setDuration(280)
                .setInterpolator(EASE)
                .withEndAction(this::closePanelNow).start();
    }

    private void closePanelNow() {
        stopFps();
        handler.removeCallbacks(ticker);
        if (applyingAnimator != null) { applyingAnimator.cancel(); applyingAnimator = null; }
        for (View sec : panelSections) sec.animate().cancel();
        autoCardSub = null;
        headerClockView = null;
        bigTempView = null;
        heroMetaView = null;
        heroDotsView = null;
        fpsView = null;
        heroRamView = null;
        ledRowValue = null;
        hudButton = null;
        hudButtonIcon = null;
        hudButtonLabel = null;
        ledMenuRow = null;
        fanMenuRow = null;
        fanRowValue = null;
        fanTitleIcon = null;
        headerBatteryView = null;
        ledPreview = null;
        ledRgbText = null;
        statusView = null;
        applyingAnimator = null;
        panelSections.clear();
        prevActiveMode = -2;
        lastModeLine = "";
        // Post-close flicker fix (Kenjiro: opens perfect, flicker
        // AFTER the panel is already closed): destroying the overlay
        // surface in the same frame the fade reaches alpha 0 makes
        // the launcher recomposite abruptly for one frame. Clear
        // focus first (no focus-restore redraw burst), hide the
        // root, let two frames present fully transparent, and only
        // then remove the window. panelOpen/closing stay true until
        // removal so the HUD window cannot add mid-release.
        final FrameLayout dyingRoot = rootView;
        rootView = null;
        scrimView = null;
        panelView = null;
        if (dyingRoot != null && wm != null) {
            dyingRoot.clearFocus();
            dyingRoot.setVisibility(View.INVISIBLE);
            android.view.Choreographer.getInstance().postFrameCallback(t1 ->
                android.view.Choreographer.getInstance().postFrameCallback(t2 -> {
                    try { wm.removeView(dyingRoot); } catch (Exception ignored) { }
                    panelOpen = false;
                    closing = false;
                    // Panel fully gone: a HUD left on (toggled in the
                    // panel, or dead after a kill) appears now.
                    FpsHudService.ensureRunning(QuickPanelService.this);
                    ensureFloating();
                }));
        } else {
            panelOpen = false;
            closing = false;
            FpsHudService.ensureRunning(this);
            ensureFloating();
        }
        ring = null;
        hudButton = null;
        hudButtonIcon = null;
        hudButtonLabel = null;
        paletteOpen = false;
        fanOpen = false;
        handler.removeCallbacks(ledApplyPending);
        busy = false;
    }


    // ---------- floating button trigger ----------

    private boolean shouldShowFloating() {
        return QuickPanel.isEnabled(this)
                && QuickPanel.hasOverlay(this)
                && QuickPanel.triggerFloating(this)
                && !panelOpen && !closing
                && !getPackageName().equals(currentTopPackage);
    }

    /** Create/refresh/remove the floating Cold Gauge button. */
    private void ensureFloating() {
        if (wm == null) wm = (WindowManager) getSystemService(WINDOW_SERVICE);
        if (!shouldShowFloating()) {
            removeFloating();
            return;
        }
        Theme.load(this);
        if (floatingView != null) {
            floatingView.invalidate();
            return;
        }
        int size = dp(56);
        int screenW = getResources().getDisplayMetrics().widthPixels;
        int screenH = getResources().getDisplayMetrics().heightPixels;
        int x = QuickPanel.floatX(this);
        int y = QuickPanel.floatY(this);
        if (x < 0) x = Math.max(0, screenW - size - dp(10));
        if (y < 0) y = Math.max(0, screenH / 2 - size / 2);
        x = Math.max(0, Math.min(x, Math.max(0, screenW - size)));
        y = Math.max(0, Math.min(y, Math.max(0, screenH - size)));
        floatingParams = new WindowManager.LayoutParams(
                size, size,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                PixelFormat.TRANSLUCENT);
        floatingParams.gravity = Gravity.TOP | Gravity.START;
        floatingParams.x = x;
        floatingParams.y = y;
        floatingParams.windowAnimations = 0;
        floatingView = new FloatingButtonView(this);
        floatingView.setContentDescription("ColdTune floating panel button");
        try {
            wm.addView(floatingView, floatingParams);
        } catch (Exception e) {
            floatingView = null;
            floatingParams = null;
            return;
        }
        if (QuickPanel.animationsEnabled(this)) {
            floatingView.setAlpha(0f);
            floatingView.setScaleX(0.7f);
            floatingView.setScaleY(0.7f);
            floatingView.animate().alpha(0.86f).scaleX(1f).scaleY(1f)
                    .setDuration(260).setInterpolator(EASE).start();
        } else {
            floatingView.setAlpha(0.86f);
        }
    }

    private void removeFloating() {
        if (floatingAnimator != null) {
            floatingAnimator.cancel();
            floatingAnimator = null;
        }
        if (floatingView != null && wm != null) {
            try { wm.removeView(floatingView); } catch (Exception ignored) { }
        }
        floatingView = null;
        floatingParams = null;
    }

    /** Snap the floating button to the nearest screen edge. */
    private void snapFloatingToEdge() {
        if (floatingView == null || floatingParams == null || wm == null) return;
        int size = floatingParams.width;
        int screenW = getResources().getDisplayMetrics().widthPixels;
        int screenH = getResources().getDisplayMetrics().heightPixels;
        int targetX = floatingParams.x + size / 2 < screenW / 2
                ? dp(6) : Math.max(dp(6), screenW - size - dp(6));
        floatingParams.y = Math.max(0,
                Math.min(floatingParams.y, Math.max(0, screenH - size)));
        if (!QuickPanel.animationsEnabled(this)) {
            floatingParams.x = targetX;
            try { wm.updateViewLayout(floatingView, floatingParams); }
            catch (Exception ignored) { }
            QuickPanel.saveFloatPos(this, floatingParams.x, floatingParams.y);
            return;
        }
        if (floatingAnimator != null) floatingAnimator.cancel();
        final int fromX = floatingParams.x;
        floatingAnimator = ValueAnimator.ofFloat(0f, 1f);
        floatingAnimator.setDuration(240);
        floatingAnimator.setInterpolator(EASE);
        floatingAnimator.addUpdateListener(a -> {
            if (floatingView == null || floatingParams == null) return;
            float t = (float) a.getAnimatedValue();
            floatingParams.x = Math.round(fromX + (targetX - fromX) * t);
            try { wm.updateViewLayout(floatingView, floatingParams); }
            catch (Exception ignored) { }
        });
        floatingAnimator.addListener(new android.animation.AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(android.animation.Animator a) {
                if (floatingParams != null) {
                    QuickPanel.saveFloatPos(QuickPanelService.this,
                            floatingParams.x, floatingParams.y);
                }
            }
        });
        floatingAnimator.start();
    }

    /**
     * Small Cold Gauge glass circle: tap toggles the panel, drag
     * moves it (snaps to the nearest edge, position remembered),
     * long-press turns the floating button off. Only its own
     * bounds capture touch; the game keeps everything else.
     */
    private class FloatingButtonView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private float downRawX, downRawY;
        private int startX, startY;
        private boolean dragging;
        private boolean longPressed;
        private final Runnable longPress = () -> {
            if (dragging) return;
            longPressed = true;
            QuickPanel.setTriggerFloating(QuickPanelService.this, false);
            MemoryShield.appendLog(QuickPanelService.this,
                    "Panel trigger source=floating action=long-press-off.");
            removeFloating();
            Toast.makeText(QuickPanelService.this,
                    "Floating button off. Turn it back on in Settings.",
                    Toast.LENGTH_LONG).show();
        };

        FloatingButtonView(Context c) { super(c); }

        @Override protected void onDraw(Canvas canvas) {
            float cx = getWidth() / 2f, cy = getHeight() / 2f;
            float r = Math.min(getWidth(), getHeight()) / 2f - dpf(2);
            paint.setStyle(Paint.Style.FILL);
            paint.setShader(new LinearGradient(cx - r, cy - r, cx + r, cy + r,
                    Theme.withAlpha(Theme.card(), 225),
                    Theme.withAlpha(Theme.bgBottom(), 235),
                    Shader.TileMode.CLAMP));
            canvas.drawCircle(cx, cy, r, paint);
            paint.setShader(null);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(dpf(1.6f));
            paint.setColor(Theme.withAlpha(Theme.accent(), 190));
            canvas.drawCircle(cx, cy, r, paint);
            Icons.draw(canvas, Icons.GAUGE, cx, cy, r * 1.25f,
                    Theme.accent(), getResources().getDisplayMetrics().density);
        }

        @Override public boolean onTouchEvent(MotionEvent e) {
            if (floatingParams == null) return false;
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    downRawX = e.getRawX();
                    downRawY = e.getRawY();
                    startX = floatingParams.x;
                    startY = floatingParams.y;
                    dragging = false;
                    longPressed = false;
                    setAlpha(1f);
                    handler.postDelayed(longPress, 550);
                    return true;
                case MotionEvent.ACTION_MOVE: {
                    float dx = e.getRawX() - downRawX;
                    float dy = e.getRawY() - downRawY;
                    if (!dragging && Math.hypot(dx, dy) > dp(8)) {
                        dragging = true;
                        handler.removeCallbacks(longPress);
                    }
                    if (dragging && wm != null) {
                        int screenW = getResources().getDisplayMetrics().widthPixels;
                        int screenH = getResources().getDisplayMetrics().heightPixels;
                        floatingParams.x = Math.max(0, Math.min(
                                startX + Math.round(dx),
                                Math.max(0, screenW - floatingParams.width)));
                        floatingParams.y = Math.max(0, Math.min(
                                startY + Math.round(dy),
                                Math.max(0, screenH - floatingParams.height)));
                        try { wm.updateViewLayout(this, floatingParams); }
                        catch (Exception ignored) { }
                    }
                    return true;
                }
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    handler.removeCallbacks(longPress);
                    setAlpha(0.86f);
                    if (longPressed) return true;
                    if (dragging) {
                        snapFloatingToEdge();
                    } else if (e.getActionMasked() == MotionEvent.ACTION_UP) {
                        reviveGuard("floating button press");
                        togglePanel("floating");
                    }
                    dragging = false;
                    return true;
                default:
                    return false;
            }
        }
    }

    // ---------- panel UI ----------

    private int dp(float v) {
        return Math.max(1, Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics())));
    }

    private float dpf(float v) {
        return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v,
                getResources().getDisplayMetrics());
    }

    private GradientDrawable glass(float radiusDp, int strokeColor, float strokeDp,
                                   int topColor, int bottomColor) {
        GradientDrawable d = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR, new int[]{topColor, bottomColor});
        d.setCornerRadius(dpf(radiusDp));
        if (strokeDp > 0) d.setStroke(dp(strokeDp), strokeColor);
        return d;
    }

    private TextView text(String s, float size, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_DIP, size);
        t.setTextColor(color);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        t.setIncludeFontPadding(false);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    /** No Android focus rectangle: the gliding cyan ring is the focus. */
    private void focusPanelView(View v) {
        if (v == null) return;
        selectedPanelView = v;
        v.requestFocus();
    }

    private View panelSelectedOrFocus() {
        View sel = selectedPanelView;
        if (sel != null && sel.isShown()) return sel;
        return rootView != null ? rootView.findFocus() : null;
    }

    private void makeFocusable(View v, float cornerRadiusDp) {
        v.setFocusable(true);
        v.setClickable(true);
        v.setDefaultFocusHighlightEnabled(false);
        v.setStateListAnimator(null);
        v.setOnTouchListener((view, ev) -> {
            if (ev.getAction() == MotionEvent.ACTION_DOWN) {
                selectedPanelView = view;
            }
            return false;
        });
        v.setOnFocusChangeListener((view, hasFocus) -> {
            if (hasFocus) {
                selectedPanelView = view;
                if (ring != null) ring.moveTo(view, cornerRadiusDp);
            }
        });
    }

    private class PanelRoot extends FrameLayout {
        PanelRoot(Context c) { super(c); }
        @Override public boolean dispatchKeyEvent(KeyEvent event) {
            if (event.getAction() == KeyEvent.ACTION_DOWN
                    && event.getRepeatCount() == 0) {
                int code = event.getKeyCode();
                if (code == KeyEvent.KEYCODE_BACK
                        || code == KeyEvent.KEYCODE_BUTTON_B) {
                    if (fanOpen) closeFanMenu();
                    else if (paletteOpen) closePalette();
                    else closePanel();
                    return true;
                }
                if (code == KeyEvent.KEYCODE_DPAD_LEFT
                        || code == KeyEvent.KEYCODE_DPAD_RIGHT) {
                    View f = panelSelectedOrFocus();
                    boolean right = code == KeyEvent.KEYCODE_DPAD_RIGHT;
                    if (f instanceof SeekBar) {
                        if (f instanceof IconSlider && ((IconSlider) f).locked) return true;
                        SeekBar bar = (SeekBar) f;
                        int step = bar.getMax() > 100 ? 10 : 5;
                        bar.setProgress(Math.max(0, Math.min(bar.getMax(),
                                bar.getProgress() + (right ? step : -step))));
                        return true;
                    }
                }
                if (code == KeyEvent.KEYCODE_BUTTON_A) {
                    View f = panelSelectedOrFocus();
                    if (f != null && f.isClickable() && (!(f instanceof SeekBar)
                            || (f instanceof IconSlider && ((IconSlider) f).locked))) {
                        f.performClick();
                        return true;
                    }
                }
            }
            return super.dispatchKeyEvent(event);
        }
    }

    /** One shared focus ring that glides and resizes between elements. */
    private class RingView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private float radius = dpf(16);
        private ValueAnimator anim;
        private boolean shown;

        RingView(Context c) {
            super(c);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(dpf(3f));
            paint.setColor(Theme.accent());
            paint.setShadowLayer(dpf(8), 0, 0, Theme.withAlpha(Theme.accent(), 160));
            setLayerType(LAYER_TYPE_SOFTWARE, null); // shadow needs software
            // Panel carries 20dp elevation; ring must outrank it or
            // Android draws the panel over the ring (same bug as
            // Settings sheet 18dp vs ring 0 in MainActivity).
            setElevation(dpf(64));
            setTranslationZ(dpf(64));
            setAlpha(1f);
            setVisibility(INVISIBLE);
        }

        void moveTo(View target, float cornerRadiusDp) {
            if (rootView == null || target.getWidth() == 0) return;
            int[] rootLoc = new int[2];
            int[] loc = new int[2];
            rootView.getLocationOnScreen(rootLoc);
            target.getLocationOnScreen(loc);
            float pad = dpf(3);
            RectF to = new RectF(loc[0] - rootLoc[0] - pad, loc[1] - rootLoc[1] - pad,
                    loc[0] - rootLoc[0] + target.getWidth() + pad,
                    loc[1] - rootLoc[1] + target.getHeight() + pad);
            float toRadius = dpf(cornerRadiusDp) + pad;
            if (anim != null) anim.cancel();
            if (!shown || !QuickPanel.animationsEnabled(QuickPanelService.this)) {
                rect.set(to);
                radius = toRadius;
                shown = true;
                setVisibility(VISIBLE);
                invalidate();
                return;
            }
            RectF from = new RectF(rect);
            float fromRadius = radius;
            anim = ValueAnimator.ofFloat(0f, 1f);
            anim.setDuration(320);
            anim.setInterpolator(EASE);
            anim.addUpdateListener(a -> {
                float t = (float) a.getAnimatedValue();
                rect.left = from.left + (to.left - from.left) * t;
                rect.top = from.top + (to.top - from.top) * t;
                rect.right = from.right + (to.right - from.right) * t;
                rect.bottom = from.bottom + (to.bottom - from.bottom) * t;
                radius = fromRadius + (toRadius - fromRadius) * t;
                invalidate();
            });
            setVisibility(VISIBLE);
            anim.start();
        }

        @Override protected void onDraw(Canvas canvas) {
            if (shown) canvas.drawRoundRect(rect, radius, radius, paint);
        }
    }

    private TextView sectionLabel(String label) {
        TextView t = text(label, 11, Theme.accent(), true);
        t.setLetterSpacing(0.14f);
        t.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(14));
        lp.topMargin = dp(6);
        lp.bottomMargin = dp(4);
        t.setLayoutParams(lp);
        return t;
    }

    /**
     * No scrollbar may ever draw in the quick panel (Kenjiro saw it
     * on open, 2026-12-28). Applied recursively to the whole panel
     * tree: bars disabled both axes, fading off so nothing flashes
     * during the entrance animation, thumb/track transparent as
     * belt and braces, and overscroll glow never. Scrolling itself
     * still works by touch/D-pad if content ever overflows.
     */
    private void disableScrollBars(View v) {
        v.setVerticalScrollBarEnabled(false);
        v.setHorizontalScrollBarEnabled(false);
        v.setScrollbarFadingEnabled(false);
        v.setScrollBarStyle(View.SCROLLBARS_INSIDE_OVERLAY);
        v.setOverScrollMode(View.OVER_SCROLL_NEVER);
        ColorDrawable clear = new ColorDrawable(Color.TRANSPARENT);
        v.setVerticalScrollbarThumbDrawable(clear);
        v.setVerticalScrollbarTrackDrawable(clear);
        v.setHorizontalScrollbarThumbDrawable(clear);
        v.setHorizontalScrollbarTrackDrawable(clear);
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) {
                disableScrollBars(g.getChildAt(i));
            }
        }
    }

    private void buildPanel() {
        rootView = new PanelRoot(this);
        View scrim = new View(this);
        scrimView = scrim;
        scrim.setBackgroundColor(Color.argb(120, 2, 6, 20));
        scrim.setOnClickListener(v -> closePanel());
        rootView.addView(scrim, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        panelView = new LinearLayout(this);
        panelView.setOrientation(LinearLayout.VERTICAL);
        panelView.setPadding(dp(16), dp(8), dp(16), dp(6));
        panelView.setClickable(true);
        panelView.setBackground(glass(24, Theme.withAlpha(Theme.cardLine(), 170), 1f,
                Theme.bgTop(), Theme.bgBottom()));
        panelView.setElevation(dpf(20));
        FrameLayout.LayoutParams panelLp = new FrameLayout.LayoutParams(
                dp(400), ViewGroup.LayoutParams.MATCH_PARENT, Gravity.START);
        panelLp.leftMargin = dp(12);
        panelLp.topMargin = dp(8);
        panelLp.bottomMargin = dp(8);
        rootView.addView(panelView, panelLp);

        // Fixed-size stack: main, Fan and LED views overlap at the exact
        // same bounds. As weighted LinearLayout siblings they split the
        // panel height 50/50 during the crossfade, so the submenu first
        // appeared in the bottom half and then jumped up (the hiccup).
        FrameLayout stack = new FrameLayout(this);
        panelView.addView(stack, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        ScrollView scroll = new ScrollView(this);
        mainScroll = scroll;
        scroll.setFillViewport(true);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(content, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        stack.addView(scroll, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Header: logo + clock/battery
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        SpannableString logo = new SpannableString("ColdTune");
        logo.setSpan(new ForegroundColorSpan(Theme.accent()), 4, 8,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        TextView logoView = text("", 17, Theme.text(), true);
        logoView.setText(logo);
        head.addView(logoView, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        head.addView(new Icons.IconView(this, Icons.CLOCK, Theme.muted()),
                new LinearLayout.LayoutParams(dp(18), dp(18)));
        headerClockView = text("", 13, Theme.muted(), true);
        headerClockView.setPadding(dp(5), 0, dp(10), 0);
        head.addView(headerClockView);
        head.addView(new Icons.IconView(this, Icons.BATTERY, Theme.accent()),
                new LinearLayout.LayoutParams(dp(24), dp(18)));
        headerBatteryView = text("", 13, Theme.muted(), true);
        headerBatteryView.setPadding(dp(5), 0, 0, 0);
        head.addView(headerBatteryView);
        content.addView(head, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(26)));

        // Hero card: big temp left, meta right
        LinearLayout hero = new LinearLayout(this);
        hero.setOrientation(LinearLayout.HORIZONTAL);
        hero.setGravity(Gravity.CENTER_VERTICAL);
        hero.setPadding(dp(14), dp(8), dp(14), dp(8));
        hero.setBackground(glass(18, Color.argb(45, 255, 255, 255), 1f,
                Color.argb(26, 255, 255, 255), Color.argb(16, 255, 255, 255)));
        LinearLayout tempBlock = new LinearLayout(this);
        tempBlock.setOrientation(LinearLayout.VERTICAL);
        bigTempView = text("—°C", 30, Theme.text(), true);
        tempBlock.addView(bigTempView);
        tempLabelView = text("CPU live", 11, Theme.muted(), false);
        tempBlock.addView(tempLabelView);
        hero.addView(tempBlock);
        LinearLayout fpsBlock = new LinearLayout(this);
        fpsBlock.setOrientation(LinearLayout.VERTICAL);
        fpsBlock.setGravity(Gravity.CENTER);
        fpsView = text("— FPS", 24, Theme.accent(), true);
        fpsBlock.addView(fpsView);
        // RAM restored as one quiet line under FPS: drawn memory
        // icon + used/total GB + percent, no extra words.
        LinearLayout ramRow = new LinearLayout(this);
        ramRow.setOrientation(LinearLayout.HORIZONTAL);
        ramRow.setGravity(Gravity.CENTER_VERTICAL);
        ramRow.setContentDescription("RAM usage");
        Icons.IconView ramIcon = new Icons.IconView(this, Icons.MEMORY,
                Theme.accent2());
        LinearLayout.LayoutParams ramIconLp =
                new LinearLayout.LayoutParams(dp(17), dp(17));
        ramIconLp.rightMargin = dp(4);
        ramRow.addView(ramIcon, ramIconLp);
        heroRamView = text(RamClear.ramLine(), 12, Theme.text(), true);
        heroRamView.setSingleLine(true);
        ramRow.addView(heroRamView);
        fpsBlock.addView(ramRow);
        LinearLayout.LayoutParams fpsLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        fpsLp.leftMargin = dp(16);
        hero.addView(fpsBlock, fpsLp);
        LinearLayout metaBlock = new LinearLayout(this);
        metaBlock.setOrientation(LinearLayout.VERTICAL);
        metaBlock.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        heroMetaView = text("", 15, Theme.accent(), true);
        heroMetaView.setSingleLine(true);
        heroMetaView.setGravity(Gravity.END);
        metaBlock.addView(heroMetaView);
        heroDotsView = new Icons.StepDotsView(this, Theme.accent(),
                Theme.accent2(), Theme.muted());
        heroDotsView.setVisibility(View.GONE);
        LinearLayout.LayoutParams dotsLp = new LinearLayout.LayoutParams(dp(112), dp(20));
        dotsLp.topMargin = dp(2);
        dotsLp.gravity = Gravity.END;
        metaBlock.addView(heroDotsView, dotsLp);
        LinearLayout.LayoutParams metaLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        metaLp.leftMargin = dp(12);
        hero.addView(metaBlock, metaLp);
        LinearLayout.LayoutParams heroLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(66));
        heroLp.topMargin = dp(6);
        content.addView(hero, heroLp);

        content.addView(sectionLabel("MODE"));
        String[] subs = {"Coolest", "Everyday balance",
                "Fastest manual", "No limits"};
        for (int r = 0; r < 2; r++) {
            LinearLayout gridRow = new LinearLayout(this);
            gridRow.setOrientation(LinearLayout.HORIZONTAL);
            for (int c = 0; c < 2; c++) {
                int mode = r * 2 + c;
                LinearLayout card = buildModeCard(mode, subs[mode]);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        0, dp(46), 1f);
                if (c > 0) lp.leftMargin = dp(8);
                gridRow.addView(card, lp);
            }
            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(46));
            if (r > 0) rowLp.topMargin = dp(6);
            content.addView(gridRow, rowLp);
        }

        LinearLayout autoCard = buildModeCard(TuneEngine.MODE_AUTO,
                "Target " + AutoFps.target(this) + " FPS");
        LinearLayout.LayoutParams autoLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(46));
        autoLp.topMargin = dp(6);
        content.addView(autoCard, autoLp);

        content.addView(buildFanMenuRow());
        content.addView(buildLedMenuRow());

        LinearLayout sliders = new LinearLayout(this);
        sliders.setOrientation(LinearLayout.HORIZONTAL);
        sliders.setGravity(Gravity.TOP);
        View bright = buildBrightness();
        sliders.addView(bright, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        View vol = buildVolume();
        LinearLayout.LayoutParams volLp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        volLp.leftMargin = dp(14);
        sliders.addView(vol, volLp);
        LinearLayout.LayoutParams slidersLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(38));
        slidersLp.topMargin = dp(6);
        content.addView(sliders, slidersLp);

        // Four compact actions, icon over label, same 42dp row:
        // Screenshot / Clear RAM / FPS HUD toggle / Open app.
        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.addView(compactActionButton(Icons.CAMERA, "Screenshot",
                v -> takeScreenshot()),
                new LinearLayout.LayoutParams(0, dp(42), 1f));
        LinearLayout.LayoutParams ramLp = new LinearLayout.LayoutParams(0, dp(42), 1f);
        ramLp.leftMargin = dp(6);
        View ramBtn = compactActionButton(Icons.BROOM, "Clear RAM",
                v -> clearRam(v));
        actions.addView(ramBtn, ramLp);
        LinearLayout.LayoutParams hudLp = new LinearLayout.LayoutParams(0, dp(42), 1f);
        hudLp.leftMargin = dp(6);
        hudButton = compactActionButton(Icons.HUD, "FPS HUD",
                v -> toggleFpsHud());
        hudButtonIcon = (Icons.IconView) hudButton.getChildAt(0);
        hudButtonLabel = (TextView) hudButton.getChildAt(1);
        actions.addView(hudButton, hudLp);
        refreshHudButton();
        LinearLayout.LayoutParams openLp = new LinearLayout.LayoutParams(0, dp(42), 1f);
        openLp.leftMargin = dp(6);
        actions.addView(compactActionButton(Icons.GRID, "Open app",
                v -> openApp()), openLp);
        LinearLayout.LayoutParams actionsLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(42));
        actionsLp.topMargin = dp(4);
        content.addView(actions, actionsLp);

        // Status + footer share one fixed row: status left, hint right.
        LinearLayout footRow = new LinearLayout(this);
        footRow.setOrientation(LinearLayout.HORIZONTAL);
        footRow.setGravity(Gravity.CENTER_VERTICAL);
        statusView = text("", 12, Theme.muted(), true);
        statusView.setGravity(Gravity.CENTER_VERTICAL);
        footRow.addView(statusView, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        TextView hint = text(QuickPanel.triggerSummary(this) + " · B close", 11, Theme.muted(), false);
        hint.setGravity(Gravity.CENTER_VERTICAL | Gravity.END);
        footRow.addView(hint, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT));
        LinearLayout.LayoutParams footLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(20));
        footLp.topMargin = dp(2);
        content.addView(footRow, footLp);

        paletteView = buildPalette();
        paletteView.setVisibility(View.GONE);
        stack.addView(paletteView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        fanView = buildFanMenu();
        fanView.setVisibility(View.GONE);
        stack.addView(fanView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Keep hero/action view references alive while panel is open;
        // nulling them here made updateStats() return immediately and
        // left the temperature placeholder forever (Kenjiro 2026-12-28).
        panelSections.clear();
        for (int i = 0; i < content.getChildCount(); i++) {
            panelSections.add(content.getChildAt(i));
        }
        ring = new RingView(this);
        rootView.addView(ring, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        // Whole tree, every open: main ScrollView, Fan/LED submenus
        // and any nested view lose their bars before first draw.
        // Content budget is 504dp (head 26 + hero 72 + label 24 +
        // grid 98 + Auto 52 + Fan 60 + LED 60 + sliders 44 +
        // actions 46 + footer 22), inside the panel interior, so
        // no control needs scrolling to be reached.
        disableScrollBars(rootView);
    }

    private View actionButton(String label, View.OnClickListener click) {
        return actionButton(-1, label, click);
    }

    private View actionButton(int iconType, String label,
                              View.OnClickListener click) {
        LinearLayout b = new LinearLayout(this);
        b.setOrientation(LinearLayout.HORIZONTAL);
        b.setGravity(Gravity.CENTER);
        if (iconType >= 0) {
            Icons.IconView icon = new Icons.IconView(this, iconType, Theme.accent());
            LinearLayout.LayoutParams iconLp =
                    new LinearLayout.LayoutParams(dp(20), dp(20));
            iconLp.rightMargin = dp(6);
            b.addView(icon, iconLp);
        }
        b.addView(text(label, 13, Theme.text(), true));
        b.setBackground(glass(14, Color.argb(50, 255, 255, 255), 1f,
                Color.argb(30, 255, 255, 255), Color.argb(18, 255, 255, 255)));
        makeFocusable(b, 14f);
        b.setOnClickListener(click);
        b.setOnTouchListener((v, e) -> {
            if (QuickPanel.animationsEnabled(this)) {
                if (e.getAction() == android.view.MotionEvent.ACTION_DOWN) {
                    v.animate().scaleX(0.97f).scaleY(0.97f).alpha(0.85f)
                            .setDuration(120).setInterpolator(EASE).start();
                } else if (e.getAction() == android.view.MotionEvent.ACTION_UP
                        || e.getAction() == android.view.MotionEvent.ACTION_CANCEL) {
                    v.animate().scaleX(1f).scaleY(1f).alpha(1f)
                            .setDuration(220).setInterpolator(EASE).start();
                }
            }
            return false;
        });
        return b;
    }

    /** Icon-over-label action for the 4-button panel row. */
    private LinearLayout compactActionButton(int iconType, String label,
                                             View.OnClickListener click) {
        LinearLayout b = new LinearLayout(this);
        b.setOrientation(LinearLayout.VERTICAL);
        b.setGravity(Gravity.CENTER);
        b.setPadding(dp(2), dp(3), dp(2), dp(3));
        Icons.IconView icon = new Icons.IconView(this, iconType, Theme.accent());
        b.addView(icon, new LinearLayout.LayoutParams(dp(19), dp(19)));
        TextView labelView = text(label, 11, Theme.text(), true);
        labelView.setGravity(Gravity.CENTER);
        b.addView(labelView);
        b.setBackground(glass(14, Color.argb(50, 255, 255, 255), 1f,
                Color.argb(30, 255, 255, 255), Color.argb(18, 255, 255, 255)));
        b.setContentDescription(label);
        makeFocusable(b, 14f);
        b.setOnClickListener(click);
        b.setOnTouchListener((v, e) -> {
            if (QuickPanel.animationsEnabled(this)) {
                if (e.getAction() == android.view.MotionEvent.ACTION_DOWN) {
                    v.animate().scaleX(0.96f).scaleY(0.96f).alpha(0.85f)
                            .setDuration(120).setInterpolator(EASE).start();
                } else if (e.getAction() == android.view.MotionEvent.ACTION_UP
                        || e.getAction() == android.view.MotionEvent.ACTION_CANCEL) {
                    v.animate().scaleX(1f).scaleY(1f).alpha(1f)
                            .setDuration(220).setInterpolator(EASE).start();
                }
            }
            return false;
        });
        return b;
    }

    /** Lit accent when the FPS HUD is on, quiet glass when off. */
    private void refreshHudButton() {
        if (hudButton == null) return;
        boolean on = FpsMeter.hudEnabled(this);
        hudButton.setBackground(on
                ? glass(14, Theme.withAlpha(Theme.accent(), 190), 1.2f,
                        Theme.withAlpha(Theme.accent(), 72),
                        Theme.withAlpha(Theme.accent2(), 46))
                : glass(14, Color.argb(50, 255, 255, 255), 1f,
                        Color.argb(30, 255, 255, 255),
                        Color.argb(18, 255, 255, 255)));
        if (hudButtonIcon != null) {
            hudButtonIcon.setTint(on ? Theme.accent() : Theme.muted());
        }
        if (hudButtonLabel != null) {
            hudButtonLabel.setTextColor(on ? Theme.text() : Theme.muted());
        }
        hudButton.setContentDescription(
                "FPS HUD, " + (on ? "on" : "off"));
        hudButton.setSelected(on);
    }

    /**
     * FPS HUD on/off without leaving the game. Same preference and
     * service as Settings, so both stay in sync. The panel stays
     * open; FpsHudService waits to add its window until the panel
     * closes, so the HUD never covers the panel itself.
     */
    private void toggleFpsHud() {
        boolean on = !FpsMeter.hudEnabled(this);
        if (on && !QuickPanel.hasOverlay(this)) {
            // Defensive: the panel normally cannot open without
            // overlay permission. Route to the system grant screen.
            setStatus("Grant overlay permission for the FPS HUD.",
                    Theme.danger());
            closePanelNow();
            try {
                Intent i = new Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:" + getPackageName()));
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(i);
            } catch (Exception ignored) { }
            return;
        }
        FpsMeter.setHudEnabled(this, on);
        if (on) FpsHudService.start(this);
        else FpsHudService.stop(this);
        refreshHudButton();
        if (hudButton != null && QuickPanel.animationsEnabled(this)) {
            hudButton.animate().scaleX(1.05f).scaleY(1.05f)
                    .setDuration(150).setInterpolator(EASE)
                    .withEndAction(() -> hudButton.animate()
                            .scaleX(1f).scaleY(1f).setDuration(220)
                            .setInterpolator(EASE).start())
                    .start();
        }
        setStatus(on ? "FPS HUD on." : "FPS HUD off.", Theme.accent());
    }

    /**
     * RAM Clear: measure MemAvailable, force-stop every live user
     * app except ColdTune, the app currently in front, launchers
     * and system essentials (verified by process listing), then
     * measure again and report the honest measured delta.
     */
    private void clearRam(View btn) {
        if (ramBusy) return;
        ramBusy = true;
        final long beforeKb = RamClear.availKb();
        setStatus("Clearing RAM…", Theme.muted());
        if (heroRamView != null && QuickPanel.animationsEnabled(this)) {
            heroRamView.animate().alpha(0.35f).setDuration(220)
                    .setInterpolator(EASE).start();
        }
        new Thread(() -> {
            RamClear.Result res = RamClear.clearBackground(this,
                    currentForegroundPackage());
            handler.postDelayed(() -> {
                long afterKb = RamClear.availKb();
                ramBusy = false;
                lastRam = RamClear.ramLine();
                if (heroRamView != null) {
                    heroRamView.animate().alpha(1f).setDuration(340)
                            .setInterpolator(EASE).start();
                }
                updateHeroMeta(null, lastRam);
                setStatus(RamClear.resultLine(beforeKb, afterKb, res),
                        Theme.accent());
                if (btn != null && QuickPanel.animationsEnabled(this)) {
                    btn.animate().scaleX(1.04f).scaleY(1.04f)
                            .setDuration(150).setInterpolator(EASE)
                            .withEndAction(() -> btn.animate()
                                    .scaleX(1f).scaleY(1f).setDuration(220)
                                    .setInterpolator(EASE).start())
                            .start();
                }
            }, 800);
        }).start();
    }

    private void takeScreenshot() {
        closePanelNow();
        handler.postDelayed(() -> {
            try {
                performGlobalAction(GLOBAL_ACTION_TAKE_SCREENSHOT);
            } catch (Exception ignored) { }
        }, 450);
    }

    private void openApp() {
        closePanelNow();
        try {
            Intent i = new Intent(this, MainActivity.class);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                    | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            startActivity(i);
        } catch (Exception ignored) { }
    }

    private LinearLayout buildModeCard(final int mode, String subtitle) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setPadding(dp(14), dp(6), dp(12), dp(6));
        makeFocusable(card, 16f);
        card.setOnClickListener(v -> applyFromPanel(mode));
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        Icons.IconView modeIcon = new Icons.IconView(this,
                Icons.MODE_ICON_TYPES[mode], Theme.muted());
        LinearLayout.LayoutParams modeIconLp =
                new LinearLayout.LayoutParams(dp(22), dp(22));
        modeIconLp.rightMargin = dp(7);
        top.addView(modeIcon, modeIconLp);
        modeIconViews[mode] = modeIcon;
        TextView name = text(ModeController.modeName(mode), 15, Theme.text(), true);
        top.addView(name, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Icons.IconView check = new Icons.IconView(this, Icons.CHECK, Theme.accent());
        check.setVisibility(View.INVISIBLE);
        top.addView(check, new LinearLayout.LayoutParams(dp(20), dp(20)));
        checkViews[mode] = check;
        card.addView(top);
        TextView subView = text(subtitle, 11, Theme.muted(), false);
        if (mode == TuneEngine.MODE_AUTO) {
            autoCardSub = subView;
            card.setOnLongClickListener(v -> {
                int t = AutoFps.cycleTarget(this);
                refreshAutoCardSub();
                setStatus("Auto target: " + t + " FPS.", Theme.accent());
                return true;
            });
        }
        card.addView(subView);
        modeRows[mode] = card;
        refreshRow(mode);
        return card;
    }

    private void refreshRow(int mode) {
        LinearLayout row = modeRows[mode];
        if (row == null) return;
        boolean isActive = mode == activeMode;
        row.setBackground(glass(16,
                isActive ? Theme.withAlpha(Theme.accent(), 230) : Color.argb(40, 255, 255, 255),
                isActive ? 1.6f : 1f,
                isActive ? Theme.withAlpha(Theme.accent(), 64) : Color.argb(22, 255, 255, 255),
                isActive ? Theme.withAlpha(Theme.accent2(), 40) : Color.argb(14, 255, 255, 255)));
        Icons.IconView check = checkViews[mode];
        check.setVisibility(isActive ? View.VISIBLE : View.INVISIBLE);
        if (modeIconViews[mode] != null) {
            modeIconViews[mode].setTint(isActive ? Theme.accent() : Theme.muted());
        }
    }

    private void refreshAutoCardSub() {
        if (autoCardSub != null) autoCardSub.setText("Target "
                + AutoFps.target(this) + " FPS");
    }

    private void refreshAllRows() {
        for (int i = 0; i < 5; i++) refreshRow(i);
        refreshAutoCardSub();
        if (activeMode != prevActiveMode) {
            boolean first = prevActiveMode == -2;
            prevActiveMode = activeMode;
            if (!first && activeMode >= 0 && modeRows[activeMode] != null
                    && QuickPanel.animationsEnabled(this)) {
                View card = modeRows[activeMode];
                card.setScaleX(1f); card.setScaleY(1f);
                card.animate().scaleX(1.03f).scaleY(1.03f).setDuration(160)
                        .setInterpolator(EASE)
                        .withEndAction(() -> card.animate().scaleX(1f).scaleY(1f)
                                .setDuration(240).setInterpolator(EASE).start())
                        .start();
                View check = checkViews[activeMode];
                if (check != null) {
                    check.setScaleX(0.4f); check.setScaleY(0.4f);
                    check.animate().scaleX(1.25f).scaleY(1.25f).setDuration(180)
                            .setInterpolator(EASE)
                            .withEndAction(() -> check.animate().scaleX(1f).scaleY(1f)
                                    .setDuration(180).setInterpolator(EASE).start())
                            .start();
                }
                if (bigTempView != null) {
                    bigTempView.animate().scaleX(1.07f).scaleY(1.07f).setDuration(170)
                            .setInterpolator(EASE)
                            .withEndAction(() -> bigTempView.animate()
                                    .scaleX(1f).scaleY(1f).setDuration(260)
                                    .setInterpolator(EASE).start())
                            .start();
                }
            }
        }
        updateHeroMeta(null, null);
    }

    private void startFps() {
        if (fpsRunning) return;
        fpsRunning = true;
        fpsThread = new Thread(() -> {
            fpsMeter = FpsMeter.acquire(this, "panel");
            while (fpsRunning && panelOpen) {
                FpsMeter.Snapshot snap = fpsMeter.sample();
                handler.post(() -> {
                    if (!panelOpen || fpsView == null) return;
                    if (snap.displayFps > 0) {
                        // Same snapshot/displayFps as the HUD.
                        fpsView.setText(String.format(Locale.US, "%.0f FPS", snap.displayFps));
                    } else {
                        fpsView.setText("— FPS");
                    }
                });
                try { Thread.sleep(1000); } catch (InterruptedException e) { break; }
            }
            if (fpsMeter != null) { FpsMeter.release("panel"); fpsMeter = null; }
        }, "panel-fps");
        fpsThread.setDaemon(true);
        fpsThread.start();
    }

    private void stopFps() {
        fpsRunning = false;
        if (fpsThread != null) fpsThread.interrupt();
    }

    private void updateHeroMeta(String watts, String ram) {
        if (heroMetaView == null) return;
        // No sentences: mode name, RAM line under FPS, and for Auto
        // the same 8 dots as the HUD. Reasons/caps live in Copy
        // report only.
        if (ram != null && heroRamView != null
                && !ram.equals(heroRamView.getText().toString())) {
            heroRamView.setText(ram);
        }
        boolean auto = activeMode == TuneEngine.MODE_AUTO;
        String modeLine = auto ? "Auto"
                : ModeController.restoringDesiredMode >= 0
                ? "Restoring " + ModeController.modeName(
                        ModeController.restoringDesiredMode) + "…"
                : activeMode >= 0
                ? ModeController.modeName(activeMode)
                : "Stock";
        if (!modeLine.equals(lastModeLine)) {
            boolean first = lastModeLine.isEmpty();
            lastModeLine = modeLine;
            if (!first && QuickPanel.animationsEnabled(this)) {
                heroMetaView.setAlpha(0.25f);
                heroMetaView.setTranslationY(dpf(5));
                heroMetaView.animate().alpha(1f).translationY(0f).setDuration(340)
                        .setInterpolator(EASE).start();
            }
        }
        heroMetaView.setText(modeLine);
        if (heroDotsView != null) {
            heroDotsView.setVisibility(auto ? View.VISIBLE : View.GONE);
            if (auto) {
                heroDotsView.setStep(AutoFps.step, Theme.accent(),
                        Theme.accent2(), Theme.muted());
                if (AutoFps.lastChangeAtMs != heroDotsChangeAtMs) {
                    boolean first = heroDotsChangeAtMs < 0;
                    heroDotsChangeAtMs = AutoFps.lastChangeAtMs;
                    if (!first && QuickPanel.animationsEnabled(this)) {
                        heroDotsView.pulse();
                    }
                }
            }
        }
    }

    private String lastWatts = "— W";
    private String lastRam = "—";

    private String ramLine() {
        return RamClear.ramLine();
    }

    private long parseKb(String line) {
        try {
            return Long.parseLong(line.replaceAll("[^0-9]", ""));
        } catch (Exception e) {
            return -1;
        }
    }

    // ---------- fan: one menu row, submenu on tap ----------

    private int readFanMode() {
        try {
            return Settings.System.getInt(getContentResolver(), "fan_mode", -1);
        } catch (Exception e) {
            return -1;
        }
    }

    /** Single menu row: icon + title left, current value + chevron right. */
    private View menuRow(int iconType, String title, TextView valueView,
                         Runnable open) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(16), 0, dp(14), 0);
        row.setBackground(glass(18, Color.argb(46, 255, 255, 255), 1f,
                Color.argb(28, 255, 255, 255), Color.argb(16, 255, 255, 255)));
        makeFocusable(row, 18f);
        row.setOnClickListener(v -> open.run());
        row.setOnTouchListener((v, e) -> {
            if (QuickPanel.animationsEnabled(this)) {
                if (e.getAction() == android.view.MotionEvent.ACTION_DOWN) {
                    v.animate().scaleX(0.985f).scaleY(0.97f).alpha(0.88f)
                            .setDuration(120).setInterpolator(EASE).start();
                } else if (e.getAction() == android.view.MotionEvent.ACTION_UP
                        || e.getAction() == android.view.MotionEvent.ACTION_CANCEL) {
                    v.animate().scaleX(1f).scaleY(1f).alpha(1f)
                            .setDuration(220).setInterpolator(EASE).start();
                }
            }
            return false;
        });
        Icons.IconView rowIcon = new Icons.IconView(this, iconType, Theme.accent());
        LinearLayout.LayoutParams rowIconLp =
                new LinearLayout.LayoutParams(dp(26), dp(26));
        rowIconLp.rightMargin = dp(10);
        row.addView(rowIcon, rowIconLp);
        TextView titleView = text(title, 15, Theme.text(), true);
        row.addView(titleView, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        valueView.setTextColor(Theme.accent());
        row.addView(valueView);
        Icons.IconView chevron = new Icons.IconView(this, Icons.CHEVRON, Theme.muted());
        LinearLayout.LayoutParams chevLp =
                new LinearLayout.LayoutParams(dp(20), dp(20));
        chevLp.leftMargin = dp(6);
        row.addView(chevron, chevLp);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(52));
        lp.topMargin = dp(8);
        row.setLayoutParams(lp);
        return row;
    }

    private LinearLayout backButton() {
        LinearLayout back = new LinearLayout(this);
        back.setOrientation(LinearLayout.HORIZONTAL);
        back.setGravity(Gravity.CENTER);
        back.setPadding(dp(12), 0, dp(14), 0);
        back.setBackground(glass(12, Color.argb(50, 255, 255, 255), 1f,
                Color.argb(30, 255, 255, 255), Color.argb(18, 255, 255, 255)));
        Icons.IconView backIcon = new Icons.IconView(this, Icons.BACK, Theme.accent());
        LinearLayout.LayoutParams backIconLp =
                new LinearLayout.LayoutParams(dp(18), dp(18));
        backIconLp.rightMargin = dp(4);
        back.addView(backIcon, backIconLp);
        back.addView(text("Back", 14, Theme.accent(), true));
        makeFocusable(back, 12f);
        return back;
    }

    private View buildFanMenuRow() {
        fanRowValue = text("—", 14, Theme.accent(), true);
        fanMenuRow = menuRow(Icons.FAN, "Fan", fanRowValue, this::openFanMenu);
        refreshFan();
        return fanMenuRow;
    }

    private LinearLayout buildFanMenu() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout back = backButton();
        back.setOnClickListener(v -> closeFanMenu());
        head.addView(back, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(36)));
        fanTitleIcon = new Icons.IconView(this, Icons.FAN, Theme.accent());
        LinearLayout.LayoutParams fanIconLp =
                new LinearLayout.LayoutParams(dp(28), dp(28));
        fanIconLp.leftMargin = dp(12);
        fanIconLp.rightMargin = dp(8);
        head.addView(fanTitleIcon, fanIconLp);
        TextView title = text("Fan", 17, Theme.text(), true);
        head.addView(title, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(head, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(44)));

        String[] subs = {"Lowest fan noise", "Automatic balance", "Maximum cooling"};
        for (int i = 0; i < 3; i++) {
            final int idx = i;
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(18), dp(8), dp(14), dp(8));
            makeFocusable(row, 20f);
            row.setOnClickListener(v -> applyFan(idx));
            LinearLayout labels = new LinearLayout(this);
            labels.setOrientation(LinearLayout.VERTICAL);
            labels.addView(text(FAN_NAMES[i], 17, Theme.text(), true));
            labels.addView(text(subs[i], 12, Theme.muted(), false));
            row.addView(labels, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            Icons.IconView check = new Icons.IconView(this, Icons.CHECK, Theme.accent());
            check.setVisibility(View.INVISIBLE);
            row.addView(check, new LinearLayout.LayoutParams(dp(26), dp(26)));
            fanRows[i] = row;
            fanChecks[i] = check;
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(64));
            lp.topMargin = dp(10);
            root.addView(row, lp);
        }
        TextView foot = text(QuickPanel.triggerSummary(this) + " close panel · B back", 11, Theme.muted(), false);
        foot.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams footLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(20));
        footLp.topMargin = dp(14);
        root.addView(foot, footLp);
        refreshFan();
        return root;
    }


    /**
     * Swap panel views in place: both already occupy the full fixed stack
     * bounds, so nothing resizes. The incoming view is prepared (alpha /
     * small rise) BEFORE it becomes visible, then the animator starts on
     * the next frame — no full-alpha flash, no content-below jump, no
     * scroll reset. Generation guard makes rapid open/close safe.
     */
    private void swapViews(View incoming, View outgoing, boolean cascade) {
        final int gen = ++swapGeneration;
        boolean animate = QuickPanel.animationsEnabled(this);
        incoming.animate().cancel();
        outgoing.animate().cancel();
        if (incoming instanceof ViewGroup && cascade) {
            ViewGroup group = (ViewGroup) incoming;
            for (int i = 0; i < group.getChildCount(); i++) {
                group.getChildAt(i).animate().cancel();
            }
        }
        if (!animate) {
            incoming.setAlpha(1f);
            incoming.setTranslationY(0f);
            incoming.setVisibility(View.VISIBLE);
            outgoing.setVisibility(View.GONE);
            outgoing.setAlpha(1f);
            outgoing.setTranslationY(0f);
            return;
        }
        // Prepare first, reveal second.
        incoming.setAlpha(0f);
        incoming.setTranslationY(dpf(8));
        if (incoming instanceof ViewGroup && cascade) {
            ViewGroup group = (ViewGroup) incoming;
            for (int i = 0; i < group.getChildCount(); i++) {
                View sec = group.getChildAt(i);
                sec.setAlpha(0f);
                sec.setTranslationY(dpf(8));
            }
        }
        incoming.setVisibility(View.VISIBLE);
        incoming.postOnAnimation(() -> {
            if (gen != swapGeneration) return;
            incoming.animate().alpha(1f).translationY(0f).setDuration(300)
                    .setInterpolator(EASE).start();
            if (incoming instanceof ViewGroup && cascade) {
                ViewGroup group = (ViewGroup) incoming;
                for (int i = 0; i < group.getChildCount(); i++) {
                    group.getChildAt(i).animate().alpha(1f).translationY(0f)
                            .setDuration(300).setStartDelay(35L * i)
                            .setInterpolator(EASE).start();
                }
            }
            outgoing.animate().alpha(0f).setDuration(220)
                    .setInterpolator(EASE)
                    .withEndAction(() -> {
                        if (gen != swapGeneration) return;
                        outgoing.setVisibility(View.GONE);
                        outgoing.setAlpha(1f);
                        outgoing.setTranslationY(0f);
                    }).start();
        });
    }

    private void openFanMenu() {
        if (fanOpen || fanView == null) return;
        fanOpen = true;
        refreshFan();
        if (fanTitleIcon != null && QuickPanel.animationsEnabled(this)) {
            fanTitleIcon.setSpinning(true);
        }
        swapViews(fanView, mainScroll, true);
        fanView.post(() -> {
            int idx = indexOf(FAN_VALUES, fanMode);
            View target = fanRows[idx >= 0 ? idx : 1];
            focusPanelView(target);
        });
    }

    private void closeFanMenu() {
        if (!fanOpen) return;
        fanOpen = false;
        if (fanTitleIcon != null) fanTitleIcon.setSpinning(false);
        swapViews(mainScroll, fanView, false);
        refreshFan();
        mainScroll.post(() -> {
            focusPanelView(fanMenuRow);
        });
    }

    private void refreshFan() {
        fanMode = readFanMode();
        int sel = indexOf(FAN_VALUES, fanMode);
        if (fanRowValue != null) {
            fanRowValue.setText(sel >= 0 ? FAN_NAMES[sel]
                    : (fanMode >= 0 ? "Mode " + fanMode : "—"));
        }
        for (int i = 0; i < 3; i++) {
            LinearLayout row = fanRows[i];
            if (row == null) continue;
            boolean isSel = i == sel;
            row.setBackground(glass(20,
                    isSel ? Theme.withAlpha(Theme.accent(), 230) : Color.argb(46, 255, 255, 255),
                    isSel ? 1.6f : 1f,
                    isSel ? Theme.withAlpha(Theme.accent(), 64) : Color.argb(26, 255, 255, 255),
                    isSel ? Theme.withAlpha(Theme.accent2(), 40) : Color.argb(16, 255, 255, 255)));
            if (fanChecks[i] != null) fanChecks[i].setVisibility(
                    isSel ? View.VISIBLE : View.INVISIBLE);
        }
    }

    private void applyFan(final int idx) {
        if (fanBusy || fanMode == FAN_VALUES[idx]) return;
        fanBusy = true;
        setStatus("Fan " + FAN_NAMES[idx] + "… verifying.", Theme.muted());
        new Thread(() -> {
            boolean sent = TuneEngine.transactPServer(
                    "settings put system fan_mode " + FAN_VALUES[idx], null);
            int readback = -1;
            for (int attempt = 0; attempt < 10; attempt++) {
                readback = readFanMode();
                if (readback == FAN_VALUES[idx]) break;
                try { Thread.sleep(200); } catch (InterruptedException ignored) { }
            }
            final int result = readback;
            handler.post(() -> {
                fanBusy = false;
                if (!panelOpen) return;
                refreshFan();
                if (sent && result == FAN_VALUES[idx]) {
                    setStatus("Fan " + FAN_NAMES[idx] + ".", Theme.accent());
                    if (fanOpen && fanChecks[idx] != null
                            && QuickPanel.animationsEnabled(this)) {
                        View check = fanChecks[idx];
                        check.setScaleX(0.4f); check.setScaleY(0.4f);
                        check.animate().scaleX(1.25f).scaleY(1.25f).setDuration(180)
                                .setInterpolator(EASE)
                                .withEndAction(() -> check.animate().scaleX(1f).scaleY(1f)
                                        .setDuration(180).setInterpolator(EASE).start())
                                .start();
                    }
                } else {
                    setStatus("Could not set the fan to " + FAN_NAMES[idx]
                            + " (stayed at " + (result >= 0 ? result : "—") + ").", Theme.danger());
                }
            });
        }, "coldtune-quick-fan").start();
    }


    // ---------- LED sticks: sn3112 via PServer, probe-proven on Portal ----------

    private View buildLedMenuRow() {
        ledRowValue = text("—", 14, Theme.accent(), true);
        ledMenuRow = menuRow(Icons.LED, "LED Sticks", ledRowValue, this::openPalette);
        refreshLed();
        return ledMenuRow;
    }

    private String ledCurrentLabel() {
        if (ledCustom) return "Custom";
        if (ledChoice >= 0 && ledChoice < LED_NAMES.length) return LED_NAMES[ledChoice];
        return "—";
    }

    private void refreshLed() {
        if (ledRowValue != null) ledRowValue.setText(ledCurrentLabel());
    }

    private int indexOf(int[] arr, int v) {
        for (int i = 0; i < arr.length; i++) if (arr[i] == v) return i;
        return -1;
    }

    private String readLedNode(String path) {
        try (BufferedReader br = new BufferedReader(new FileReader(path))) {
            String line = br.readLine();
            return line == null ? "" : line.trim();
        } catch (Exception e) {
            return "";
        }
    }

    private void applyLed(final int idx) {
        ledRgb[0] = LED_RGB[idx][0];
        ledRgb[1] = LED_RGB[idx][1];
        ledRgb[2] = LED_RGB[idx][2];
        ledBrightness = 100;
        ledCustom = false;
        applyLedRgb(LED_NAMES[idx], idx);
    }

    /** Effective RGB after general brightness scaling. */
    private int[] ledEffective() {
        return new int[]{
                Math.round(ledRgb[0] * ledBrightness / 100f),
                Math.round(ledRgb[1] * ledBrightness / 100f),
                Math.round(ledRgb[2] * ledBrightness / 100f)};
    }

    private void persistLed() {
        getSharedPreferences("coldtune_prefs", MODE_PRIVATE).edit()
                .putInt("ledChoice", ledChoice)
                .putBoolean("ledCustom", ledCustom)
                .putInt("ledR", ledRgb[0]).putInt("ledG", ledRgb[1])
                .putInt("ledB", ledRgb[2])
                .putInt("ledBrightness", ledBrightness).apply();
    }

    private void applyLedRgb(final String label, final int quickIdx) {
        if (ledBusy) {
            // Queue latest color: sliders/swatches stay live.
            handler.removeCallbacks(ledApplyPending);
            ledApplyPending = () -> applyLedRgb(label, quickIdx);
            handler.postDelayed(ledApplyPending, 250);
            return;
        }
        ledBusy = true;
        setStatus("LED " + label + "…", Theme.muted());
        final int[] eff = ledEffective();
        new Thread(() -> {
            int r = eff[0], g = eff[1], b = eff[2];
            String rgb = r + ":" + g + ":" + b + ":255";
            String cmd = "echo 1-" + rgb + " > " + LED_NODE_L
                    + " && echo 2-" + rgb + " > " + LED_NODE_L
                    + " && echo 1-" + rgb + " > " + LED_NODE_R
                    + " && echo 2-" + rgb + " > " + LED_NODE_R;
            boolean sent = cmd.getBytes(java.nio.charset.StandardCharsets.UTF_8).length < 255
                    && TuneEngine.transactPServer(cmd, null);
            String nodeL = readLedNode(LED_NODE_L);
            String nodeR = readLedNode(LED_NODE_R);
            boolean readable = !nodeL.isEmpty() || !nodeR.isEmpty();
            boolean matches = (nodeL.contains(r + ":" + g + ":" + b)
                    || nodeR.contains(r + ":" + g + ":" + b));
            handler.post(() -> {
                ledBusy = false;
                if (!panelOpen) return;
                if (sent && (!readable || matches)) {
                    ledChoice = quickIdx;
                    persistLed();
                    refreshLed();
                    refreshPaletteSelection();
                    setStatus("LED " + label + ".", Theme.accent());
                } else {
                    setStatus("Could not set the LED to " + label + ".", Theme.danger());
                }
            });
        }, "coldtune-quick-led").start();
    }

    // ---------- LED palette (all colors) ----------

    private void openPalette() {
        if (paletteOpen || paletteView == null) return;
        paletteOpen = true;
        syncPaletteControls();
        swapViews(paletteView, mainScroll, true);
        paletteView.post(() -> {
            for (View sw : swatchViews) {
                if (sw != null && isSwatchSelected(sw)) { focusPanelView(sw); return; }
            }
            focusPanelView(swatchViews[8]);
        });
    }

    private void closePalette() {
        if (!paletteOpen) return;
        paletteOpen = false;
        fanOpen = false;
        swapViews(mainScroll, paletteView, false);
        refreshLed();
        mainScroll.post(() -> {
            focusPanelView(ledMenuRow);
        });
    }

    private boolean isSwatchSelected(View sw) {
        Object tag = sw.getTag();
        if (!(tag instanceof Integer)) return false;
        int[] c = SWATCH_RGB[(Integer) tag];
        return c[0] == ledRgb[0] && c[1] == ledRgb[1] && c[2] == ledRgb[2];
    }

    private GradientDrawable swatchBg(int[] c, boolean selected) {
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setColor(Color.rgb(c[0], c[1], c[2]));
        d.setStroke(dp(selected ? 3f : 1f),
                selected ? Color.WHITE : Color.argb(70, 255, 255, 255));
        return d;
    }

    private void refreshPaletteSelection() {
        for (int i = 0; i < swatchViews.length; i++) {
            View sw = swatchViews[i];
            if (sw == null) continue;
            sw.setBackground(swatchBg(SWATCH_RGB[i], isSwatchSelected(sw)));
        }
        if (ledPreview != null) {
            int[] eff = ledEffective();
            GradientDrawable d = new GradientDrawable();
            d.setShape(GradientDrawable.OVAL);
            d.setColor(Color.rgb(eff[0], eff[1], eff[2]));
            d.setStroke(dp(2f), Color.argb(160, 255, 255, 255));
            ledPreview.setBackground(d);
        }
        if (ledRgbText != null) {
            ledRgbText.setText("R " + ledRgb[0] + " · G " + ledRgb[1]
                    + " · B " + ledRgb[2] + " · Brightness " + ledBrightness + "%"
                    + (ledCustom ? " · Custom" : ""));
        }
    }

    private void syncPaletteControls() {
        ledSyncing = true;
        int[] vals = {ledRgb[0], ledRgb[1], ledRgb[2], ledBrightness};
        for (int i = 0; i < 4; i++) {
            if (ledBars[i] != null) ledBars[i].setProgress(vals[i]);
            if (ledBarValues[i] != null) {
                ledBarValues[i].setText(i < 3 ? String.valueOf(vals[i]) : vals[i] + "%");
            }
        }
        refreshPaletteSelection();
        ledSyncing = false;
    }

    private void scheduleLedApply(String label) {
        handler.removeCallbacks(ledApplyPending);
        ledApplyPending = () -> applyLedRgb(label, -1);
        handler.postDelayed(ledApplyPending, 350);
    }

    private LinearLayout buildPalette() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);

        // Header: back + title + preview
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout back = backButton();
        back.setOnClickListener(v -> closePalette());
        head.addView(back, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(36)));
        LinearLayout titleBlock = new LinearLayout(this);
        titleBlock.setOrientation(LinearLayout.VERTICAL);
        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        Icons.IconView ledTitleIcon = new Icons.IconView(this, Icons.LED, Theme.accent());
        LinearLayout.LayoutParams ledIconLp =
                new LinearLayout.LayoutParams(dp(24), dp(24));
        ledIconLp.rightMargin = dp(7);
        titleRow.addView(ledTitleIcon, ledIconLp);
        titleRow.addView(text("LED Colors", 16, Theme.text(), true));
        titleBlock.addView(titleRow);
        ledRgbText = text("", 11, Theme.muted(), false);
        titleBlock.addView(ledRgbText);
        LinearLayout.LayoutParams tbLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        tbLp.leftMargin = dp(10);
        head.addView(titleBlock, tbLp);
        ledPreview = new View(this);
        head.addView(ledPreview, new LinearLayout.LayoutParams(dp(40), dp(40)));
        root.addView(head, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(44)));

        // Swatch grid 6 x 4 = 24 colors
        for (int r = 0; r < 4; r++) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER);
            for (int c = 0; c < 6; c++) {
                final int idx = r * 6 + c;
                FrameLayout cell = new FrameLayout(this);
                View sw = new View(this);
                sw.setTag(idx);
                sw.setContentDescription(SWATCH_NAMES[idx]);
                sw.setBackground(swatchBg(SWATCH_RGB[idx], false));
                makeFocusable(sw, 20f);
                sw.setOnClickListener(v -> {
                    ledRgb[0] = SWATCH_RGB[idx][0];
                    ledRgb[1] = SWATCH_RGB[idx][1];
                    ledRgb[2] = SWATCH_RGB[idx][2];
                    if (ledBrightness == 0) ledBrightness = 100;
                    ledCustom = true;
                    ledChoice = -1;
                    syncPaletteControls();
                    if (QuickPanel.animationsEnabled(this)) {
                        sw.setScaleX(0.82f); sw.setScaleY(0.82f);
                        sw.animate().scaleX(1f).scaleY(1f).setDuration(300)
                                .setInterpolator(EASE).start();
                    }
                    applyLedRgb(SWATCH_NAMES[idx], -1);
                });
                FrameLayout.LayoutParams swLp = new FrameLayout.LayoutParams(dp(38), dp(38));
                swLp.gravity = Gravity.CENTER;
                cell.addView(sw, swLp);
                swatchViews[idx] = sw;
                row.addView(cell, new LinearLayout.LayoutParams(0, dp(44), 1f));
            }
            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(44));
            if (r == 0) rowLp.topMargin = dp(6);
            root.addView(row, rowLp);
        }

        // RGB + brightness sliders
        String[] labels = {"R Red", "G Green", "B Blue", "Brightness"};
        int[] maxes = {255, 255, 255, 100};
        int[] tints = {Color.rgb(255, 90, 90), Theme.accent(),
                Color.rgb(96, 165, 250), Color.rgb(255, 214, 100)};
        for (int i = 0; i < 4; i++) {
            final int ch = i;
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            TextView lab = text(labels[i], 13, Theme.text(), true);
            row.addView(lab, new LinearLayout.LayoutParams(dp(74), dp(40)));
            SeekBar bar = makeSeekBar(0);
            bar.setMax(maxes[i]);
            bar.setProgressTintList(ColorStateList.valueOf(tints[i]));
            bar.setThumbTintList(ColorStateList.valueOf(tints[i]));
            TextView val = text("", 13, Theme.muted(), true);
            val.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
            ledBars[i] = bar;
            ledBarValues[i] = val;
            bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override public void onProgressChanged(SeekBar s, int p, boolean fromUser) {
                    val.setText(ch < 3 ? String.valueOf(p) : p + "%");
                    if (!paletteOpen || ledSyncing) return;
                    if (ch < 3) ledRgb[ch] = p; else ledBrightness = p;
                    ledCustom = true;
                    ledChoice = -1;
                    refreshPaletteSelection();
                    scheduleLedApply("Custom");
                }
                @Override public void onStartTrackingTouch(SeekBar s) { }
                @Override public void onStopTrackingTouch(SeekBar s) {
                    handler.removeCallbacks(ledApplyPending);
                    applyLedRgb("Custom", -1);
                }
            });
            row.addView(bar, new LinearLayout.LayoutParams(0, dp(40), 1f));
            row.addView(val, new LinearLayout.LayoutParams(dp(44), dp(40)));
            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(42));
            if (i == 0) rowLp.topMargin = dp(6);
            root.addView(row, rowLp);
        }

        // Actions: Off + Back
        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.addView(actionButton("Off", v -> {
            ledRgb[0] = 0; ledRgb[1] = 0; ledRgb[2] = 0;
            ledCustom = false;
            syncPaletteControls();
            applyLedRgb("Off", 0);
        }), new LinearLayout.LayoutParams(0, dp(42), 1f));
        LinearLayout.LayoutParams backLp = new LinearLayout.LayoutParams(0, dp(42), 1f);
        backLp.leftMargin = dp(8);
        actions.addView(actionButton(Icons.BACK, "Back", v -> closePalette()), backLp);
        LinearLayout.LayoutParams actLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(42));
        actLp.topMargin = dp(6);
        root.addView(actions, actLp);

        TextView foot = text(QuickPanel.triggerSummary(this) + " close panel · B back", 11, Theme.muted(), false);
        foot.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams footLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(20));
        footLp.topMargin = dp(4);
        root.addView(foot, footLp);
        return root;
    }

    private SeekBar makeSeekBar(int progress) {
        SeekBar bar = new SeekBar(this);
        bar.setMax(100);
        bar.setProgress(Math.max(0, Math.min(100, progress)));
        bar.setProgressTintList(ColorStateList.valueOf(Theme.accent()));
        bar.setThumbTintList(ColorStateList.valueOf(Theme.accent()));
        bar.setFocusable(true);
        bar.setDefaultFocusHighlightEnabled(false);
        bar.setStateListAnimator(null);
        bar.setOnFocusChangeListener((view, hasFocus) -> {
            if (hasFocus) selectedPanelView = view;
            if (hasFocus && ring != null) ring.moveTo(view, 16f);
            if (QuickPanel.animationsEnabled(this)) {
                view.animate().scaleY(hasFocus ? 1.18f : 1f).setDuration(220)
                        .setInterpolator(EASE).start();
            }
        });
        return bar;
    }

    /**
     * Modern icon pill slider: thick rounded track, aurora gradient fill,
     * vector icon drawn inside the left end (sun for brightness, speaker
     * for volume), no text and no percent. The icon is drawn twice —
     * light over the dark track, then dark clipped to the fill — so it
     * stays readable at every value. Still a SeekBar underneath, so
     * touch drag and D-pad left/right keep working.
     */
    private class IconSlider extends SeekBar {
        final boolean sun;
        boolean locked;
        private float visual;
        private boolean dragging;
        private ValueAnimator visualAnim;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        IconSlider(boolean sun, int progress, String description) {
            super(QuickPanelService.this);
            this.sun = sun;
            setMax(100);
            setContentDescription(description);
            setBackground(null);
            setProgressDrawable(new ColorDrawable(Color.TRANSPARENT));
            setThumb(new ColorDrawable(Color.TRANSPARENT));
            setSplitTrack(false);
            setPadding(0, 0, 0, 0);
            setFocusable(true);
            setClickable(true);
            setDefaultFocusHighlightEnabled(false);
            setStateListAnimator(null);
            setLayerType(LAYER_TYPE_SOFTWARE, null); // glow shadow
            visual = Math.max(0, Math.min(100, progress)) / 100f;
            super.setProgress(Math.max(0, Math.min(100, progress)));
            setOnFocusChangeListener((view, hasFocus) -> {
                if (hasFocus) selectedPanelView = view;
                if (hasFocus && ring != null) ring.moveTo(view, 19f);
                if (QuickPanel.animationsEnabled(QuickPanelService.this)) {
                    view.animate().scaleY(hasFocus ? 1.07f : 1f)
                            .setDuration(220).setInterpolator(EASE).start();
                }
                invalidate();
            });
        }

        @Override public synchronized void setProgress(int progress) {
            super.setProgress(progress);
            float target = getMax() > 0 ? getProgress() / (float) getMax() : 0f;
            if (dragging || !QuickPanel.animationsEnabled(QuickPanelService.this)) {
                visual = target;
                invalidate();
                return;
            }
            if (visualAnim != null) visualAnim.cancel();
            float from = visual;
            visualAnim = ValueAnimator.ofFloat(from, target);
            visualAnim.setDuration(240);
            visualAnim.setInterpolator(EASE);
            visualAnim.addUpdateListener(a -> {
                visual = (float) a.getAnimatedValue();
                invalidate();
            });
            visualAnim.start();
        }

        @Override public boolean onTouchEvent(MotionEvent event) {
            if (locked) {
                // No WRITE_SETTINGS: the whole pill is the affordance,
                // tapping it routes to the permission screen.
                if (event.getAction() == MotionEvent.ACTION_UP) performClick();
                return true;
            }
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                case MotionEvent.ACTION_MOVE:
                    dragging = true;
                    if (getParent() != null) {
                        getParent().requestDisallowInterceptTouchEvent(true);
                    }
                    break;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    dragging = false;
                    break;
                default:
                    break;
            }
            boolean handled = super.onTouchEvent(event);
            visual = getMax() > 0 ? getProgress() / (float) getMax() : 0f;
            invalidate();
            return handled;
        }

        @Override protected synchronized void onDraw(Canvas canvas) {
            float w = getWidth();
            float h = getHeight();
            float inset = dpf(1.5f);
            RectF track = new RectF(inset, inset, w - inset, h - inset);
            float radius = track.height() / 2f;
            boolean active = isFocused() || dragging;

            // Unfilled track.
            paint.setShader(null);
            paint.setStyle(Paint.Style.FILL);
            paint.setShadowLayer(active ? dpf(9) : 0, 0, 0,
                    Theme.withAlpha(Theme.accent(), 150));
            paint.setColor(Color.argb(56, 255, 255, 255));
            canvas.drawRoundRect(track, radius, radius, paint);
            paint.setShadowLayer(0, 0, 0, 0);

            // Aurora fill, at least one pill-cap wide so it reads as a pill.
            float fillW = Math.max(track.height(),
                    Math.min(track.width(), track.width() * visual));
            RectF fill = new RectF(track.left, track.top,
                    track.left + fillW, track.bottom);
            paint.setShader(new LinearGradient(track.left, 0, track.right, 0,
                    Theme.accent(), Theme.accent2(), Shader.TileMode.CLAMP));
            paint.setColor(Color.WHITE);
            canvas.save();
            canvas.clipRect(fill);
            canvas.drawRoundRect(track, radius, radius, paint);
            canvas.restore();
            paint.setShader(null);

            // Subtle border + integrated edge highlight (no thumb knob).
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(dpf(1f));
            paint.setColor(Color.argb(active ? 130 : 64, 255, 255, 255));
            canvas.drawRoundRect(track, radius, radius, paint);
            if (visual > 0.03f && visual < 0.985f) {
                paint.setStrokeWidth(dpf(2.4f));
                paint.setStrokeCap(Paint.Cap.ROUND);
                paint.setColor(Color.argb(200, 255, 255, 255));
                float x = fill.right - dpf(3.5f);
                canvas.drawLine(x, track.top + dpf(7), x,
                        track.bottom - dpf(7), paint);
            }

            // Icon inside the left end, contrasted against fill and track.
            float cx = track.left + track.height() / 2f;
            float cy = h / 2f;
            drawIcon(canvas, cx, cy, Theme.text());
            canvas.save();
            canvas.clipRect(fill);
            drawIcon(canvas, cx, cy, Theme.onAccent());
            canvas.restore();

            if (locked) {
                // Small amber dot: permission needed, no text.
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(Theme.amber());
                canvas.drawCircle(track.right - dpf(11), cy, dpf(3.2f), paint);
            }
        }

        private void drawIcon(Canvas canvas, float cx, float cy, int color) {
            // Shared premium icon helper, same style as every other icon.
            float density = getResources().getDisplayMetrics().density;
            Icons.draw(canvas, sun ? Icons.SUN : Icons.SPEAKER, cx, cy,
                    dpf(21), color, density);
        }
    }

    private View buildBrightness() {
        int current = 128;
        try {
            current = Settings.System.getInt(getContentResolver(),
                    Settings.System.SCREEN_BRIGHTNESS, 128);
        } catch (Exception ignored) { }
        IconSlider bar = new IconSlider(true,
                Math.round(current * 100f / 255f), "Brightness");
        if (QuickPanel.hasWriteSettings(this)) {
            bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                @Override public void onProgressChanged(SeekBar s, int p, boolean fromUser) {
                    try {
                        Settings.System.putInt(getContentResolver(),
                                Settings.System.SCREEN_BRIGHTNESS_MODE,
                                Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL);
                        Settings.System.putInt(getContentResolver(),
                                Settings.System.SCREEN_BRIGHTNESS,
                                Math.max(10, Math.round(p * 255f / 100f)));
                    } catch (Exception ignored) { }
                }
                @Override public void onStartTrackingTouch(SeekBar s) { }
                @Override public void onStopTrackingTouch(SeekBar s) { }
            });
        } else {
            bar.locked = true;
            bar.setAlpha(0.55f);
            bar.setOnClickListener(v -> {
                try {
                    Intent i = new Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS,
                            Uri.parse("package:" + getPackageName()));
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    startActivity(i);
                    closePanel();
                } catch (Exception ignored) { }
            });
        }
        return bar;
    }

    private View buildVolume() {
        AudioManager am = (AudioManager) getSystemService(AUDIO_SERVICE);
        int max = am != null ? am.getStreamMaxVolume(AudioManager.STREAM_MUSIC) : 15;
        int cur = am != null ? am.getStreamVolume(AudioManager.STREAM_MUSIC) : 0;
        IconSlider bar = new IconSlider(false,
                max > 0 ? Math.round(cur * 100f / max) : 0, "Volume");
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int p, boolean fromUser) {
                if (am == null) return;
                am.setStreamVolume(AudioManager.STREAM_MUSIC,
                        Math.round(p * max / 100f), 0);
            }
            @Override public void onStartTrackingTouch(SeekBar s) { }
            @Override public void onStopTrackingTouch(SeekBar s) { }
        });
        return bar;
    }

    // ---------- actions / live data ----------

    private void setStatus(String msg, int color) {
        if (statusView != null) {
            statusView.setText(msg);
            statusView.setTextColor(color);
        }
    }

    private void applyFromPanel(final int mode) {
        if (mode == TuneEngine.MODE_AUTO) {
            if (busy || activeMode == TuneEngine.MODE_AUTO) return;
            ColdTuneService.startAuto(this);
            activeMode = TuneEngine.MODE_AUTO;
            refreshAllRows();
            setStatus("Auto on · target " + AutoFps.target(this) + " FPS.",
                    Theme.accent());
            handler.postDelayed(this::refreshActiveMode, 2600);
            return;
        }
        if (busy || mode == activeMode) return;
        busy = true;
        // Optimistic active state; failure reverts via refreshActiveMode.
        activeMode = mode;
        refreshAllRows();
        if (QuickPanel.animationsEnabled(this) && modeRows[mode] != null) {
            View card = modeRows[mode];
            if (applyingAnimator != null) applyingAnimator.cancel();
            applyingAnimator = ValueAnimator.ofFloat(0.62f, 1f);
            applyingAnimator.setDuration(420);
            applyingAnimator.setRepeatMode(ValueAnimator.REVERSE);
            applyingAnimator.setRepeatCount(ValueAnimator.INFINITE);
            applyingAnimator.setInterpolator(EASE);
            applyingAnimator.addUpdateListener(a ->
                    card.setAlpha((float) a.getAnimatedValue()));
            applyingAnimator.start();
        }
        setStatus(mode == TuneEngine.MODE_STOCK
                ? "Restoring Stock… verifying."
                : "Applying " + ModeController.modeName(mode) + "… verifying.", Theme.muted());
        new Thread(() -> {
            TuneEngine.Result r = ModeController.applyVerified(this, mode, line -> { });
            handler.post(() -> {
                busy = false;
                if (applyingAnimator != null) {
                    applyingAnimator.cancel(); applyingAnimator = null;
                }
                if (modeRows[mode] != null) modeRows[mode].setAlpha(1f);
                if (!panelOpen) return;
                if (r.success) {
                    activeMode = mode;
                    refreshAllRows();
                    try {
                        if (mode == TuneEngine.MODE_STOCK) ColdTuneService.refresh(this);
                        else ColdTuneService.start(this, mode);
                    } catch (Exception ignored) { }
                    setStatus(ModeController.modeName(mode) + " active.", Theme.accent());
                } else {
                    setStatus(ModeController.english(r.message), Theme.danger());
                    refreshActiveMode();
                }
            });
        }, "coldtune-quick-apply").start();
    }

    private long detectStartedMs;
    private void refreshActiveMode() {
        // Detection timeout: a wedged privileged read must never
        // leave the panel on Checking forever.
        if (detecting && System.currentTimeMillis() - detectStartedMs < 8_000) return;
        detecting = true;
        detectStartedMs = System.currentTimeMillis();
        final long started = detectStartedMs;
        new Thread(() -> {
            int real = ModeController.currentRealMode(this);
            handler.post(() -> {
                if (started != detectStartedMs) return; // stale result
                detecting = false;
                if (!panelOpen) return;
                int desired = ModeController.desiredMode(this);
                if (desired >= 0 && real != desired
                        && !busy) {
                    // Desired mode wins: show it as restoring and
                    // reapply, never Checking/unknown.
                    activeMode = desired;
                    setStatus(ModeController.lastRestoreError.isEmpty()
                            ? "Restoring " + ModeController.modeName(desired)
                                    + "… verifying."
                            : ModeController.lastRestoreError,
                            ModeController.lastRestoreError.isEmpty()
                                    ? Theme.muted() : Theme.danger());
                    ModeController.ensureDesiredMode(this, "panel detection");
                    refreshAllRows();
                    updateStats();
                    return;
                }
                activeMode = real;
                if (real == TuneEngine.MODE_AUTO && AutoFps.isEnabled(this)
                        && !AutoFps.running) {
                    try { ColdTuneService.startAuto(this); }
                    catch (Exception ignored) { }
                }
                refreshAllRows();
            });
        }, "coldtune-quick-detect").start();
    }

    private void updateStats() {
        if (bigTempView == null) return;
        refreshHudButton();
        Thermal.Reading temp = Thermal.read(this);
        Intent batt = null;
        try {
            batt = registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        } catch (Exception ignored) { }
        if (temp != null) {
            String t = temp.text();
            if (!t.equals(lastTempText) && !lastTempText.isEmpty()
                    && QuickPanel.animationsEnabled(this)) {
                bigTempView.setAlpha(0.45f);
                bigTempView.animate().alpha(1f).setDuration(300)
                        .setInterpolator(EASE).start();
            }
            lastTempText = t;
            bigTempView.setText(t);
            if (tempLabelView != null) {
                tempLabelView.setText(temp.battery ? "Battery" : temp.label + " live");
            }
        } else {
            bigTempView.setText("—°C");
        }
        String watts = "— W";
        try {
            BatteryManager bm = (BatteryManager) getSystemService(BATTERY_SERVICE);
            int microAmps = bm != null
                    ? bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
                    : Integer.MIN_VALUE;
            int milliVolts = batt != null
                    ? batt.getIntExtra(BatteryManager.EXTRA_VOLTAGE, -1) : -1;
            if (microAmps != Integer.MIN_VALUE && microAmps != 0 && milliVolts > 0) {
                double w = Math.abs(microAmps) / 1_000_000.0 * (milliVolts / 1000.0);
                if (w >= 0.1 && w <= 30.0) watts = String.format(Locale.US, "%.1f W", w);
            }
        } catch (Exception ignored) { }
        int pct = TuneEngine.batteryPercent(this);
        lastWatts = watts;
        lastRam = ramLine();
        if (headerClockView != null) {
            String clock = new SimpleDateFormat("h:mm a", Locale.US)
                    .format(new Date());
            headerClockView.setText(clock);
            if (headerBatteryView != null) {
                headerBatteryView.setText(pct >= 0 ? pct + "%" : "—%");
            }
        }
        updateHeroMeta(watts, lastRam);
    }
}
