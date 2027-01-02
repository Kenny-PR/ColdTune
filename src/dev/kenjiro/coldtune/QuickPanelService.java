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
 * Quick panel over games. Triggers: mapped M1/M2 rear button(s), L3+R3
 * both-sticks combo, and an optional floating button (code71).
 *
 * Proven on Kenjiro's Portal (diagnostic 2026-12-28): M1 arrives as
 * KEYCODE_BUTTON_Z (101, scan 309) and M2 as KEYCODE_BUTTON_C (98,
 * scan 306) through AccessibilityService key filtering, in launcher
 * and in game. This service intercepts only enabled panel trigger
 * keys, and only while the feature is enabled in Settings and the
 * overlay permission is granted; the unselected rear button
 * (code132 mapping), a single L3 or R3, and every other key
 * pass through to the game untouched. It never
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
    private WindowManager.LayoutParams panelParams;
    private boolean reopenAfterClose;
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
    // Kenjiro code90: panel ring is controller-only. Every panel
    // open and every touch starts hidden; stick/D-pad turns it on.
    // A/B and Fan/LED submenu transitions preserve the mode.
    private boolean controllerRingOn;
    private final StickDirection stickDirection = new StickDirection();
    private long ringSettleUntilMs;
    private int ringPendingGen;
    // Explicit panel navigation graph (code91). Geometric
    // focusSearch was the bug: the main ScrollView is focusable by
    // default, so the ring could stop on that floating blank, and
    // brightness/volume sit side by side while left/right on a
    // slider only adjusts, so volume was unreachable. Every stop
    // below is a real actionable option with named neighbors.
    private static final class NavNode {
        final String name;
        final View up, down, left, right;
        NavNode(String name, View up, View down, View left, View right) {
            this.name = name;
            this.up = up; this.down = down;
            this.left = left; this.right = right;
        }
        View neighbor(int direction) {
            if (direction == View.FOCUS_UP) return up;
            if (direction == View.FOCUS_DOWN) return down;
            if (direction == View.FOCUS_LEFT) return left;
            if (direction == View.FOCUS_RIGHT) return right;
            return null;
        }
    }
    private final java.util.IdentityHashMap<View, NavNode> navGraph =
            new java.util.IdentityHashMap<>();
    private IconSlider brightnessBar;
    private IconSlider volumeBar;
    private final View[] actionButtons = new View[4];
    private View fanBackButton;
    private View paletteBackButton;
    private View paletteOffButton;
    private View lastModeRow2;      // Performance/Stock column memory
    private int lastSwatchCol;      // LED grid column memory
    private long lastPanelNavMs;
    // Light nav diagnostics for Save log: last moves only, in
    // memory, no file IO per move.
    private static final java.util.ArrayDeque<String> PANEL_NAV_LOG =
            new java.util.ArrayDeque<>();
    private static void notePanelNav(String line) {
        synchronized (PANEL_NAV_LOG) {
            PANEL_NAV_LOG.addLast(line);
            while (PANEL_NAV_LOG.size() > 24) PANEL_NAV_LOG.removeFirst();
        }
    }
    static String panelNavSummary() {
        synchronized (PANEL_NAV_LOG) {
            if (PANEL_NAV_LOG.isEmpty()) return "no panel navigation recorded";
            return String.join("\n", PANEL_NAV_LOG);
        }
    }
    private final LinearLayout[] modeRows = new LinearLayout[6];
    // Animations test (code88): gliding active-mode pill behind the
    // mode cards, separate from the focus ring.
    private FrameLayout modeStack;
    private View modePill;
    private ValueAnimator pillAnimator;
    private String lastPanelSource = "m1m2";
    private final TextView[] sliderBubbles = new TextView[2];
    private final Runnable[] sliderBubbleHide = new Runnable[2];
    private TextView autoCardSub;
    private final Icons.IconView[] checkViews = new Icons.IconView[6];
    private final Icons.IconView[] modeIconViews = new Icons.IconView[6];
    private TextView headerClockView;
    private TextView headerNpuView;
    // Animations2 (code97): temp arc, ticking numbers, fan row
    // icon spin, LED accent crossfade, RAM countdown sweep.
    private Icons.TempArcView tempArcView;
    private Icons.IconView fanRowIcon;
    private Icons.IconView ledRowIcon;
    private float displayedTemp = -1f;
    private float displayedFps = -1f;
    private ValueAnimator tempTickAnim;
    private ValueAnimator fpsTickAnim;
    private ValueAnimator ledAccentAnim;
    private int panelAccent;
    private int prevAutoStep = -1;
    private final View[] swatchRipples = new View[SWATCH_RGB.length];
    private TextView heroMetaView;
    private Icons.StepDotsView heroDotsView;
    private long heroDotsChangeAtMs = -1L;
    private TextView fpsView;
    private TextView heroRamView;
    // Frequency bars (code93): bar end = limit ColdTune sets for
    // the active mode/Auto step, white line = live speed now.
    // Display only: never nav stops, never focusable.
    private FreqBarView cpuFreqBar;
    private FreqBarView gpuFreqBar;
    private TextView cpuFreqValue;
    private TextView gpuFreqValue;
    private TextView cpuFreqNow;
    private TextView gpuFreqNow;
    private long lastCpuLimitKhz = -1L;
    private long lastGpuLimitHz = -1L;
    private int lastFreqKey = -1; // mode*10 + Auto step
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
    // Custom tune layer (code94): draft slider steps, saved only
    // on Apply Custom.
    private boolean customOpen;
    private LinearLayout customView;
    private ScrollView customScroll;
    private SeekBar customCpuBar;
    private SeekBar customGpuBar;
    private TextView customCpuValue;
    private TextView customGpuValue;
    private TextView customFeelView;
    private TextView customCardSub;
    private View customBackButton;
    private View customStartCold;
    private View customStartBalanced;
    private View customStartPerformance;
    private View customApplyButton;
    private final TextView[] customBubbles = new TextView[2];
    private final Runnable[] customBubbleHide = new Runnable[2];
    private Runnable statusHideRunnable;
    private LinearLayout fanView;
    private View fanMenuRow;
    private TextView fanRowValue;
    private final LinearLayout[] fanRows = new LinearLayout[3];
    private final Icons.IconView[] fanChecks = new Icons.IconView[3];
    private Icons.IconView fanTitleIcon;
    private TextView headerBatteryView;
    private ScrollView mainScroll;
    private ScrollView fanScroll;
    private ScrollView paletteScroll;
    private ValueAnimator panelScrollAnimator;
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
            syncSlidersFromSystem();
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
        // LED/fan revival (code96): AYN resets the LED nodes when
        // its service/device restarts; reapply the user's saved
        // ColdTune choice on rebind, no menu visit needed.
        LedRestore.restoreAsync(this, "accessibility rebind");
        FanRestore.restoreAsync(this, "accessibility rebind");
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
        fanScroll = null;
        paletteScroll = null;
        fanView = null;
        paletteView = null;
        autoCardSub = null;
        headerClockView = null;
        headerNpuView = null;
        tempArcView = null;
        fanRowIcon = null;
        ledRowIcon = null;
        heroMetaView = null;
        heroDotsView = null;
        fpsView = null;
        heroRamView = null;
        cpuFreqBar = null; gpuFreqBar = null;
        cpuFreqValue = null; gpuFreqValue = null;
        cpuFreqNow = null; gpuFreqNow = null;
        lastCpuLimitKhz = -1L; lastGpuLimitHz = -1L; lastFreqKey = -1;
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
        customView = null; customScroll = null;
        customCpuBar = null; customGpuBar = null;
        customCpuValue = null; customGpuValue = null;
        customFeelView = null; customCardSub = null;
        customBackButton = null; customStartCold = null;
        customStartBalanced = null; customStartPerformance = null;
        customApplyButton = null;
        customBubbles[0] = null; customBubbles[1] = null;
        applyingAnimator = null;
        if (pillAnimator != null) { pillAnimator.cancel(); pillAnimator = null; }
        modePill = null; modeStack = null;
        sliderBubbles[0] = null; sliderBubbles[1] = null;
        navGraph.clear();
        if (panelScrollAnimator != null) {
            panelScrollAnimator.cancel();
            panelScrollAnimator = null;
        }
        mainScroll = null; fanScroll = null; paletteScroll = null;
        fanView = null; paletteView = null;
        brightnessBar = null; volumeBar = null;
        fanBackButton = null; paletteBackButton = null;
        paletteOffButton = null;
        lastModeRow2 = null; selectedPanelView = null;
        java.util.Arrays.fill(actionButtons, null);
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
        if (level >= TRIM_MEMORY_RUNNING_LOW) trimMemoryNow();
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
            // AYN game-assistant overlay over a game is not the
            // foreground game (code106: it replaced DroidDeck as
            // fg and broke FPS layer choice / Auto per-game).
            if (!pkg.isEmpty() && !pkg.equals(getPackageName())
                    && !pkg.equals("android")
                    && !pkg.equals("com.android.systemui")
                    && !pkg.equals("com.odin.gameassistant")
                    && !pkg.contains("gameassistant")) {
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

    /** 1 = M1, 2 = M2, 0 = neither rear button. */
    private static int rearButton(KeyEvent e) {
        int scan = e.getScanCode();
        if (e.getKeyCode() == KEY_M1)
            return scan == 0 || scan == SCAN_M1 ? 1 : 0;
        if (e.getKeyCode() == KEY_M2)
            return scan == 0 || scan == SCAN_M2 ? 2 : 0;
        return 0;
    }

    @Override protected boolean onKeyEvent(KeyEvent event) {
        int rear = rearButton(event);
        boolean stick = event.getKeyCode() == KEY_L3
                || event.getKeyCode() == KEY_R3;
        if (rear == 0 && !stick) return false; // everything else passes through
        if (!QuickPanel.isEnabled(this) || !QuickPanel.hasOverlay(this)) {
            // Feature off or permission revoked: panel stops cleanly
            // and every button keeps stock behavior.
            stickCombo.reset();
            if (panelOpen) handler.post(this::closePanelNow);
            removeFloating();
            return false;
        }
        if (rear != 0) {
            // Mapping (code132): only the selected button(s) toggle
            // the panel and are consumed. The unselected button
            // returns false on DOWN and UP alike, so it reaches
            // the game completely untouched for its own mapping.
            boolean selected = rear == 1
                    ? QuickPanel.triggerM1(this)
                    : QuickPanel.triggerM2(this);
            if (!selected) return false;
            if (event.getAction() == KeyEvent.ACTION_DOWN
                    && event.getRepeatCount() == 0) {
                String source = QuickPanel.triggerMap(this)
                        == QuickPanel.MAP_BOTH ? "m1m2"
                        : rear == 1 ? "m1" : "m2";
                reviveGuard("M" + rear + " press");
                handler.post(() -> togglePanel(source));
            }
            return true; // consume DOWN+UP so the game never sees it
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
        if (closing) {
            // Rapid M1/M2 during the close fade: queue the reopen
            // instead of dropping the press (and leaving input
            // aimed at a dying, unfocused window).
            reopenAfterClose = true;
            return;
        }
        lastPanelSource = source;
        QuickPanel.noteTrigger(this, source);
        MemoryShield.appendLog(this, "Panel trigger source=" + source
                + " action=" + (panelOpen ? "close" : "open") + ".");
        if (panelOpen) closePanel();
        else openPanel();
    }

    private void openPanel() {
        if (panelOpen || closing) return;
        controllerRingOn = false;
        ringPendingGen++;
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
        panelParams = lp;
        try {
            wm.addView(rootView, lp);
        } catch (Exception e) {
            rootView = null;
            return;
        }
        panelOpen = true;
        FpsHudService.refreshVisibilitySoon(); // HUD never over panel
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
        customOpen = false;
        customOpen = false;
        if (mainScroll != null) mainScroll.scrollTo(0, 0);
        boolean animate = QuickPanel.animationsEnabled(this);
        ringSettleUntilMs = android.os.SystemClock.uptimeMillis()
                + (animate ? 470 : 0);
        panelView.setTranslationX(animate ? -dp(432) : 0f);
        panelView.setAlpha(animate ? 0f : 1f);
        // Morph from anchor: left edge normally, floating button
        // position when that trigger opened the panel.
        panelView.setPivotX(0f);
        panelView.setPivotY("floating".equals(lastPanelSource)
                && floatingParams != null
                ? Math.max(0f, floatingParams.y - dp(8)) : dp(120));
        panelView.setScaleX(animate ? 0.92f : 1f);
        panelView.setScaleY(animate ? 0.96f : 1f);
        if (scrimView != null) scrimView.setAlpha(animate ? 0f : 1f);
        if (animate) {
            if (scrimView != null) scrimView.animate().alpha(1f).setDuration(300).setInterpolator(EASE).start();
            panelView.animate().alpha(1f).setDuration(300).setInterpolator(EASE).start();
            panelView.animate().translationX(0f).scaleX(1f).scaleY(1f)
                    .setDuration(460).setInterpolator(EASE).start();
            for (int i = 0; i < panelSections.size(); i++) {
                View sec = panelSections.get(i);
                // Only head/hero/modes stagger. Fan and below start
                // fully visible: a long fade made Fan look disabled
                // in Kenjiro's code94 photo.
                if (i >= 3) {
                    sec.setAlpha(1f);
                    sec.setTranslationY(0f);
                    continue;
                }
                sec.setAlpha(0f);
                sec.setTranslationY(dpf(14));
                sec.animate().alpha(1f).translationY(0f).setDuration(320)
                        .setStartDelay(50L * i).setInterpolator(EASE)
                        .withEndAction(() -> sec.setAlpha(1f)).start();
            }
        }
        if (activeMode < 0) {
            int desired = ModeController.desiredMode(this);
            if (desired >= 0) activeMode = desired;
        }
        ModeController.ensureDesiredMode(this, "panel open");
        // Drift check (code96): if AYN changed the LED/fan while
        // the panel was closed, put the saved choice back. Writes
        // only when the nodes actually differ.
        LedRestore.restoreAsync(this, "panel open");
        FanRestore.restoreAsync(this, "panel open");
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
        controllerRingOn = false;
        ringPendingGen++;
        if (ring != null) ring.hideForTouch();
        handler.removeCallbacks(ticker);
        // ANR/focus fix (code87): give window focus back NOW, at
        // fade start, not after removal. The overlay is focusable
        // (stick/A navigation); while it held focus through the
        // fade + two-frame removal delay, input events targeted
        // ColdTune with no focused window -- the exact ANR text
        // in Kenjiro's log. Not-focusable + not-touchable also
        // stops taps queueing into the dying window.
        if (rootView != null) rootView.clearFocus();
        if (wm != null && rootView != null && panelParams != null) {
            panelParams.flags |= WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                    | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
            try { wm.updateViewLayout(rootView, panelParams); }
            catch (Exception ignored) { }
        }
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
        panelView.animate().translationX(-dp(432)).alpha(0f)
                .scaleX(0.94f).scaleY(0.97f).setDuration(280)
                .setInterpolator(EASE)
                .withEndAction(this::closePanelNow).start();
    }

    private void closePanelNow() {
        stopFps();
        if (fanRowIcon != null) fanRowIcon.setSpinning(false);
        if (fanTitleIcon != null) fanTitleIcon.setSpinning(false);
        if (tempTickAnim != null) { tempTickAnim.cancel(); tempTickAnim = null; }
        if (fpsTickAnim != null) { fpsTickAnim.cancel(); fpsTickAnim = null; }
        if (ledAccentAnim != null) { ledAccentAnim.cancel(); ledAccentAnim = null; }
        handler.removeCallbacks(ticker);
        if (applyingAnimator != null) { applyingAnimator.cancel(); applyingAnimator = null; }
        for (View sec : panelSections) sec.animate().cancel();
        autoCardSub = null;
        headerClockView = null;
        headerNpuView = null;
        tempArcView = null;
        fanRowIcon = null;
        ledRowIcon = null;
        heroMetaView = null;
        heroDotsView = null;
        fpsView = null;
        heroRamView = null;
        cpuFreqBar = null; gpuFreqBar = null;
        cpuFreqValue = null; gpuFreqValue = null;
        cpuFreqNow = null; gpuFreqNow = null;
        lastCpuLimitKhz = -1L; lastGpuLimitHz = -1L; lastFreqKey = -1;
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
        customView = null; customScroll = null;
        customCpuBar = null; customGpuBar = null;
        customCpuValue = null; customGpuValue = null;
        customFeelView = null; customCardSub = null;
        customBackButton = null; customStartCold = null;
        customStartBalanced = null; customStartPerformance = null;
        customApplyButton = null;
        customBubbles[0] = null; customBubbles[1] = null;
        applyingAnimator = null;
        navGraph.clear();
        brightnessBar = null; volumeBar = null;
        fanBackButton = null; paletteBackButton = null;
        paletteOffButton = null;
        lastModeRow2 = null; selectedPanelView = null;
        java.util.Arrays.fill(actionButtons, null);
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
                    panelParams = null;
                    if (reopenAfterClose) {
                        reopenAfterClose = false;
                        handler.post(() -> togglePanel(lastPanelSource));
                        return;
                    }
                    // Panel fully gone: a HUD left on (toggled in the
                    // panel, or dead after a kill) appears now.
                    FpsHudService.ensureRunning(QuickPanelService.this);
                    ensureFloating();
                }));
        } else {
            panelOpen = false;
            closing = false;
            panelParams = null;
            if (reopenAfterClose) {
                reopenAfterClose = false;
                handler.post(() -> togglePanel(lastPanelSource));
                ring = null;
                return;
            }
            FpsHudService.ensureRunning(this);
            ensureFloating();
        }
        ring = null;
        hudButton = null;
        hudButtonIcon = null;
        hudButtonLabel = null;
        paletteOpen = false;
        fanOpen = false;
        customOpen = false;
        customOpen = false;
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
    private void notePanelTouch() {
        // Touch takes over scrolling: never fight the finger with a
        // controller follow-scroll still in flight.
        if (panelScrollAnimator != null) {
            panelScrollAnimator.cancel();
            panelScrollAnimator = null;
        }
        MainActivity.noteExternalTouch();
        controllerRingOn = false;
        ringPendingGen++;
        if (ring != null) ring.hideForTouch();
    }

    private void focusPanelView(View v) {
        if (v == null) return;
        selectedPanelView = v;
        // Follow-scroll first (code92): panel content is taller
        // than the panel interior (~534dp of sections in ~486dp),
        // so bottom options sat below the visible area and stick
        // moves never scrolled them into view. Compute the scroll
        // target, animate content and ring together, and aim the
        // ring at where the option will be when scrolling ends.
        int scrollDeltaY = scrollPanelToShow(v);
        v.requestFocus();
        // Explicit move too: already-focused landing rows fire no
        // focus callback. RingView gates touch mode + transitions.
        if (ring != null) {
            Object tag = v.getTag();
            ring.moveTo(v, tag instanceof Float ? (Float) tag : 16f,
                    -scrollDeltaY);
        }
    }

    /** ScrollView ancestor of v, or null outside the panel layers. */
    private ScrollView panelScrollOf(View v) {
        View cur = v;
        while (cur != null) {
            if (cur instanceof ScrollView) return (ScrollView) cur;
            android.view.ViewParent parent = cur.getParent();
            cur = parent instanceof View ? (View) parent : null;
        }
        return null;
    }

    /**
     * Scroll v's layer so v (and its ring) is fully visible with
     * margin. Returns the scrollY delta that will be applied, so
     * the ring can glide to the option's final on-screen spot in
     * the same motion. Animations off = instant scroll. Touch
     * scrolling is untouched; this only runs on selection moves
     * (stick/D-pad/A/B landings and ring turn-on).
     */
    private int scrollPanelToShow(View v) {
        ScrollView scroll = panelScrollOf(v);
        if (scroll == null || scroll.getChildCount() == 0) return 0;
        if (scroll.getHeight() == 0) {
            // Not laid out yet (panel open / submenu swap): retry
            // once layout lands, selection may have moved on.
            scroll.post(() -> {
                if (selectedPanelView == v && panelOpen && !closing) {
                    int dy = scrollPanelToShow(v);
                    if (ring != null && controllerRingOn) {
                        Object tag = v.getTag();
                        ring.moveTo(v,
                                tag instanceof Float ? (Float) tag : 16f, -dy);
                    }
                }
            });
            return 0;
        }
        // Target bounds in scroll-content coordinates: accumulate
        // tops up to the ScrollView's content child. Layout tops
        // ignore entrance translation/scale, so stagger/morph
        // never fights the scroll math.
        int top = 0;
        View cur = v;
        while (cur != null && cur.getParent() != scroll) {
            top += cur.getTop();
            android.view.ViewParent parent = cur.getParent();
            cur = parent instanceof View ? (View) parent : null;
            if (cur == null) return 0;
        }
        if (cur != null) top += cur.getTop();
        int bottom = top + v.getHeight();
        View content = scroll.getChildAt(0);
        int viewport = scroll.getHeight()
                - scroll.getPaddingTop() - scroll.getPaddingBottom();
        int maxScroll = Math.max(0, content.getHeight() - viewport);
        int margin = dp(10);
        int current = scroll.getScrollY();
        int target = current;
        if (top - margin < current) {
            target = top - margin;
        } else if (bottom + margin > current + viewport) {
            target = bottom + margin - viewport;
        }
        // Near either end, settle flush so hero (top) and the
        // footer under the bottom actions are fully shown too.
        if (target > 0 && content.getHeight() - bottom < dp(34)) {
            target = maxScroll;
        }
        // Ring back on a top-row option (Cold/Balanced, submenu
        // Back/first rows): settle at the very top so header and
        // hero are fully revealed again, not left half-cut.
        // Cold/Balanced now sit at ~178dp (frequency hero above
        // them); threshold covers the top mode row only, Fan is
        // far below it.
        if (top < dp(200)) target = 0;
        target = Math.max(0, Math.min(maxScroll, target));
        int delta = target - current;
        if (panelScrollAnimator != null) {
            panelScrollAnimator.cancel();
            panelScrollAnimator = null;
        }
        if (delta == 0) return 0;
        String layer = scroll == mainScroll ? "main"
                : scroll == fanScroll ? "fan"
                : scroll == customScroll ? "custom" : "led";
        notePanelNav("panel-nav scroll layer=" + layer
                + " fromY=" + current + " toY=" + target
                + " for=" + navName(v));
        if (!QuickPanel.animationsEnabled(this)) {
            scroll.scrollTo(0, target);
            return delta;
        }
        final int fromY = current;
        final int toY = target;
        panelScrollAnimator = ValueAnimator.ofInt(fromY, toY);
        panelScrollAnimator.setDuration(280);
        panelScrollAnimator.setInterpolator(EASE);
        panelScrollAnimator.addUpdateListener(a ->
                scroll.scrollTo(0, (int) a.getAnimatedValue()));
        panelScrollAnimator.start();
        return delta;
    }

    /** Landing stop for the layer in front; always a graph node. */
    private View panelDefaultSelection() {
        if (customOpen) return customCpuBar;
        if (fanOpen) {
            int idx = indexOf(FAN_VALUES, fanMode);
            return fanRows[idx >= 0 ? idx : 1];
        }
        if (paletteOpen) {
            for (View sw : swatchViews) {
                if (sw != null && isSwatchSelected(sw)) return sw;
            }
            return swatchViews[8];
        }
        int focus = activeMode >= 0 ? activeMode : 1;
        return modeRows[focus];
    }

    private boolean isNavStop(View v) {
        return v != null && navGraph.containsKey(v) && v.isShown()
                && isInActivePanelLayer(v);
    }

    private void showPanelRingOnSelection() {
        View target = panelSelectedOrFocus();
        if (!isNavStop(target)) target = panelDefaultSelection();
        if (target != null) focusPanelView(target);
    }

    private boolean isInActivePanelLayer(View v) {
        View layer = customOpen ? customView
                : fanOpen ? fanView
                : paletteOpen ? paletteView : mainScroll;
        View cur = v;
        while (cur != null) {
            if (cur == layer) return true;
            android.view.ViewParent parent = cur.getParent();
            cur = parent instanceof View ? (View) parent : null;
        }
        return false;
    }

    private String navName(View v) {
        NavNode n = v != null ? navGraph.get(v) : null;
        return n != null ? n.name : "none";
    }

    /**
     * One controller step on the explicit graph. No geometric
     * search, so the ring can only land on a named actionable
     * option. Sliders: left/right adjusts (bubble shows), up/down
     * leaves to the graph neighbor -- down from brightness goes
     * to volume, up from volume returns to brightness, even
     * though they sit side by side.
     */
    private void movePanelFocus(int direction) {
        lastPanelNavMs = android.os.SystemClock.uptimeMillis();
        View current = panelSelectedOrFocus();
        if (!isNavStop(current)) {
            View target = panelDefaultSelection();
            notePanelNav("panel-nav recover dir="
                    + StickDirection.name(direction)
                    + " from=" + navName(current)
                    + " to=" + navName(target));
            if (target != null) focusPanelView(target);
            return;
        }
        if (current instanceof SeekBar
                && (direction == View.FOCUS_LEFT
                || direction == View.FOCUS_RIGHT)) {
            if (current instanceof IconSlider
                    && ((IconSlider) current).locked) {
                notePanelNav("panel-nav adjust-locked "
                        + navName(current));
                showPanelRingOnSelection();
                return;
            }
            SeekBar bar = (SeekBar) current;
            boolean customSlider = current == customCpuBar
                    || current == customGpuBar;
            int step = customSlider ? 1 : bar.getMax() > 100 ? 10 : 5;
            bar.setProgress(Math.max(0, Math.min(bar.getMax(),
                    bar.getProgress()
                            + (direction == View.FOCUS_RIGHT ? step : -step))));
            // Programmatic setProgress is not fromUser, so show the
            // value bubble explicitly for controller adjusting.
            if (current == brightnessBar) {
                showSliderBubble(0, bar.getProgress());
            } else if (current == volumeBar) {
                showSliderBubble(1, bar.getProgress());
            } else if (customSlider) {
                showCustomBubble(current == customCpuBar ? 0 : 1);
            }
            notePanelNav("panel-nav adjust " + navName(current)
                    + " dir=" + StickDirection.name(direction)
                    + " value=" + bar.getProgress());
            showPanelRingOnSelection();
            return;
        }
        View target;
        if ((current == modeRows[TuneEngine.MODE_AUTO]
                || current == modeRows[TuneEngine.MODE_CUSTOM])
                && direction == View.FOCUS_UP
                && isNavStop(lastModeRow2)) {
            target = lastModeRow2; // back to the column you came from
        } else if (current == ledBars[0]
                && direction == View.FOCUS_UP) {
            target = swatchViews[18 + Math.max(0,
                    Math.min(5, lastSwatchCol))];
        } else {
            target = navGraph.get(current).neighbor(direction);
        }
        if (target == null || !isNavStop(target)) {
            notePanelNav("panel-nav edge-stay " + navName(current)
                    + " dir=" + StickDirection.name(direction));
            showPanelRingOnSelection();
            return;
        }
        if ((target == modeRows[TuneEngine.MODE_AUTO]
                || target == modeRows[TuneEngine.MODE_CUSTOM])
                && (current == modeRows[2] || current == modeRows[3])) {
            lastModeRow2 = current;
        }
        for (int i = 18; i < 24; i++) {
            if (current == swatchViews[i]
                    && direction == View.FOCUS_DOWN) {
                lastSwatchCol = i - 18;
            }
        }
        notePanelNav("panel-nav move " + navName(current)
                + " -> " + navName(target)
                + " dir=" + StickDirection.name(direction));
        focusPanelView(target);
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
        v.setTag(cornerRadiusDp);
        v.setOnTouchListener((view, ev) -> {
            if (ev.getAction() == MotionEvent.ACTION_DOWN) {
                notePanelTouch();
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
        @Override public boolean dispatchTouchEvent(MotionEvent event) {
            if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                notePanelTouch();
            }
            return super.dispatchTouchEvent(event);
        }
        @Override public boolean dispatchGenericMotionEvent(MotionEvent event) {
            StickDirection.Result r = stickDirection.processGrid(
                    event.getAxisValue(MotionEvent.AXIS_X),
                    event.getAxisValue(MotionEvent.AXIS_Y),
                    event.getAxisValue(MotionEvent.AXIS_Z),
                    event.getAxisValue(MotionEvent.AXIS_RZ),
                    event.getAxisValue(MotionEvent.AXIS_HAT_X),
                    event.getAxisValue(MotionEvent.AXIS_HAT_Y),
                    event.getEventTime(), true);
            if (r.step) {
                controllerRingOn = true;
                movePanelFocus(r.direction);
                return true;
            }
            if (r.direction != 0) {
                if (!controllerRingOn) {
                    controllerRingOn = true;
                    showPanelRingOnSelection();
                }
                return true;
            }
            return super.dispatchGenericMotionEvent(event);
        }
        @Override public boolean dispatchKeyEvent(KeyEvent event) {
            int keyCode = event.getKeyCode();
            boolean dpad = keyCode == KeyEvent.KEYCODE_DPAD_UP
                    || keyCode == KeyEvent.KEYCODE_DPAD_DOWN
                    || keyCode == KeyEvent.KEYCODE_DPAD_LEFT
                    || keyCode == KeyEvent.KEYCODE_DPAD_RIGHT;
            if (dpad && event.getAction() == KeyEvent.ACTION_DOWN) {
                controllerRingOn = true;
                int direction = keyCode == KeyEvent.KEYCODE_DPAD_UP
                        ? View.FOCUS_UP
                        : keyCode == KeyEvent.KEYCODE_DPAD_DOWN
                        ? View.FOCUS_DOWN
                        : keyCode == KeyEvent.KEYCODE_DPAD_LEFT
                        ? View.FOCUS_LEFT : View.FOCUS_RIGHT;
                // Controlled navigation repeat: held D-pad repeats
                // at the system rate, too fast to land accurately.
                // Slider left/right adjusting repeats freely; moving
                // between options repeats at most every 220 ms, the
                // same cadence as stick hold-repeat.
                if (event.getRepeatCount() > 0) {
                    View cur = panelSelectedOrFocus();
                    boolean sliderAdjust = cur instanceof SeekBar
                            && (direction == View.FOCUS_LEFT
                            || direction == View.FOCUS_RIGHT);
                    if (!sliderAdjust
                            && android.os.SystemClock.uptimeMillis()
                            - lastPanelNavMs < StickDirection.REPEAT_MS) {
                        return true;
                    }
                }
                // Route through movePanelFocus for every direction so
                // edge stays and slider left/right show the ring too.
                movePanelFocus(direction);
                return true;
            }
            if (event.getAction() == KeyEvent.ACTION_DOWN
                    && event.getRepeatCount() == 0) {
                int code = event.getKeyCode();
                if (code == KeyEvent.KEYCODE_BACK
                        || code == KeyEvent.KEYCODE_BUTTON_B) {
                    if (customOpen) closeCustomMenu();
                    else if (fanOpen) closeFanMenu();
                    else if (paletteOpen) closePalette();
                    else closePanel();
                    return true;
                }
                if (code == KeyEvent.KEYCODE_BUTTON_A) {
                    View f = panelSelectedOrFocus();
                    // A only ever activates a real graph stop, never
                    // a blank container that somehow holds selection.
                    if (isNavStop(f) && f.isClickable() && (!(f instanceof SeekBar)
                            || (f instanceof IconSlider && ((IconSlider) f).locked))) {
                        f.performClick();
                        return true;
                    }
                }
            }
            return super.dispatchKeyEvent(event);
        }
    }

    /**
     * Frequency bar: fill = live speed now, white line = limit
     * ColdTune sets (fraction of Stock), same as main app. Display only: not focusable, not clickable,
     * never a nav stop. Limit and dot glide when Animations is
     * on, snap instantly when off.
     */
    private class FreqBarView extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private int colorFrom;
        private int colorTo;

        void setColors(int from, int to) {
            colorFrom = from; colorTo = to; invalidate();
        }
        private float limitFrac;
        private float liveFrac = -1f; // <0 = unreadable, line hidden
        private ValueAnimator limitAnim;
        private ValueAnimator liveAnim;

        FreqBarView(Context c, int colorFrom, int colorTo) {
            super(c);
            this.colorFrom = colorFrom;
            this.colorTo = colorTo;
            setFocusable(false);
            setClickable(false);
            setImportantForAccessibility(
                    View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        }

        void setLimit(float frac, boolean snap) {
            frac = Math.max(0f, Math.min(1f, frac));
            if (limitAnim != null) { limitAnim.cancel(); limitAnim = null; }
            if (snap || !QuickPanel.animationsEnabled(QuickPanelService.this)
                    || Math.abs(frac - limitFrac) < 0.001f) {
                limitFrac = frac;
                invalidate();
                return;
            }
            final float from = limitFrac;
            final float to = frac;
            limitAnim = ValueAnimator.ofFloat(0f, 1f);
            limitAnim.setDuration(460);
            limitAnim.setInterpolator(EASE);
            limitAnim.addUpdateListener(a -> {
                limitFrac = from + (to - from) * (float) a.getAnimatedValue();
                invalidate();
            });
            limitAnim.start();
        }

        void setLive(float frac) {
            if (liveAnim != null) { liveAnim.cancel(); liveAnim = null; }
            if (frac < 0f) { // unreadable: hide line, never fake it
                liveFrac = -1f;
                invalidate();
                return;
            }
            frac = Math.max(0f, Math.min(1f, frac));
            if (!QuickPanel.animationsEnabled(QuickPanelService.this)
                    || liveFrac < 0f) {
                liveFrac = frac;
                invalidate();
                return;
            }
            final float from = liveFrac;
            final float to = frac;
            liveAnim = ValueAnimator.ofFloat(0f, 1f);
            liveAnim.setDuration(600);
            liveAnim.setInterpolator(EASE);
            liveAnim.addUpdateListener(a -> {
                liveFrac = from + (to - from) * (float) a.getAnimatedValue();
                invalidate();
            });
            liveAnim.start();
        }

        @Override protected void onDetachedFromWindow() {
            if (limitAnim != null) { limitAnim.cancel(); limitAnim = null; }
            if (liveAnim != null) { liveAnim.cancel(); liveAnim = null; }
            super.onDetachedFromWindow();
        }

        @Override protected void onDraw(Canvas canvas) {
            float w = getWidth();
            float h = getHeight();
            if (w <= 0 || h <= 0) return;
            float r = h / 2f;
            // Same reading as main app Live speeds (Kenjiro
            // code94 photo): fill = live speed now, white line =
            // limit ColdTune sets. Track past the limit is quieter
            // so the allowed zone still reads at a glance.
            paint.setShader(null);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(Color.argb(30, 255, 255, 255));
            rect.set(0f, 0f, w, h);
            canvas.drawRoundRect(rect, r, r, paint);
            float limitW = w * limitFrac;
            if (limitW > 0f) {
                paint.setColor(Color.argb(74, 255, 255, 255));
                rect.set(0f, 0f, Math.max(limitW, h), h);
                canvas.drawRoundRect(rect, r, r, paint);
            }
            // Style 3 cool-to-heat, same as main dashboard:
            // gradient mapped to white limit line, heat only near cap.
            if (liveFrac >= 0f) {
                float fillW = Math.max(h, w * liveFrac);
                float capX = Math.max(1f, w * Math.max(0.05f, limitFrac));
                paint.setShader(new LinearGradient(0f, 0f, capX, 0f,
                        new int[]{Color.rgb(34, 211, 238),
                                Color.rgb(74, 222, 128),
                                Color.rgb(250, 204, 21),
                                Color.rgb(251, 146, 60),
                                Color.rgb(244, 63, 94)},
                        new float[]{0f, 0.55f, 0.80f, 0.93f, 1f},
                        Shader.TileMode.CLAMP));
                rect.set(0f, 0f, fillW, h);
                canvas.drawRoundRect(rect, r, r, paint);
                paint.setShader(null);
            }
            // Limit line: white vertical cap, taller than the bar,
            // dark outline so it reads on every theme.
            float cx = Math.max(dpf(1.5f),
                    Math.min(w - dpf(1.5f), limitW));
            paint.setShader(null);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeWidth(Math.max(dpf(2.6f), h * 0.34f));
            paint.setColor(Color.argb(220, 10, 16, 32));
            canvas.drawLine(cx, -dpf(2.5f), cx, h + dpf(2.5f), paint);
            paint.setStrokeWidth(Math.max(dpf(1.7f), h * 0.22f));
            paint.setColor(Color.WHITE);
            canvas.drawLine(cx, -dpf(2.5f), cx, h + dpf(2.5f), paint);
            paint.setStyle(Paint.Style.FILL);
        }
    }

    /** One frequency row: CPU/GPU + live number, % of Stock right, bar. */
    private LinearLayout buildFreqRow(String label, FreqBarView bar,
                                      boolean cpu) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setFocusable(false);
        row.setClickable(false);
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView lab = text(label, 11, Theme.muted(), true);
        lab.setLetterSpacing(0.06f);
        head.addView(lab);
        TextView value = text(cpu ? "\u2014 GHz" : "\u2014 MHz", 13, Theme.text(), true);
        LinearLayout.LayoutParams valueLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        valueLp.leftMargin = dp(8);
        head.addView(value, valueLp);
        TextView now = text("", 11, Theme.muted(), false);
        now.setGravity(Gravity.END);
        head.addView(now);
        row.addView(head, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(18)));
        LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(14));
        barLp.topMargin = dp(3);
        row.addView(bar, barLp);
        if (cpu) {
            cpuFreqValue = value; cpuFreqNow = now;
        } else {
            gpuFreqValue = value; gpuFreqNow = now;
        }
        return row;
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
            setAlpha(0f);
            setVisibility(INVISIBLE);
        }

        void hideForTouch() {
            if (anim != null) { anim.cancel(); anim = null; }
            animate().cancel();
            shown = false;
            if (!QuickPanel.animationsEnabled(QuickPanelService.this)
                    || getVisibility() != VISIBLE || getAlpha() <= 0f) {
                setAlpha(0f);
                setVisibility(INVISIBLE);
                return;
            }
            animate().alpha(0f).setDuration(120).setInterpolator(EASE)
                    .withEndAction(() -> {
                        if (!controllerRingOn) setVisibility(INVISIBLE);
                    }).start();
        }

        void moveTo(View target, float cornerRadiusDp) {
            moveTo(target, cornerRadiusDp, 0);
        }

        void moveTo(View target, float cornerRadiusDp, int dyPx) {
            if (!controllerRingOn || closing) {
                hideForTouch();
                return;
            }
            long waitMs = ringSettleUntilMs
                    - android.os.SystemClock.uptimeMillis();
            if (waitMs > 0) {
                // Entrance/submenu morph: ring never floats on
                // scaling/translating bounds. Latest target wins;
                // touch/close bumps ringPendingGen and cancels it.
                final int gen = ++ringPendingGen;
                hideForTouch();
                handler.postDelayed(() -> {
                    if (gen == ringPendingGen && controllerRingOn
                            && panelOpen && !closing
                            && target.isShown()) {
                        // Scroll (280ms) finishes inside the settle
                        // wait, so re-measure plainly.
                        moveTo(target, cornerRadiusDp, 0);
                    }
                }, waitMs + 16);
                return;
            }
            if (rootView == null || target.getWidth() == 0) return;
            animate().cancel();
            int[] rootLoc = new int[2];
            int[] loc = new int[2];
            rootView.getLocationOnScreen(rootLoc);
            target.getLocationOnScreen(loc);
            float pad = dpf(3);
            // dyPx: where the option lands once the follow-scroll
            // ends (content moves opposite the scroll delta), so
            // ring glide and content scroll arrive together.
            RectF to = new RectF(loc[0] - rootLoc[0] - pad,
                    loc[1] - rootLoc[1] - pad + dyPx,
                    loc[0] - rootLoc[0] + target.getWidth() + pad,
                    loc[1] - rootLoc[1] + target.getHeight() + pad + dyPx);
            float toRadius = dpf(cornerRadiusDp) + pad;
            if (anim != null) anim.cancel();
            boolean animate = QuickPanel.animationsEnabled(
                    QuickPanelService.this);
            if (!shown || !animate || getAlpha() <= 0.95f) {
                rect.set(to);
                radius = toRadius;
                shown = true;
                setVisibility(VISIBLE);
                if (!animate) {
                    setAlpha(1f);
                } else {
                    // Turn-on fades in at destination, no glide from
                    // an invisible old target.
                    setAlpha(0f);
                    animate().alpha(1f).setDuration(140)
                            .setInterpolator(EASE).start();
                }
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
            setAlpha(1f);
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
                ViewGroup.LayoutParams.MATCH_PARENT, dp(12));
        lp.topMargin = dp(3);
        lp.bottomMargin = dp(2);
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
        // ScrollView is focusable by default: geometric focus
        // search could land the ring on this whole blank container
        // (Kenjiro's floating blank, code90). It is never a stop.
        scroll.setFocusable(false);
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
        // Tiny plain NPU status (code134 mockup): dot + ON/OFF
        // before the clock. No pill, no button, never a nav stop;
        // turning NPU on stays in Settings > Advanced.
        headerNpuView = text("\u25cf NPU OFF", 13, Theme.muted(), true);
        headerNpuView.setPadding(0, 0, dp(14), 0);
        headerNpuView.setFocusable(false);
        headerNpuView.setClickable(false);
        head.addView(headerNpuView);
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
                ViewGroup.LayoutParams.MATCH_PARENT, dp(24)));

        // Hero card (code93 height budget, dp): 136 tall =
        // padding 6+7 + top row 48 (temp/FPS/RAM/mode) + gap 5 +
        // frequency rows 70 (CPU 33 + gap 4 + GPU 33). Whole
        // panel: head 24 + hero 141 (with margin) + MODE label
        // 17 + modes 136 + Fan 49 + LED 49 + sliders 53 +
        // actions 54 = 521 in a ~486 interior (footer removed
        // code94, Auto/Custom share a row), so
        // modes end at 318 (fully visible on open) and only the
        // bottom actions follow-scroll, as in code92.
        LinearLayout hero = new LinearLayout(this);
        hero.setOrientation(LinearLayout.VERTICAL);
        hero.setPadding(dp(12), dp(6), dp(12), dp(7));
        hero.setBackground(glass(18, Color.argb(45, 255, 255, 255), 1f,
                Color.argb(26, 255, 255, 255), Color.argb(16, 255, 255, 255)));
        LinearLayout heroTop = new LinearLayout(this);
        heroTop.setOrientation(LinearLayout.HORIZONTAL);
        heroTop.setGravity(Gravity.CENTER_VERTICAL);
        // Temperature arc with the number inside it (code98):
        // 48dp fills the hero top row, "42°" + tiny CPU label, no
        // separate temp number repeating it. Frees width for
        // FPS/RAM/dots at 120 FPS + high RAM.
        tempArcView = new Icons.TempArcView(this, Theme.accent(),
                Theme.muted());
        tempArcView.setArcText(Theme.text(), "CPU °C");
        LinearLayout.LayoutParams arcLp =
                new LinearLayout.LayoutParams(dp(48), dp(48));
        arcLp.rightMargin = dp(8);
        heroTop.addView(tempArcView, arcLp);
        LinearLayout fpsBlock = new LinearLayout(this);
        fpsBlock.setOrientation(LinearLayout.VERTICAL);
        fpsBlock.setGravity(Gravity.CENTER);
        fpsView = text("— FPS", 21, Theme.accent(), true);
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
        heroRamView = text(RamClear.ramLine(), 11, Theme.text(), true);
        heroRamView.setSingleLine(true);
        ramRow.addView(heroRamView);
        fpsBlock.addView(ramRow);
        LinearLayout.LayoutParams fpsLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        fpsLp.leftMargin = dp(8);
        heroTop.addView(fpsBlock, fpsLp);
        // No mode name upper right (Kenjiro code94): the active
        // card + pill already say it. Only Auto step dots live here.
        heroMetaView = null;
        LinearLayout metaBlock = new LinearLayout(this);
        metaBlock.setOrientation(LinearLayout.VERTICAL);
        metaBlock.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        heroDotsView = new Icons.StepDotsView(this, Theme.accent(),
                Theme.accent2(), Theme.muted());
        heroDotsView.setVisibility(View.GONE);
        LinearLayout.LayoutParams dotsLp = new LinearLayout.LayoutParams(dp(80), dp(20));
        dotsLp.gravity = Gravity.END;
        metaBlock.addView(heroDotsView, dotsLp);
        LinearLayout.LayoutParams metaLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        metaLp.leftMargin = dp(8);
        heroTop.addView(metaBlock, metaLp);
        hero.addView(heroTop, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48)));
        // Separate CPU/GPU bars, main-app reading: fill = live
        // speed now, white line = limit, percent vs Stock so
        // faster/slower reads at a glance. Display only.
        cpuFreqBar = new FreqBarView(this, Theme.accent(), Theme.accent2());
        gpuFreqBar = new FreqBarView(this, Theme.accent2(),
                Theme.blend(Theme.accent2(), Theme.text(), 0.45f));
        LinearLayout cpuFreqRow = buildFreqRow("CPU", cpuFreqBar, true);
        LinearLayout.LayoutParams cpuFreqLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(37));
        cpuFreqLp.topMargin = dp(5);
        hero.addView(cpuFreqRow, cpuFreqLp);
        LinearLayout gpuFreqRow = buildFreqRow("GPU", gpuFreqBar, false);
        LinearLayout.LayoutParams gpuFreqLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(37));
        gpuFreqLp.topMargin = dp(4);
        hero.addView(gpuFreqRow, gpuFreqLp);
        LinearLayout.LayoutParams heroLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(144));
        heroLp.topMargin = dp(5);
        content.addView(hero, heroLp);
        lastCpuLimitKhz = -1L;
        lastGpuLimitHz = -1L;
        lastFreqKey = -1;
        panelAccent = Theme.accent();
        displayedTemp = -1f;
        displayedFps = -1f;
        prevAutoStep = -1;
        updateFrequencyBars(true);

        content.addView(sectionLabel("MODE"));
        // Code124: mode cards title only; Auto/Custom keep values.
        String[] subs = {"", "", "", ""};
        // Gliding pill stack: pill behind cards, cards on top.
        modeStack = new FrameLayout(this);
        modePill = new View(this);
        modePill.setBackground(glass(16, Theme.withAlpha(Theme.accent(), 235),
                1.6f, Theme.withAlpha(Theme.accent(), 92),
                Theme.withAlpha(Theme.accent2(), 58)));
        modePill.setAlpha(0f);
        modeStack.addView(modePill, new FrameLayout.LayoutParams(dp(10), dp(10)));
        LinearLayout modesCol = new LinearLayout(this);
        modesCol.setOrientation(LinearLayout.VERTICAL);
        modeStack.addView(modesCol, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        for (int r = 0; r < 2; r++) {
            LinearLayout gridRow = new LinearLayout(this);
            gridRow.setOrientation(LinearLayout.HORIZONTAL);
            for (int c = 0; c < 2; c++) {
                int mode = r * 2 + c;
                LinearLayout card = buildModeCard(mode, subs[mode]);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        0, dp(40), 1f);
                if (c > 0) lp.leftMargin = dp(8);
                gridRow.addView(card, lp);
            }
            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(40));
            if (r > 0) rowLp.topMargin = dp(5);
            modesCol.addView(gridRow, rowLp);
        }

        LinearLayout autoCustomRow = new LinearLayout(this);
        autoCustomRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout autoCard = buildModeCard(TuneEngine.MODE_AUTO,
                "Target " + AutoFps.target(this) + " FPS");
        autoCustomRow.addView(autoCard, new LinearLayout.LayoutParams(
                0, dp(40), 1f));
        LinearLayout customCard = buildModeCard(TuneEngine.MODE_CUSTOM,
                customCardSubtitle());
        LinearLayout.LayoutParams customCardLp = new LinearLayout.LayoutParams(
                0, dp(40), 1f);
        customCardLp.leftMargin = dp(8);
        autoCustomRow.addView(customCard, customCardLp);
        LinearLayout.LayoutParams autoLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(40));
        autoLp.topMargin = dp(5);
        modesCol.addView(autoCustomRow, autoLp);
        content.addView(modeStack, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(136)));

        content.addView(buildFanMenuRow());
        content.addView(buildLedMenuRow());

        LinearLayout sliders = new LinearLayout(this);
        sliders.setOrientation(LinearLayout.HORIZONTAL);
        sliders.setGravity(Gravity.TOP);
        brightnessBar = (IconSlider) buildBrightness();
        View bright = wrapSlider(brightnessBar, 0);
        sliders.addView(bright, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        volumeBar = (IconSlider) buildVolume();
        View vol = wrapSlider(volumeBar, 1);
        LinearLayout.LayoutParams volLp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        volLp.leftMargin = dp(14);
        sliders.addView(vol, volLp);
        LinearLayout.LayoutParams slidersLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48));
        slidersLp.topMargin = dp(5);
        content.addView(sliders, slidersLp);

        // Four compact actions, icon over label, same 40dp row:
        // Screenshot / Clear RAM / FPS HUD toggle / Open app.
        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actionButtons[0] = compactActionButton(Icons.CAMERA, "Screenshot",
                v -> takeScreenshot());
        actions.addView(actionButtons[0],
                new LinearLayout.LayoutParams(0, dp(40), 1f));
        LinearLayout.LayoutParams ramLp = new LinearLayout.LayoutParams(0, dp(40), 1f);
        ramLp.leftMargin = dp(6);
        actionButtons[1] = compactActionButton(Icons.BROOM, "Clear RAM",
                v -> clearRam(v));
        actions.addView(actionButtons[1], ramLp);
        LinearLayout.LayoutParams hudLp = new LinearLayout.LayoutParams(0, dp(42), 1f);
        hudLp.leftMargin = dp(6);
        hudButton = compactActionButton(Icons.HUD, "FPS HUD",
                v -> toggleFpsHud());
        actionButtons[2] = hudButton;
        hudButtonIcon = (Icons.IconView) hudButton.getChildAt(0);
        hudButtonLabel = (TextView) hudButton.getChildAt(1);
        actions.addView(hudButton, hudLp);
        refreshHudButton();
        LinearLayout.LayoutParams openLp = new LinearLayout.LayoutParams(0, dp(42), 1f);
        openLp.leftMargin = dp(6);
        actionButtons[3] = compactActionButton(Icons.GRID, "Open app",
                v -> openApp());
        actions.addView(actionButtons[3], openLp);
        LinearLayout.LayoutParams actionsLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(42));
        // Breathing room under the sliders (Kenjiro code129):
        // pill-to-actions was 3dp while LED-to-pill reads ~19dp
        // (5 margin + 14 bubble reserve), so the bottom buttons
        // crowded the bars. 12dp balances the column; content
        // grows 9dp and follow-scroll settles flush at the end,
        // so nothing clips and touch scroll still reaches it.
        actionsLp.topMargin = dp(12);
        content.addView(actions, actionsLp);

        // No panel footer (Kenjiro code94): no "Cold Active",
        // no "M1/M2 · B close" row. Status is a transient pill
        // overlaid at the panel bottom, only while a message is
        // fresh, never a layout row and never a nav stop.
        statusView = text("", 12, Theme.text(), true);
        statusView.setGravity(Gravity.CENTER);
        statusView.setPadding(dp(14), dp(6), dp(14), dp(6));
        statusView.setBackground(glass(99,
                Theme.withAlpha(Theme.accent(), 200), 1f,
                Color.argb(210, 16, 24, 44), Color.argb(210, 10, 16, 32)));
        statusView.setAlpha(0f);
        statusView.setVisibility(View.INVISIBLE);
        statusView.setFocusable(false);
        statusView.setClickable(false);
        FrameLayout.LayoutParams statusLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        statusLp.bottomMargin = dp(10);
        statusLp.leftMargin = dp(12);
        statusLp.rightMargin = dp(12);
        stack.addView(statusView, statusLp);

        // Submenus get the same follow-scroll as main (code92):
        // LED palette content is ~472dp, close to the interior
        // height, so on shorter panels its bottom rows need
        // scrolling exactly like the main bottom actions.
        paletteView = buildPalette();
        paletteScroll = wrapPanelScroll(paletteView);
        paletteScroll.setVisibility(View.GONE);
        stack.addView(paletteScroll, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        fanView = buildFanMenu();
        fanScroll = wrapPanelScroll(fanView);
        fanScroll.setVisibility(View.GONE);
        stack.addView(fanScroll, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        customView = buildCustomMenu();
        customScroll = wrapPanelScroll(customView);
        customScroll.setVisibility(View.GONE);
        stack.addView(customScroll, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        // Status pill above every layer.
        if (statusView != null) statusView.bringToFront();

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
        // Content is ~521dp of sections in a ~486dp interior, so
        // the bottom actions start below the fold: stick/D-pad
        // moves follow-scroll them into view (scrollPanelToShow).
        buildPanelNavGraph();
        disableScrollBars(rootView);
    }

    private ScrollView wrapPanelScroll(View content) {
        ScrollView scroll = new ScrollView(this);
        scroll.setFocusable(false); // never a blank ring stop
        scroll.setFillViewport(true);
        scroll.addView(content, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        return scroll;
    }

    private void nav(String name, View v,
                     View up, View down, View left, View right) {
        if (v != null) navGraph.put(v, new NavNode(name, up, down, left, right));
    }

    /**
     * The whole panel map, layout-true. Main: mode grid
     * Cold|Balanced / Performance|Stock / Auto, then Fan, LED,
     * brightness, volume, then Screenshot|Clear RAM|FPS HUD|Open
     * app. Brightness and volume are side by side but chained
     * vertically (down brightness -> volume, up volume ->
     * brightness) because left/right on a slider adjusts it.
     * Fan: Back, Quiet, Smart, Sport. LED: Back, 6x4 swatches,
     * R/G/B/Brightness sliders, Off (one Back only, code98).
     */
    private void buildPanelNavGraph() {
        navGraph.clear();
        View cold = modeRows[0], balanced = modeRows[1];
        View perf = modeRows[2], stock = modeRows[3];
        View auto = modeRows[TuneEngine.MODE_AUTO];
        View custom = modeRows[TuneEngine.MODE_CUSTOM];
        nav("Cold", cold, null, perf, null, balanced);
        nav("Balanced", balanced, null, stock, cold, null);
        nav("Performance", perf, cold, auto, null, stock);
        nav("Stock", stock, balanced, custom, perf, null);
        nav("Auto", auto, perf, fanMenuRow, null, custom);
        nav("Custom", custom, stock, fanMenuRow, auto, null);
        nav("Fan", fanMenuRow, auto, ledMenuRow, null, null);

        // Custom layer: Back, CPU slider, GPU slider, start-from
        // row, Apply. Left/right on sliders adjusts (step 1).
        nav("Custom Back", customBackButton, null, customCpuBar, null, null);
        nav("Custom CPU limit", customCpuBar, customBackButton,
                customGpuBar, null, null);
        nav("Custom GPU limit", customGpuBar, customCpuBar,
                customStartBalanced, null, null);
        nav("Custom Start Cold", customStartCold, customGpuBar,
                customApplyButton, null, customStartBalanced);
        nav("Custom Start Balanced", customStartBalanced, customGpuBar,
                customApplyButton, customStartCold, customStartPerformance);
        nav("Custom Start Performance", customStartPerformance, customGpuBar,
                customApplyButton, customStartBalanced, null);
        nav("Apply Custom", customApplyButton, customStartBalanced,
                null, null, null);
        nav("LED Sticks", ledMenuRow, fanMenuRow, brightnessBar, null, null);
        nav("Brightness", brightnessBar, ledMenuRow, volumeBar, null, null);
        nav("Volume", volumeBar, brightnessBar, actionButtons[2], null, null);
        nav("Screenshot", actionButtons[0], brightnessBar, null,
                null, actionButtons[1]);
        nav("Clear RAM", actionButtons[1], brightnessBar, null,
                actionButtons[0], actionButtons[2]);
        nav("FPS HUD", actionButtons[2], volumeBar, null,
                actionButtons[1], actionButtons[3]);
        nav("Open app", actionButtons[3], volumeBar, null,
                actionButtons[2], null);

        nav("Fan Back", fanBackButton, null, fanRows[0], null, null);
        for (int i = 0; i < 3; i++) {
            nav("Fan " + FAN_NAMES[i], fanRows[i],
                    i == 0 ? fanBackButton : fanRows[i - 1],
                    i < 2 ? fanRows[i + 1] : null, null, null);
        }

        nav("LED Back", paletteBackButton, null, swatchViews[0], null, null);
        for (int r = 0; r < 4; r++) {
            for (int c = 0; c < 6; c++) {
                int idx = r * 6 + c;
                nav("LED " + SWATCH_NAMES[idx], swatchViews[idx],
                        r > 0 ? swatchViews[idx - 6]
                                : (c == 0 ? paletteBackButton : null),
                        r < 3 ? swatchViews[idx + 6] : ledBars[0],
                        c > 0 ? swatchViews[idx - 1] : null,
                        c < 5 ? swatchViews[idx + 1] : null);
            }
        }
        String[] barNames = {"LED R Red", "LED G Green",
                "LED B Blue", "LED Brightness"};
        for (int i = 0; i < 4; i++) {
            nav(barNames[i], ledBars[i],
                    i > 0 ? ledBars[i - 1] : swatchViews[18],
                    i < 3 ? ledBars[i + 1] : paletteOffButton,
                    null, null);
        }
        nav("LED Off", paletteOffButton, ledBars[3], null, null, null);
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
        b.setContentDescription(label);
        b.setOnClickListener(click);
        b.setOnTouchListener((v, e) -> {
            if (e.getAction() == android.view.MotionEvent.ACTION_DOWN) {
                selectedPanelView = v;
            }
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
            if (e.getAction() == android.view.MotionEvent.ACTION_DOWN) {
                selectedPanelView = v;
            }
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
            hudButtonIcon.setTint(on ? panelAccent : Theme.muted());
            hudButtonIcon.setMorph(on, QuickPanel.animationsEnabled(this));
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
        final long totalKb = RamClear.totalKb();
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
                // Countdown + sweep (code97): used GB ticks down
                // to the measured after value, accent sweep runs
                // across the RAM line, freed amount in status pill.
                if (heroRamView != null && totalKb > 0
                        && beforeKb >= 0 && afterKb >= 0
                        && QuickPanel.animationsEnabled(this)) {
                    double beforeUsed = (totalKb - beforeKb) / 1048576.0;
                    double afterUsed = (totalKb - afterKb) / 1048576.0;
                    double totalGb = totalKb / 1048576.0;
                    android.graphics.drawable.GradientDrawable sweepBg =
                            new android.graphics.drawable.GradientDrawable(
                                    android.graphics.drawable.GradientDrawable
                                            .Orientation.LEFT_RIGHT,
                                    new int[]{Theme.withAlpha(panelAccent, 120),
                                            Color.TRANSPARENT});
                    sweepBg.setCornerRadius(dpf(8));
                    android.graphics.drawable.ClipDrawable clip =
                            new android.graphics.drawable.ClipDrawable(
                                    sweepBg, Gravity.START,
                                    android.graphics.drawable.ClipDrawable
                                            .HORIZONTAL);
                    heroRamView.setBackground(clip);
                    ValueAnimator sweep = ValueAnimator.ofFloat(0f, 1f);
                    sweep.setDuration(900);
                    sweep.setInterpolator(EASE);
                    sweep.addUpdateListener(a -> {
                        float t = (float) a.getAnimatedValue();
                        clip.setLevel(Math.round(10000 * t));
                        if (heroRamView != null) {
                            double used = beforeUsed
                                    + (afterUsed - beforeUsed) * t;
                            int pct = (int) Math.round(
                                    100.0 * used / totalGb);
                            heroRamView.setText(String.format(Locale.US,
                                    "%.1f/%.1f GB (%d%%)",
                                    used, totalGb, pct));
                        }
                    });
                    sweep.addListener(
                            new android.animation.AnimatorListenerAdapter() {
                        @Override public void onAnimationEnd(
                                android.animation.Animator a) {
                            if (heroRamView != null) {
                                heroRamView.setBackground(null);
                                heroRamView.setText(lastRam);
                            }
                        }
                    });
                    sweep.start();
                } else {
                    updateHeroMeta(null, lastRam);
                }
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
        card.setPadding(dp(14), dp(4), dp(12), dp(4));
        makeFocusable(card, 16f);
        card.setContentDescription(ModeController.modeName(mode));
        card.setOnClickListener(v -> applyFromPanel(mode));
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        Icons.IconView modeIcon = new Icons.IconView(this,
                Icons.MODE_ICON_TYPES[mode], Theme.muted());
        LinearLayout.LayoutParams modeIconLp =
                new LinearLayout.LayoutParams(dp(21), dp(21));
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
        TextView subView = text(subtitle, 10, Theme.muted(), false);
        if (subtitle == null || subtitle.isEmpty())
            subView.setVisibility(View.GONE);
        if (mode == TuneEngine.MODE_CUSTOM) customCardSub = subView;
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
        // Active card stays translucent: the gliding pill behind it
        // carries the accent fill/border (ring stays separate).
        row.setBackground(glass(16,
                isActive ? Color.argb(0, 255, 255, 255) : Color.argb(40, 255, 255, 255),
                isActive ? 0f : 1f,
                isActive ? Color.argb(10, 255, 255, 255) : Color.argb(22, 255, 255, 255),
                isActive ? Color.argb(6, 255, 255, 255) : Color.argb(14, 255, 255, 255)));
        Icons.IconView check = checkViews[mode];
        check.setVisibility(isActive ? View.VISIBLE : View.INVISIBLE);
        if (modeIconViews[mode] != null) {
            modeIconViews[mode].setTint(isActive ? Theme.accent() : Theme.muted());
        }
    }


    private android.graphics.RectF cardRectInStack(View card) {
        if (card == null || modeStack == null) return null;
        // Layout offsets only, never screen location: during the
        // entrance the panel is translated/scaled and sections are
        // staggered, so screen coords baked that offset into the
        // pill and Custom sat shifted right/down vs Auto/Stock
        // after settling (Kenjiro code94 photo).
        float x = 0f, y = 0f;
        View v = card;
        while (v != null && v != modeStack) {
            x += v.getLeft();
            y += v.getTop();
            android.view.ViewParent parent = v.getParent();
            v = parent instanceof View ? (View) parent : null;
        }
        if (v == null) return null;
        return new android.graphics.RectF(x, y,
                x + card.getWidth(), y + card.getHeight());
    }

    private void placePill(android.graphics.RectF r) {
        if (modePill == null || r == null) return;
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams)
                modePill.getLayoutParams();
        lp.leftMargin = Math.round(r.left); lp.topMargin = Math.round(r.top);
        lp.width = Math.max(1, Math.round(r.width()));
        lp.height = Math.max(1, Math.round(r.height()));
        modePill.setLayoutParams(lp);
        modePill.setAlpha(1f);
    }

    /** Pill glides/stretches to the active mode; instant when
     *  Animations is off or on first layout. */
    private void moveModePill(int fromMode, int toMode, boolean first) {
        if (modePill == null || modeStack == null) return;
        if (toMode < 0 || modeRows[toMode] == null) {
            modePill.setAlpha(0f); return;
        }
        final View target = modeRows[toMode];
        target.post(() -> {
            if (modePill == null || !panelOpen) return;
            android.graphics.RectF to = cardRectInStack(target);
            if (to == null || to.width() <= 0) return;
            android.graphics.RectF from = (!first && fromMode >= 0
                    && modeRows[fromMode] != null)
                    ? cardRectInStack(modeRows[fromMode]) : null;
            if (pillAnimator != null) { pillAnimator.cancel(); pillAnimator = null; }
            if (from == null || !QuickPanel.animationsEnabled(this)) {
                placePill(to); return;
            }
            pillAnimator = ValueAnimator.ofFloat(0f, 1f);
            pillAnimator.setDuration(420); pillAnimator.setInterpolator(EASE);
            pillAnimator.addUpdateListener(a -> {
                float t = (float) a.getAnimatedValue();
                float stretch = (float) Math.sin(t * Math.PI) * dp(10);
                android.graphics.RectF r = new android.graphics.RectF(
                        from.left + (to.left - from.left) * t - stretch / 2f,
                        from.top + (to.top - from.top) * t,
                        from.right + (to.right - from.right) * t + stretch / 2f,
                        from.bottom + (to.bottom - from.bottom) * t);
                placePill(r);
            });
            pillAnimator.addListener(new android.animation.AnimatorListenerAdapter() {
                @Override public void onAnimationEnd(android.animation.Animator a) {
                    android.graphics.RectF exact = cardRectInStack(target);
                    if (exact != null) placePill(exact);
                }
            });
            pillAnimator.start();
        });
    }

    /** Slider + value bubble that only shows while adjusting. */
    private View wrapSlider(View bar, int index) {
        FrameLayout wrap = new FrameLayout(this);
        FrameLayout.LayoutParams barLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(34), Gravity.BOTTOM);
        wrap.addView(bar, barLp);
        TextView bubble = text("", 11, Theme.onAccent(), true);
        bubble.setGravity(Gravity.CENTER);
        bubble.setPadding(dp(7), dp(2), dp(7), dp(2));
        bubble.setBackground(glass(99, Theme.accent(), 0f,
                Theme.accent(), Theme.accent2()));
        bubble.setAlpha(0f);
        sliderBubbles[index] = bubble;
        wrap.addView(bubble, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(20),
                Gravity.TOP | Gravity.START));
        return wrap;
    }

    private void showSliderBubble(int index, int percent) {
        TextView bubble = sliderBubbles[index];
        if (bubble == null) return;
        bubble.setText(percent + "%");
        bubble.post(() -> {
            View parent = (View) bubble.getParent();
            if (parent == null) return;
            // Bubble center sits over the fill edge (the knob
            // centerline), clamped so it never leaves the pill.
            float inset = dpf(1.5f);
            float edge = inset + (parent.getWidth() - inset * 2f)
                    * Math.max(0, Math.min(100, percent)) / 100f;
            float x = Math.max(0f, Math.min(
                    parent.getWidth() - bubble.getWidth(),
                    edge - bubble.getWidth() / 2f));
            bubble.setTranslationX(x);
        });
        boolean animate = QuickPanel.animationsEnabled(this);
        bubble.animate().cancel();
        if (animate) {
            bubble.setScaleX(0.7f); bubble.setScaleY(0.7f);
            bubble.animate().alpha(1f).scaleX(1f).scaleY(1f)
                    .setDuration(160).setInterpolator(EASE).start();
        } else bubble.setAlpha(1f);
        if (sliderBubbleHide[index] != null)
            handler.removeCallbacks(sliderBubbleHide[index]);
        sliderBubbleHide[index] = () -> {
            if (sliderBubbles[index] == null) return;
            if (QuickPanel.animationsEnabled(this))
                sliderBubbles[index].animate().alpha(0f).scaleX(0.8f)
                        .scaleY(0.8f).setDuration(200)
                        .setInterpolator(EASE).start();
            else sliderBubbles[index].setAlpha(0f);
        };
        handler.postDelayed(sliderBubbleHide[index], 750);
    }

    private void refreshAutoCardSub() {
        if (autoCardSub != null) autoCardSub.setText("Target "
                + AutoFps.target(this) + " FPS");
    }

    private void refreshAllRows() {
        for (int i = 0; i < 6; i++) refreshRow(i);
        refreshAutoCardSub();
        if (customCardSub != null) {
            customCardSub.setText(customCardSubtitle());
        }
        if (activeMode != prevActiveMode) {
            boolean first = prevActiveMode == -2;
            int fromMode = prevActiveMode;
            prevActiveMode = activeMode;
            moveModePill(fromMode, activeMode, first);
            if (!first && activeMode >= 0 && modeRows[activeMode] != null
                    && QuickPanel.animationsEnabled(this)) {
                // No card scale pop: scaling the active card made
                // it overlap its neighbor and read off-center
                // (Custom over Auto, Kenjiro code94 photo). The
                // pill glide + check pulse carry the motion.
                View card = modeRows[activeMode];
                card.setScaleX(1f); card.setScaleY(1f);
                card.setTranslationX(0f); card.setTranslationY(0f);
                View check = checkViews[activeMode];
                if (check != null) {
                    check.setScaleX(1f); check.setScaleY(1f);
                }
                if (tempArcView != null) {
                    tempArcView.animate().scaleX(1.07f).scaleY(1.07f).setDuration(170)
                            .setInterpolator(EASE)
                            .withEndAction(() -> tempArcView.animate()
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
                        // Number ticks to the new value (code97).
                        float target = (float) snap.displayFps;
                        if (fpsTickAnim != null) fpsTickAnim.cancel();
                        if (!QuickPanel.animationsEnabled(this)
                                || displayedFps < 0
                                || Math.abs(target - displayedFps) < 1f) {
                            displayedFps = target;
                            fpsView.setText(String.format(Locale.US,
                                    "%.0f FPS", target));
                        } else {
                            final float from = displayedFps;
                            fpsTickAnim = ValueAnimator.ofFloat(0f, 1f);
                            fpsTickAnim.setDuration(500);
                            fpsTickAnim.setInterpolator(EASE);
                            fpsTickAnim.addUpdateListener(a -> {
                                displayedFps = from + (target - from)
                                        * (float) a.getAnimatedValue();
                                if (fpsView != null) fpsView.setText(
                                        String.format(Locale.US,
                                                "%.0f FPS", displayedFps));
                            });
                            fpsTickAnim.start();
                        }
                    } else {
                        displayedFps = -1f;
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

    /**
     * Frequency bars from the active mode / Auto step (code93).
     * Bar end = prime CPU + GPU limit ColdTune sets, percent =
     * that limit vs Stock (clock limit, not an FPS promise).
     * Portal values: Cold 1.84 GHz 62% / 475 MHz 70%, Balanced
     * 2.09 71% / 550 81%, Performance 2.48 84% / 615 90%,
     * Stock 2.96 100% / 680 100%; Auto follows its live step.
     * Called from updateHeroMeta, so optimistic mode switches
     * and Auto steps animate the bars; unchanged limits no-op.
     */
    private void updateFrequencyBars(boolean snap) {
        if (cpuFreqBar == null || gpuFreqBar == null) return;
        int keyMode = activeMode >= 0 ? activeMode : TuneEngine.MODE_STOCK;
        int key = keyMode * 1000 + (keyMode == TuneEngine.MODE_AUTO
                ? Math.max(0, Math.min(AutoFps.STEPS - 1, AutoFps.step))
                : keyMode == TuneEngine.MODE_CUSTOM
                ? TuneEngine.customCpuStep(this) * 10
                        + TuneEngine.customGpuStep(this) : 0);
        // Tick calls this every second; only mode/Auto-step
        // changes recompute limits (OP3 Auto caps read a snapshot).
        if (!snap && key == lastFreqKey) return;
        lastFreqKey = key;
        long[] stockCaps = TuneEngine.stockCaps();
        long stockCpu = stockCaps[stockCaps.length - 1];
        long stockGpu = TuneEngine.stockGpu();
        long cpuLimit;
        long gpuLimit;
        int mode = activeMode >= 0 ? activeMode : TuneEngine.MODE_STOCK;
        if (mode == TuneEngine.MODE_AUTO) {
            int step = Math.max(0, Math.min(AutoFps.STEPS - 1, AutoFps.step));
            long[] caps = TuneEngine.autoCaps(this, step);
            cpuLimit = caps[caps.length - 1];
            gpuLimit = TuneEngine.autoGpu(this, step);
        } else if (mode == TuneEngine.MODE_STOCK) {
            cpuLimit = stockCpu;
            gpuLimit = stockGpu;
        } else if (mode == TuneEngine.MODE_CUSTOM) {
            long[] caps = TuneEngine.customCaps(this);
            cpuLimit = caps[caps.length - 1];
            gpuLimit = TuneEngine.customGpu(this);
        } else {
            long[] caps = TuneEngine.modeCaps(mode);
            cpuLimit = caps[caps.length - 1];
            gpuLimit = TuneEngine.modeGpu(mode);
        }
        if (cpuLimit <= 0) cpuLimit = stockCpu;
        if (gpuLimit <= 0) gpuLimit = stockGpu;
        if (snap || cpuLimit != lastCpuLimitKhz) {
            lastCpuLimitKhz = cpuLimit;
            cpuFreqNow.setText(String.format(Locale.US,
                    "%d%% of Stock",
                    Math.round(cpuLimit * 100.0 / stockCpu)));
            cpuFreqBar.setLimit((float) cpuLimit / stockCpu, snap);
            cpuFreqBar.setContentDescription("CPU "
                    + cpuFreqNow.getText());
        }
        if (snap || gpuLimit != lastGpuLimitHz) {
            lastGpuLimitHz = gpuLimit;
            gpuFreqNow.setText(String.format(Locale.US,
                    "%d%% of Stock",
                    Math.round(gpuLimit * 100.0 / stockGpu)));
            gpuFreqBar.setLimit((float) gpuLimit / stockGpu, snap);
            gpuFreqBar.setContentDescription("GPU "
                    + gpuFreqNow.getText());
        }
    }

    /**
     * Live white lines from real current frequencies, read at the
     * existing 1 s hero tick (updateStats) only while the panel
     * is open: two direct sysfs reads, no PServer transact, no
     * extra timer. Unreadable node = line and "now" hidden.
     */
    private void updateLiveFrequency() {
        if (cpuFreqBar == null || gpuFreqBar == null) return;
        long[] live = TuneEngine.readLiveFreq();
        long[] stockCaps = TuneEngine.stockCaps();
        long stockCpu = stockCaps[stockCaps.length - 1];
        long stockGpu = TuneEngine.stockGpu();
        if (live[0] > 0) {
            cpuFreqBar.setLive((float) live[0] / stockCpu);
            cpuFreqValue.setText(String.format(Locale.US,
                    "%.2f GHz", live[0] / 1_000_000.0));
        } else {
            cpuFreqBar.setLive(-1f);
            cpuFreqValue.setText("\u2014 GHz");
        }
        if (live[1] > 0) {
            gpuFreqBar.setLive((float) live[1] / stockGpu);
            gpuFreqValue.setText(String.format(Locale.US,
                    "%d MHz", live[1] / 1_000_000));
        } else {
            gpuFreqBar.setLive(-1f);
            gpuFreqValue.setText("\u2014 MHz");
        }
    }

    private void updateHeroMeta(String watts, String ram) {
        updateFrequencyBars(false);
        // No mode name upper right (code94): RAM line under FPS
        // and, for Auto, the same 8 dots as the HUD.
        if (ram != null && heroRamView != null
                && !ram.equals(heroRamView.getText().toString())) {
            heroRamView.setText(ram);
        }
        boolean auto = activeMode == TuneEngine.MODE_AUTO;
        if (heroDotsView != null) {
            heroDotsView.setVisibility(auto ? View.VISIBLE : View.GONE);
            if (auto) {
                heroDotsView.setStep(AutoFps.step, panelAccent,
                        Theme.accent2(), Theme.muted());
                if (AutoFps.lastChangeAtMs != heroDotsChangeAtMs) {
                    boolean first = heroDotsChangeAtMs < 0;
                    heroDotsChangeAtMs = AutoFps.lastChangeAtMs;
                    if (!first) {
                        heroDotsView.wave(prevAutoStep, AutoFps.step,
                                QuickPanel.animationsEnabled(this));
                    }
                }
                prevAutoStep = AutoFps.step;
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
        row.setContentDescription(title);
        row.setOnClickListener(v -> open.run());
        row.setOnTouchListener((v, e) -> {
            if (e.getAction() == android.view.MotionEvent.ACTION_DOWN) {
                selectedPanelView = v;
            }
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
                ViewGroup.LayoutParams.MATCH_PARENT, dp(44));
        lp.topMargin = dp(5);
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
        back.setContentDescription("Back");
        return back;
    }

    private View buildFanMenuRow() {
        fanRowValue = text("—", 14, Theme.accent(), true);
        fanMenuRow = menuRow(Icons.FAN, "Fan", fanRowValue, this::openFanMenu);
        fanRowIcon = (Icons.IconView) ((LinearLayout) fanMenuRow).getChildAt(0);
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
        fanBackButton = back;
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

        String[] subs = {"", "", ""};
        for (int i = 0; i < 3; i++) {
            final int idx = i;
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(18), dp(8), dp(14), dp(8));
            makeFocusable(row, 20f);
            row.setContentDescription("Fan " + FAN_NAMES[i]);
            row.setOnClickListener(v -> applyFan(idx));
            LinearLayout labels = new LinearLayout(this);
            labels.setOrientation(LinearLayout.VERTICAL);
            labels.addView(text(FAN_NAMES[i], 17, Theme.text(), true));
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
        // No submenu footer either (code94).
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
    /** Sections to stagger: a ScrollView cascades its content rows. */
    private java.util.List<View> cascadeSections(View incoming) {
        java.util.List<View> out = new java.util.ArrayList<>();
        View group = incoming;
        if (incoming instanceof ScrollView
                && ((ScrollView) incoming).getChildCount() > 0) {
            group = ((ScrollView) incoming).getChildAt(0);
        }
        if (group instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) group;
            for (int i = 0; i < g.getChildCount(); i++) out.add(g.getChildAt(i));
        }
        return out;
    }

    private void swapViews(View incoming, View outgoing, boolean cascade) {
        swapViews(incoming, outgoing, cascade, null);
    }

    /**
     * Custom morph (code97): incoming layer grows out of the
     * anchor card (Custom card <-> Custom tune menu), outgoing
     * shrinks back toward it. Ring hidden during the morph and
     * lands on the target after, same settle guard as swapViews.
     */
    private void swapViews(View incoming, View outgoing, boolean cascade,
                           View anchor) {
        final int gen = ++swapGeneration;
        boolean animate = QuickPanel.animationsEnabled(this);
        ringSettleUntilMs = android.os.SystemClock.uptimeMillis()
                + (animate ? 330 : 0);
        if (ring != null) ring.hideForTouch();
        incoming.animate().cancel();
        outgoing.animate().cancel();
        if (cascade) {
            for (View sec : cascadeSections(incoming)) {
                sec.animate().cancel();
            }
        }
        if (!animate) {
            incoming.setAlpha(1f);
            incoming.setTranslationY(0f);
            incoming.setScaleX(1f);
            incoming.setScaleY(1f);
            incoming.setVisibility(View.VISIBLE);
            outgoing.setVisibility(View.GONE);
            outgoing.setAlpha(1f);
            outgoing.setTranslationY(0f);
            outgoing.setScaleX(1f);
            outgoing.setScaleY(1f);
            return;
        }
        // Prepare first, reveal second.
        incoming.setAlpha(0f);
        incoming.setTranslationY(anchor != null ? 0f : dpf(8));
        if (anchor != null) {
            int[] aLoc = new int[2];
            int[] iLoc = new int[2];
            anchor.getLocationOnScreen(aLoc);
            // Incoming may still be GONE (no layout): both layers
            // share the stack bounds, so measure from whichever
            // layer is currently visible.
            View ref = outgoing.getVisibility() == View.VISIBLE
                    ? outgoing : incoming;
            ref.getLocationOnScreen(iLoc);
            float px = aLoc[0] - iLoc[0] + anchor.getWidth() / 2f;
            float py = aLoc[1] - iLoc[1] + anchor.getHeight() / 2f;
            if (ref.getWidth() > 0) {
                px = Math.max(0f, Math.min(ref.getWidth(), px));
                py = Math.max(0f, Math.min(ref.getHeight(), py));
            }
            incoming.setPivotX(px);
            incoming.setPivotY(py);
            incoming.setScaleX(0.88f);
            incoming.setScaleY(0.88f);
            outgoing.setPivotX(px);
            outgoing.setPivotY(py);
        }
        if (cascade) {
            for (View sec : cascadeSections(incoming)) {
                sec.setAlpha(0f);
                sec.setTranslationY(dpf(8));
            }
        }
        incoming.setVisibility(View.VISIBLE);
        incoming.postOnAnimation(() -> {
            if (gen != swapGeneration) return;
            incoming.animate().alpha(1f).translationY(0f)
                    .scaleX(1f).scaleY(1f).setDuration(340)
                    .setInterpolator(EASE).start();
            if (cascade) {
                java.util.List<View> secs = cascadeSections(incoming);
                for (int i = 0; i < secs.size(); i++) {
                    secs.get(i).animate().alpha(1f).translationY(0f)
                            .setDuration(300).setStartDelay(35L * i)
                            .setInterpolator(EASE).start();
                }
            }
            outgoing.animate().alpha(0f)
                    .scaleX(anchor != null ? 0.96f : 1f)
                    .scaleY(anchor != null ? 0.96f : 1f)
                    .setDuration(260)
                    .setInterpolator(EASE)
                    .withEndAction(() -> {
                        if (gen != swapGeneration) return;
                        outgoing.setVisibility(View.GONE);
                        outgoing.setAlpha(1f);
                        outgoing.setTranslationY(0f);
                        outgoing.setScaleX(1f);
                        outgoing.setScaleY(1f);
                    }).start();
        });
    }


    // ---------- Custom tune layer (code94) ----------

    private String customCardSubtitle() {
        long[] caps = TuneEngine.customCaps(this);
        long prime = caps[caps.length - 1];
        return String.format(Locale.US, "%.2f GHz · %d MHz",
                prime / 1_000_000.0, TuneEngine.customGpu(this) / 1_000_000);
    }

    private LinearLayout buildCustomMenu() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout back = backButton();
        customBackButton = back;
        back.setOnClickListener(v -> closeCustomMenu());
        head.addView(back, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(36)));
        Icons.IconView icon = new Icons.IconView(this, Icons.SLIDERS,
                Theme.accent());
        LinearLayout.LayoutParams iconLp =
                new LinearLayout.LayoutParams(dp(28), dp(28));
        iconLp.leftMargin = dp(12);
        iconLp.rightMargin = dp(8);
        head.addView(icon, iconLp);
        head.addView(text("Custom tune", 17, Theme.text(), true),
                new LinearLayout.LayoutParams(0,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(head, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(44)));

        customCpuBar = makeSeekBar(0);
        customCpuBar.setMax(TuneEngine.CUSTOM_CPU_STEPS - 1);
        customCpuBar.setContentDescription("Custom CPU limit");
        customCpuValue = text("", 14, Theme.text(), true);
        root.addView(buildCustomSliderRow("CPU limit", customCpuBar,
                customCpuValue, 0, "1.84 GHz coolest", "2.96 GHz Stock"));
        customGpuBar = makeSeekBar(0);
        customGpuBar.setMax(TuneEngine.CUSTOM_GPU_STEP_COUNT - 1);
        customGpuBar.setContentDescription("Custom GPU limit");
        customGpuValue = text("", 14, Theme.text(), true);
        root.addView(buildCustomSliderRow("GPU limit", customGpuBar,
                customGpuValue, 1, "348 MHz coolest", "680 MHz Stock"));

        SeekBar.OnSeekBarChangeListener draftListener =
                new SeekBar.OnSeekBarChangeListener() {
                    @Override public void onProgressChanged(
                            SeekBar bar, int p, boolean fromUser) {
                        updateCustomLabels();
                        if (fromUser) {
                            showCustomBubble(bar == customCpuBar ? 0 : 1);
                        }
                    }
                    @Override public void onStartTrackingTouch(SeekBar bar) { }
                    @Override public void onStopTrackingTouch(SeekBar bar) { }
                };
        customCpuBar.setOnSeekBarChangeListener(draftListener);
        customGpuBar.setOnSeekBarChangeListener(draftListener);

        customFeelView = text("", 13, Theme.text(), false);
        customFeelView.setPadding(dp(14), dp(10), dp(14), dp(10));
        customFeelView.setBackground(glass(16,
                Color.argb(46, 255, 255, 255), 1f,
                Color.argb(28, 255, 255, 255), Color.argb(16, 255, 255, 255)));
        LinearLayout.LayoutParams feelLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        feelLp.topMargin = dp(12);
        root.addView(customFeelView, feelLp);

        LinearLayout starts = new LinearLayout(this);
        starts.setOrientation(LinearLayout.HORIZONTAL);
        customStartCold = actionButton("Start Cold",
                v -> setCustomDraft(0, 2));
        starts.addView(customStartCold,
                new LinearLayout.LayoutParams(0, dp(42), 1f));
        customStartBalanced = actionButton("Start Balanced",
                v -> setCustomDraft(TuneEngine.CUSTOM_DEFAULT_CPU_STEP,
                        TuneEngine.CUSTOM_DEFAULT_GPU_STEP));
        LinearLayout.LayoutParams balLp =
                new LinearLayout.LayoutParams(0, dp(42), 1f);
        balLp.leftMargin = dp(8);
        starts.addView(customStartBalanced, balLp);
        customStartPerformance = actionButton("Start Performance",
                v -> setCustomDraft(5, 4));
        LinearLayout.LayoutParams perfLp =
                new LinearLayout.LayoutParams(0, dp(42), 1f);
        perfLp.leftMargin = dp(8);
        starts.addView(customStartPerformance, perfLp);
        LinearLayout.LayoutParams startsLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(42));
        startsLp.topMargin = dp(12);
        root.addView(starts, startsLp);

        customApplyButton = actionButton(Icons.CHECK, "Apply Custom",
                v -> applyCustomFromMenu());
        customApplyButton.setBackground(glass(16,
                Theme.withAlpha(Theme.accent(), 220), 1.4f,
                Theme.withAlpha(Theme.accent(), 80),
                Theme.withAlpha(Theme.accent2(), 52)));
        LinearLayout.LayoutParams applyLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48));
        applyLp.topMargin = dp(10);
        root.addView(customApplyButton, applyLp);
        syncCustomDraftFromSaved();
        return root;
    }

    private LinearLayout buildCustomSliderRow(String label, SeekBar bar,
                                              TextView value, int bubbleIndex,
                                              String low, String high) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.VERTICAL);
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.addView(text(label, 14, Theme.text(), true),
                new LinearLayout.LayoutParams(0,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        value.setGravity(Gravity.END);
        head.addView(value);
        row.addView(head, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(22)));
        FrameLayout wrap = new FrameLayout(this);
        wrap.addView(bar, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(38), Gravity.BOTTOM));
        TextView bubble = text("", 11, Theme.onAccent(), true);
        bubble.setGravity(Gravity.CENTER);
        bubble.setPadding(dp(7), dp(2), dp(7), dp(2));
        bubble.setBackground(glass(99, Theme.accent(), 0f,
                Theme.accent(), Theme.accent2()));
        bubble.setAlpha(0f);
        bubble.setFocusable(false);
        bubble.setClickable(false);
        customBubbles[bubbleIndex] = bubble;
        wrap.addView(bubble, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(20),
                Gravity.TOP | Gravity.START));
        row.addView(wrap, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(54)));
        LinearLayout scale = new LinearLayout(this);
        scale.setOrientation(LinearLayout.HORIZONTAL);
        scale.addView(text(low, 10, Theme.muted(), false),
                new LinearLayout.LayoutParams(0,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView highView = text(high, 10, Theme.muted(), false);
        highView.setGravity(Gravity.END);
        scale.addView(highView);
        row.addView(scale, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(14)));
        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        rowLp.topMargin = dp(14);
        row.setLayoutParams(rowLp);
        return row;
    }

    private void syncCustomDraftFromSaved() {
        if (customCpuBar == null || customGpuBar == null) return;
        customCpuBar.setProgress(TuneEngine.customCpuStep(this));
        customGpuBar.setProgress(TuneEngine.customGpuStep(this));
        updateCustomLabels();
    }

    private void setCustomDraft(int cpuStep, int gpuStep) {
        if (customCpuBar == null || customGpuBar == null) return;
        customCpuBar.setProgress(cpuStep);
        customGpuBar.setProgress(gpuStep);
        updateCustomLabels();
        showCustomBubble(0);
        showCustomBubble(1);
    }

    private void updateCustomLabels() {
        if (customCpuBar == null || customGpuBar == null) return;
        int cpuStep = customCpuBar.getProgress();
        int gpuStep = customGpuBar.getProgress();
        long[] caps = TuneEngine.customCapsForStep(this, cpuStep);
        long prime = caps[caps.length - 1];
        long gpu = TuneEngine.customGpuForStep(this, gpuStep);
        long[] stockCaps = TuneEngine.stockCaps();
        long stockCpu = stockCaps[stockCaps.length - 1];
        if (customCpuValue != null) {
            customCpuValue.setText(String.format(Locale.US,
                    "%.2f GHz · %d%% of Stock", prime / 1_000_000.0,
                    Math.round(prime * 100.0 / stockCpu)));
        }
        if (customGpuValue != null) {
            customGpuValue.setText(String.format(Locale.US,
                    "%d MHz · %d%% of Stock", gpu / 1_000_000,
                    Math.round(gpu * 100.0 / TuneEngine.stockGpu())));
        }
        if (customFeelView != null) {
            String feel;
            if (cpuStep == 0 || gpuStep <= 1) {
                feel = "Very low. Games may stutter.";
            } else if (prime <= 1843200L && gpu <= 475000000L) {
                feel = "Cold feel. Coolest and quietest, some games may drop FPS.";
            } else if (prime >= 2476800L && gpu >= 615000000L) {
                feel = "Performance feel. Fast, warmer, shorter battery.";
            } else if (prime < 2092800L && gpu >= 550000000L) {
                feel = "Smart custom: CPU kept cool, GPU kept high for FPS.";
            } else if (prime >= 2227200L && gpu <= 475000000L) {
                feel = "CPU-heavy custom: good for emulation logic, GPU kept cool.";
            } else {
                feel = "Balanced feel. Cooler than Stock, still fast.";
            }
            customFeelView.setText(feel);
        }
    }

    private void showCustomBubble(int index) {
        TextView bubble = customBubbles[index];
        SeekBar bar = index == 0 ? customCpuBar : customGpuBar;
        if (bubble == null || bar == null) return;
        if (index == 0) {
            long[] caps = TuneEngine.customCapsForStep(
                    this, bar.getProgress());
            bubble.setText(String.format(Locale.US, "%.2f GHz",
                    caps[caps.length - 1] / 1_000_000.0));
        } else {
            bubble.setText(String.format(Locale.US, "%d MHz",
                    TuneEngine.customGpuForStep(this, bar.getProgress())
                            / 1_000_000));
        }
        bubble.post(() -> {
            View parent = (View) bubble.getParent();
            if (parent == null || bar.getMax() <= 0) return;
            float frac = bar.getProgress() / (float) bar.getMax();
            float x = (parent.getWidth() - bubble.getWidth()) * frac;
            bubble.setTranslationX(Math.max(0f, x));
        });
        bubble.animate().cancel();
        if (QuickPanel.animationsEnabled(this)) {
            bubble.setScaleX(0.7f); bubble.setScaleY(0.7f);
            bubble.animate().alpha(1f).scaleX(1f).scaleY(1f)
                    .setDuration(160).setInterpolator(EASE).start();
        } else bubble.setAlpha(1f);
        if (customBubbleHide[index] != null) {
            handler.removeCallbacks(customBubbleHide[index]);
        }
        customBubbleHide[index] = () -> {
            if (customBubbles[index] == null) return;
            if (QuickPanel.animationsEnabled(this)) {
                customBubbles[index].animate().alpha(0f)
                        .scaleX(0.8f).scaleY(0.8f).setDuration(200)
                        .setInterpolator(EASE).start();
            } else customBubbles[index].setAlpha(0f);
        };
        handler.postDelayed(customBubbleHide[index], 750);
    }

    private void openCustomMenu() {
        if (customOpen || customView == null) return;
        customOpen = true;
        syncCustomDraftFromSaved();
        if (customScroll != null) customScroll.scrollTo(0, 0);
        swapViews(customScroll, mainScroll, true,
                modeRows[TuneEngine.MODE_CUSTOM]);
        customView.post(() -> focusPanelView(customCpuBar));
    }

    private void closeCustomMenu() {
        if (!customOpen) return;
        customOpen = false;
        swapViews(mainScroll, customScroll, false,
                modeRows[TuneEngine.MODE_CUSTOM]);
        mainScroll.post(() ->
                focusPanelView(modeRows[TuneEngine.MODE_CUSTOM]));
    }

    private void applyCustomFromMenu() {
        if (busy || customCpuBar == null || customGpuBar == null) return;
        final int cpuStep = customCpuBar.getProgress();
        final int gpuStep = customGpuBar.getProgress();
        final int prevCpu = TuneEngine.customCpuStep(this);
        final int prevGpu = TuneEngine.customGpuStep(this);
        TuneEngine.setCustomProfile(this, cpuStep, gpuStep);
        busy = true;
        activeMode = TuneEngine.MODE_CUSTOM;
        refreshAllRows();
        updateFrequencyBars(false);
        setStatus("Applying Custom… verifying.", Theme.muted());
        new Thread(() -> {
            TuneEngine.Result r = ModeController.applyVerified(
                    this, TuneEngine.MODE_CUSTOM, line -> { });
            handler.post(() -> {
                busy = false;
                if (!panelOpen) return;
                if (r.success) {
                    activeMode = TuneEngine.MODE_CUSTOM;
                    refreshAllRows();
                    updateFrequencyBars(false);
                    try { ColdTuneService.start(this, TuneEngine.MODE_CUSTOM); }
                    catch (Exception ignored) { }
                    setStatus("Custom active.", Theme.accent());
                    closeCustomMenu();
                    handler.postDelayed(() ->
                            drawVerifiedCheck(TuneEngine.MODE_CUSTOM), 380);
                } else {
                    // Failed apply must not replace the saved profile.
                    TuneEngine.setCustomProfile(this, prevCpu, prevGpu);
                    setStatus(ModeController.english(r.message),
                            Theme.danger());
                    refreshActiveMode();
                }
            });
        }, "coldtune-quick-custom").start();
    }

    private void openFanMenu() {
        if (fanOpen || fanView == null) return;
        fanOpen = true;
        refreshFan();
        updateFanSpin();
        if (fanScroll != null) fanScroll.scrollTo(0, 0);
        swapViews(fanScroll, mainScroll, true);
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
        swapViews(mainScroll, fanScroll, false);
        updateFanSpin();
        refreshFan();
        mainScroll.post(() -> {
            focusPanelView(fanMenuRow);
        });
    }

    /**
     * Fan spin ONLY inside the Fan submenu (Kenjiro code98: the
     * moving icon on the main quick menu was distracting). The main
     * Fan row icon is always static. Speed follows fanMode, which
     * applyFan sets optimistically, so a preset tap changes the
     * spin in the same visit.
     */
    private void updateFanSpin() {
        boolean animate = panelOpen && fanOpen
                && QuickPanel.animationsEnabled(this);
        int idx = indexOf(FAN_VALUES, fanMode);
        long duration = idx == 0 ? 4500L : idx == 2 ? 900L : 2400L;
        if (fanRowIcon != null) fanRowIcon.setSpinning(false);
        if (fanTitleIcon != null) {
            if (animate) fanTitleIcon.setSpinning(true, duration);
            else fanTitleIcon.setSpinning(false);
        }
    }

    private void refreshFan() {
        fanMode = readFanMode();
        updateFanSpin();
        refreshFanRows();
    }

    private void refreshFanRows() {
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
        if (fanBusy) return;
        // Mark ownership even when re-selecting the current mode,
        // so restore protects this choice too (code96).
        FanRestore.save(this, FAN_VALUES[idx]);
        if (fanMode == FAN_VALUES[idx]) {
            setStatus("Fan " + FAN_NAMES[idx] + ".", Theme.accent());
            refreshFan();
            return;
        }
        fanBusy = true;
        // Optimistic (code98): selected row/check and submenu spin
        // speed change on tap; refreshFan() after readback corrects
        // them if the write fails.
        fanMode = FAN_VALUES[idx];
        refreshFanRows();
        updateFanSpin();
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
        ledRowIcon = (Icons.IconView) ((LinearLayout) ledMenuRow).getChildAt(0);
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
        // Synchronous owned save (code96): apply() + panel-open
        // callback gating lost the choice on restart.
        LedRestore.save(this, ledChoice, ledCustom,
                ledRgb[0], ledRgb[1], ledRgb[2], ledBrightness);
    }

    /**
     * LED crossfade (code97): panel accent melts into the picked
     * color; with Match LED on, Theme reloads from the saved
     * choice so the whole app follows. Off/black keeps accent.
     */
    private void crossfadeLedAccent(int r, int g, int b) {
        if (r + g + b <= 24) return;
        float[] hsv = new float[3];
        Color.RGBToHSV(r, g, b, hsv);
        hsv[1] = Math.max(hsv[1], 0.45f);
        hsv[2] = Math.max(hsv[2], 0.82f);
        final int target = Color.HSVToColor(hsv);
        final int from = panelAccent;
        if (ledAccentAnim != null) ledAccentAnim.cancel();
        if (!QuickPanel.animationsEnabled(this) || from == target) {
            applyPanelAccent(target);
            return;
        }
        ledAccentAnim = ValueAnimator.ofFloat(0f, 1f);
        ledAccentAnim.setDuration(600);
        ledAccentAnim.setInterpolator(EASE);
        ledAccentAnim.addUpdateListener(a -> applyPanelAccent(
                Theme.blend(from, target, (float) a.getAnimatedValue())));
        ledAccentAnim.start();
    }

    private void applyPanelAccent(int accent) {
        panelAccent = accent;
        int accent2 = Theme.blend(accent, Theme.text(), 0.35f);
        if (modePill != null) {
            modePill.setBackground(glass(16, Theme.withAlpha(accent, 235),
                    1.6f, Theme.withAlpha(accent, 92),
                    Theme.withAlpha(accent2, 58)));
        }
        if (cpuFreqBar != null) cpuFreqBar.setColors(accent, accent2);
        if (gpuFreqBar != null) gpuFreqBar.setColors(accent2,
                Theme.blend(accent2, Theme.text(), 0.45f));
        if (heroDotsView != null) heroDotsView.setStep(AutoFps.step,
                accent, accent2, Theme.muted());
        if (tempArcView != null && displayedTemp >= 0) {
            tempArcView.setTemp(displayedTemp, false, accent, Theme.muted());
        }
        if (fanRowIcon != null) fanRowIcon.setTint(accent);
        if (ledRowIcon != null) ledRowIcon.setTint(accent);
        if (fanRowValue != null) fanRowValue.setTextColor(accent);
        if (ledRowValue != null) ledRowValue.setTextColor(accent);
        for (int i = 0; i < checkViews.length; i++) {
            if (checkViews[i] != null) checkViews[i].setTint(accent);
            if (modeIconViews[i] != null && i == activeMode) {
                modeIconViews[i].setTint(accent);
            }
        }
        if (fpsView != null) fpsView.setTextColor(accent);
        refreshHudButton();
    }

    private void applyLedRgb(final String label, final int quickIdx) {
        // Durable save at selection time (code96), even if the
        // hardware write queues behind a busy apply.
        LedRestore.save(this, quickIdx, ledCustom,
                ledRgb[0], ledRgb[1], ledRgb[2], ledBrightness);
        if (Theme.matchLed()) Theme.load(this);
        crossfadeLedAccent(ledRgb[0], ledRgb[1], ledRgb[2]);
        if (ledBusy) {
            // Queue latest color: sliders/swatches stay live.
            handler.removeCallbacks(ledApplyPending);
            ledApplyPending = () -> applyLedRgb(label, quickIdx);
            handler.postDelayed(ledApplyPending, 250);
            return;
        }
        ledBusy = true;
        setStatus("LED " + label + "…", Theme.muted());
        // Snapshot + durable save BEFORE the hardware write: the
        // user's choice survives a kill/restart mid-apply and is
        // restored automatically (code96).
        final int snapR = ledRgb[0], snapG = ledRgb[1], snapB = ledRgb[2];
        final int snapBright = ledBrightness;
        final boolean snapCustom = ledCustom;
        LedRestore.save(this, quickIdx, snapCustom,
                snapR, snapG, snapB, snapBright);
        final int[] eff = new int[]{
                Math.round(snapR * snapBright / 100f),
                Math.round(snapG * snapBright / 100f),
                Math.round(snapB * snapBright / 100f)};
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
                if (sent && (!readable || matches)) {
                    ledChoice = quickIdx;
                    // Already saved synchronously before the write;
                    // closing the panel mid-apply no longer loses it.
                    if (!panelOpen) return;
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
        if (paletteScroll != null) paletteScroll.scrollTo(0, 0);
        swapViews(paletteScroll, mainScroll, true);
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
        customOpen = false;
        customOpen = false;
        swapViews(mainScroll, paletteScroll, false);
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
        paletteBackButton = back;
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
                        View ripple = swatchRipples[idx];
                        if (ripple != null) {
                            ripple.animate().cancel();
                            ripple.setScaleX(0.7f); ripple.setScaleY(0.7f);
                            ripple.setAlpha(0.9f);
                            ripple.animate().scaleX(1.3f).scaleY(1.3f)
                                    .alpha(0f).setDuration(480)
                                    .setInterpolator(EASE).start();
                        }
                    }
                    applyLedRgb(SWATCH_NAMES[idx], -1);
                });
                FrameLayout.LayoutParams swLp = new FrameLayout.LayoutParams(dp(38), dp(38));
                swLp.gravity = Gravity.CENTER;
                cell.addView(sw, swLp);
                View ripple = new View(this);
                GradientDrawable rippleBg = new GradientDrawable();
                rippleBg.setShape(GradientDrawable.OVAL);
                rippleBg.setColor(Color.TRANSPARENT);
                rippleBg.setStroke(dp(2f), Color.WHITE);
                ripple.setBackground(rippleBg);
                ripple.setAlpha(0f);
                ripple.setFocusable(false);
                ripple.setClickable(false);
                FrameLayout.LayoutParams rippleLp =
                        new FrameLayout.LayoutParams(dp(38), dp(38));
                rippleLp.gravity = Gravity.CENTER;
                cell.addView(ripple, rippleLp);
                swatchRipples[idx] = ripple;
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
            bar.setContentDescription(labels[i]);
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

        // Actions: Off only. Exactly one Back in LED (header,
        // code98 — Kenjiro found two). Off takes the full row;
        // height unchanged at 42dp.
        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        paletteOffButton = actionButton("Off", v -> {
            ledRgb[0] = 0; ledRgb[1] = 0; ledRgb[2] = 0;
            ledCustom = false;
            syncPaletteControls();
            applyLedRgb("Off", 0);
        });
        actions.addView(paletteOffButton,
                new LinearLayout.LayoutParams(0, dp(42), 1f));
        LinearLayout.LayoutParams actLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(42));
        actLp.topMargin = dp(6);
        root.addView(actions, actLp);

        // No submenu footer either (code94).
        return root;
    }

    private SeekBar makeSeekBar(int progress) {
        SeekBar bar = new SeekBar(this);
        bar.setMax(100);
        bar.setProgress(Math.max(0, Math.min(100, progress)));
        bar.setProgressTintList(ColorStateList.valueOf(Theme.accent()));
        bar.setThumbTintList(ColorStateList.valueOf(Theme.accent()));
        bar.setFocusable(true);
        bar.setTag(16f);
        bar.setDefaultFocusHighlightEnabled(false);
        bar.setStateListAnimator(null);
        bar.setOnTouchListener((view, ev) -> {
            if (ev.getAction() == MotionEvent.ACTION_DOWN) {
                selectedPanelView = view;
            }
            return false;
        });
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
        boolean syncing;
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
            setTag(19f);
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

        /** Reflect the real system value without writing it back. */
        void syncFromSystem(int progress) {
            if (dragging) return;
            int p = Math.max(0, Math.min(100, progress));
            if (p == getProgress()) {
                visual = p / 100f;
                invalidate();
                return;
            }
            syncing = true;
            try {
                setProgress(p);
            } finally {
                syncing = false;
            }
        }

        @Override protected void onSizeChanged(int w, int h,
                int oldw, int oldh) {
            super.onSizeChanged(w, h, oldw, oldh);
            // Focus scaleY grows around the exact pill centerline.
            setPivotX(w / 2f);
            setPivotY(h / 2f);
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
                    selectedPanelView = this;
                    dragging = true;
                    if (getParent() != null) {
                        getParent().requestDisallowInterceptTouchEvent(true);
                    }
                    break;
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
            // One exact centerline for pill, track, fill, edge
            // knob, icon and locked dot, at every value/theme.
            float cy = h / 2f;
            float trackH = Math.max(0f, h - inset * 2f);
            RectF track = new RectF(inset, cy - trackH / 2f,
                    w - inset, cy + trackH / 2f);
            float radius = trackH / 2f;
            boolean active = isFocused() || dragging;

            // Unfilled track: dark enough that the saturated fill
            // proportion reads at a glance (the old pale track
            // washed the fill out and hid the real value).
            paint.setShader(null);
            paint.setStyle(Paint.Style.FILL);
            paint.setShadowLayer(active ? dpf(9) : 0, 0, 0,
                    Theme.withAlpha(Theme.accent(), 150));
            paint.setColor(Color.argb(34, 255, 255, 255));
            canvas.drawRoundRect(track, radius, radius, paint);
            paint.setShadowLayer(0, 0, 0, 0);

            // Fill is exactly proportional to the real value.
            // No minimum pill-cap width: at 5% the fill is 5% of
            // the pill, not a full orange icon segment (code128
            // photo: both sliders looked stuck at the icon cap).
            float fillW = Math.max(0f,
                    Math.min(track.width(), track.width() * visual));
            RectF fill = new RectF(track.left, track.top,
                    track.left + fillW, track.bottom);
            if (fillW > 0f) {
                paint.setShader(new LinearGradient(track.left, cy,
                        track.right, cy,
                        Theme.accent(), Theme.accent2(),
                        Shader.TileMode.CLAMP));
                paint.setColor(Color.WHITE);
                canvas.save();
                canvas.clipRect(fill);
                canvas.drawRoundRect(track, radius, radius, paint);
                canvas.restore();
                paint.setShader(null);
            }

            // Subtle border + integrated edge highlight (no thumb knob).
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(dpf(1f));
            paint.setColor(Color.argb(active ? 130 : 64, 255, 255, 255));
            canvas.drawRoundRect(track, radius, radius, paint);
            if (fillW > dpf(10) && visual < 0.985f) {
                paint.setStrokeWidth(dpf(2.4f));
                paint.setStrokeCap(Paint.Cap.ROUND);
                paint.setColor(Color.argb(200, 255, 255, 255));
                float x = fill.right - dpf(3.5f);
                canvas.drawLine(x, cy - dpf(7), x, cy + dpf(7), paint);
            }

            // Icon centered in the left cap on the same centerline,
            // contrasted against fill and track.
            float cx = track.left + trackH / 2f;
            drawIcon(canvas, cx, cy, Theme.accent());
            if (fillW > 0f) {
                canvas.save();
                canvas.clipRect(fill);
                drawIcon(canvas, cx, cy, Theme.onAccent());
                canvas.restore();
            }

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

    /**
     * Keep both pills on the real system values while the panel is
     * open (hardware volume keys, auto-brightness, AYN settings).
     * Sync never writes back: listeners check IconSlider.syncing.
     */
    private void syncSlidersFromSystem() {
        if (brightnessBar != null) {
            try {
                int current = Settings.System.getInt(getContentResolver(),
                        Settings.System.SCREEN_BRIGHTNESS, 128);
                brightnessBar.syncFromSystem(
                        Math.round(current * 100f / 255f));
            } catch (Exception ignored) { }
        }
        if (volumeBar != null) {
            AudioManager am =
                    (AudioManager) getSystemService(AUDIO_SERVICE);
            if (am != null) {
                int max = am.getStreamMaxVolume(
                        AudioManager.STREAM_MUSIC);
                int cur = am.getStreamVolume(AudioManager.STREAM_MUSIC);
                volumeBar.syncFromSystem(
                        max > 0 ? Math.round(cur * 100f / max) : 0);
            }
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
                    if (bar.syncing) return;
                    if (fromUser) showSliderBubble(0, p);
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
                if (bar.syncing) return;
                if (fromUser) showSliderBubble(1, p);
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
        if (statusView == null || msg == null || msg.isEmpty()) return;
        statusView.setText(msg);
        statusView.setTextColor(color == Theme.muted()
                ? Theme.text() : color);
        statusView.bringToFront();
        statusView.setVisibility(View.VISIBLE);
        statusView.animate().cancel();
        if (QuickPanel.animationsEnabled(this)) {
            statusView.setAlpha(0f);
            statusView.setTranslationY(dpf(6));
            statusView.animate().alpha(1f).translationY(0f)
                    .setDuration(220).setInterpolator(EASE).start();
        } else {
            statusView.setAlpha(1f);
            statusView.setTranslationY(0f);
        }
        if (statusHideRunnable != null) {
            handler.removeCallbacks(statusHideRunnable);
        }
        statusHideRunnable = () -> {
            if (statusView == null) return;
            if (QuickPanel.animationsEnabled(this)) {
                statusView.animate().alpha(0f).translationY(dpf(6))
                        .setDuration(240).setInterpolator(EASE)
                        .withEndAction(() -> {
                            if (statusView != null) {
                                statusView.setVisibility(View.INVISIBLE);
                            }
                        }).start();
            } else {
                statusView.setAlpha(0f);
                statusView.setVisibility(View.INVISIBLE);
            }
        };
        handler.postDelayed(statusHideRunnable, 2800);
    }

    /** Verified apply: check draws itself, limit lines glide. */
    private void drawVerifiedCheck(int mode) {
        if (mode < 0 || mode >= checkViews.length
                || checkViews[mode] == null) return;
        checkViews[mode].setVisibility(View.VISIBLE);
        checkViews[mode].setCheckDraw(
                QuickPanel.animationsEnabled(this));
        updateFrequencyBars(false);
    }

    private void applyFromPanel(final int mode) {
        if (mode == TuneEngine.MODE_CUSTOM) {
            openCustomMenu();
            return;
        }
        if (mode == TuneEngine.MODE_AUTO) {
            if (busy || activeMode == TuneEngine.MODE_AUTO) return;
            ColdTuneService.startAuto(this);
            activeMode = TuneEngine.MODE_AUTO;
            refreshAllRows();
            drawVerifiedCheck(TuneEngine.MODE_AUTO);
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
                    drawVerifiedCheck(mode);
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
        if (ModeController.consumeCustomRestartNotice(this)) {
            setStatus(ModeController.CUSTOM_RESTART_NOTICE, Theme.amber());
        }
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

    /** Header NPU status from the shared read-only probe. */
    private void refreshHeaderNpu() {
        if (headerNpuView == null) return;
        NpuEnable.Status s = NpuEnable.status();
        boolean on = s.probed && s.on;
        headerNpuView.setText(on ? "\u25cf NPU ON" : "\u25cf NPU OFF");
        headerNpuView.setTextColor(on
                ? Color.rgb(74, 222, 128) : Theme.muted());
        headerNpuView.setContentDescription(on ? "NPU ON" : "NPU OFF");
        NpuEnable.refreshAsync(this, () -> handler.post(() -> {
            if (headerNpuView == null) return;
            NpuEnable.Status now = NpuEnable.status();
            boolean nowOn = now.probed && now.on;
            headerNpuView.setText(nowOn ? "\u25cf NPU ON" : "\u25cf NPU OFF");
            headerNpuView.setTextColor(nowOn
                    ? Color.rgb(74, 222, 128) : Theme.muted());
            headerNpuView.setContentDescription(nowOn ? "NPU ON" : "NPU OFF");
        }));
    }

    private void updateStats() {
        if (tempArcView == null) return;
        refreshHeaderNpu();
        refreshHudButton();
        Thermal.Reading temp = Thermal.read(this);
        Intent batt = null;
        try {
            batt = registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        } catch (Exception ignored) { }
        if (temp != null) {
            lastTempText = temp.text();
            boolean animate = QuickPanel.animationsEnabled(this);
            displayedTemp = (float) temp.celsius;
            // Arc animates fill + inside number together (ticking).
            tempArcView.setTemp(temp.celsius, animate,
                    panelAccent, Theme.muted());
            tempArcView.setArcText(Theme.text(),
                    temp.battery ? "BATTERY °C" : "CPU °C");
        } else {
            displayedTemp = -1f;
            tempArcView.setTemp(-1, false, panelAccent, Theme.muted());
            tempArcView.setArcText(Theme.text(), "CPU °C");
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
        updateLiveFrequency();
    }
}
