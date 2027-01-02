package dev.kenjiro.coldtune;

import android.Manifest;
import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.StatusBarManager;
import android.content.ClipData;
import android.content.ComponentName;
import android.content.ContentValues;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.Icon;
import android.net.Uri;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.provider.Settings;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.ForegroundColorSpan;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.PathInterpolator;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * ColdTune Aurora Premium (mockup C, Kenjiro chose 2026-12-28), live-left:
 * permanent live feed on the left, four mode rows + direct Apply on the
 * right, Settings sheet that MORPHS out of the gear button. One shared
 * focus ring glides and resizes between focused elements (no Android
 * default focus rectangle). All tuning logic lives in TuneEngine; this
 * class only renders state, animates, and forwards explicit user actions.
 */
public class MainActivity extends Activity {


    private static final String[] MODE_SUBS = {
            "Quiet and battery-friendly", "The recommended one",
            "For demanding games", "As it came from the factory",
            "Finds the coldest step for your FPS target",
            "Your own limits · edit in quick panel"};

    // Smooth decelerate ease-out, same curve family as the approved mockup.
    private static final PathInterpolator EASE = new PathInterpolator(0.22f, 1f, 0.36f, 1f);
    private static final PathInterpolator POP = new PathInterpolator(0.34f, 1.4f, 0.64f, 1f);

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final StringBuilder actionLog = new StringBuilder();
    private final List<ValueAnimator> running = new ArrayList<>();

    private FrameLayout root;
    private FocusRingView focusRing;   // main screen ring only
    private FocusRingView sheetRing;   // sheet-only ring, separate layer
    private FocusRingView setupRing;   // setup-only ring, separate layer
    private LinearLayout mainContent;  // hidden entirely under setup
    private View gearBtn;
    private LinearLayout feedCard;
    private TextView activeLine;
    private TextView statusLine;
    private final TextView[] chips = new TextView[3];
    private final LinearLayout[] modeRows = new LinearLayout[6];
    // Animations2 (code97): main mode pill glide, temp arc,
    // toggle icon morphs, theme circular reveal.
    private FrameLayout mainModeStack;
    private LinearLayout mainModeCol;
    private View mainModePill;
    private ValueAnimator mainPillAnim;
    private int prevPillMode = -2;
    private Icons.TempArcView mainTempArc;
    private float displayedTempMain = -1f;
    private ValueAnimator tempTickMainAnim;
    private boolean themeCommitting;
    private final java.util.Map<TextView, Icons.IconView> toggleIcons =
            new java.util.IdentityHashMap<>();
    private final Icons.IconView[] checkViews = new Icons.IconView[6];
    private final Icons.IconView[] modeIconViews = new Icons.IconView[6];
    private TextView autoSubView;
    private TextView customSubView;
    private TextView autoTargetValue;
    private ShineButton applyBtn;
    private LinearLayout mainNpuCard;
    private TextView mainNpuState;
    private Icons.IconView mainNpuDot;
    private TextView batteryTitle;
    private TextView batterySub;
    private TextView wattsText;
    private TextView ramText;
    private BarView ramBar;
    private LinearLayout settingsSheet;  // gear settings panel
    private LinearLayout themeSheet;     // theme picker sheet
    private LinearLayout aboutSheet;     // premium About sheet
    private LinearLayout updateSheet;    // built-in updater sheet
    private LinearLayout shieldSheet;    // Memory Shield warning sheet
    private Button shieldConfirmBtn;
    private Button shieldCancelBtn;
    private LinearLayout npuSheet;       // NPU warning sheet (mockup)
    private Button npuConfirmBtn;
    private Button npuCancelBtn;
    private Button npuTurnOnBtn;
    private TextView npuStatusPill;
    private TextView npuFirmwareValue;
    private TextView npuResultText;
    private TextView npuCreditView;
    private TextView npuCredit2View;
    private TextView npuWarningBody;
    private LinearLayout shieldRow;
    private TextView shieldToggleValue;
    private TextView shieldRowSubtitle;
    private TextView updateRowSubtitle;
    private TextView autoCheckToggleValue;
    private TextView channelValue;
    private TextView updateStatusText;
    private TextView updateNotesText;
    private ProgressBar updateProgress;
    private Button updateActionBtn;
    private Button updateCloseBtn;
    private Updater.Release pendingRelease;
    private boolean updateBusy;
    private GaugeView aboutGauge;
    private LinearLayout aboutCloseBtn; // top-right X (code125)
    private final LinearLayout[] themeCards = new LinearLayout[5];
    // Animations test (code88): live mini-panel theme preview.
    private LinearLayout themePreview;
    private TextView themePreviewTitle;
    private TextView themePreviewMeta;
    private View themePreviewPill;
    private LinearLayout themeMatchCard;
    private TextView matchLedToggleValue;
    private View settingsScrim;          // tap outside the sheet to close
    private LinearLayout activeSheet;    // settings panel while open
    private View sheetOpener;            // morph origin / focus return
    private Button settingsCloseBtn;
    // Organized Settings: page stack inside the settings sheet.
    // -1 = group list, 0..4 = groups, 5 = Quick Panel permissions.
    private int settingsGroup = -1;
    private int settingsReturnGroup = -1; // group to return to from a child sheet
    private boolean settingsPageAnimating;
    private final LinearLayout[] settingsPages = new LinearLayout[7];
    private final LinearLayout[] settingsGroupCards = new LinearLayout[5];
    private final TextView[] settingsGroupSummaries = new TextView[5];
    private final View[] settingsGroupFirstRow = new View[7];
    // Remembered ring/A selection per Settings page (index group+1):
    // Back and child-sheet return land here directly, never via the
    // page default/first item (Kenjiro code81 ring flash).
    private final View[] settingsPageSelection = new View[7];
    private TextView settingsBreadcrumb;
    private TextView settingsHint;
    private TextView themeRowValue;
    private LinearLayout permissionStrip;
    private Icons.IconView permissionStripIcon;
    private TextView permissionStripText;
    private TextView animToggleValue;
    private TextView wattsToggleValue;
    private TextView bootToggleValue;
    private TextView guardToggleValue;
    private TextView guardRowSubtitle;
    private TextView fpsHudToggleValue;
    private TextView quickToggleValue;
    private TextView quickRowSubtitle;
    // Trigger mapping cards (code132): visual order M1 only,
    // M2 only, M1 + M2, Off.
    private final LinearLayout[] triggerMapCards = new LinearLayout[4];
    private final TextView[] triggerMapTitles = new TextView[4];
    private final TextView[] triggerMapDefaults = new TextView[4];
    private final Icons.IconView[] triggerMapChecks = new Icons.IconView[4];
    private TextView sticksToggleValue;
    private TextView floatingToggleValue;
    private FrameLayout sticksSwitchTrack;
    private View sticksSwitchKnob;
    private FrameLayout floatingSwitchTrack;
    private View floatingSwitchKnob;
    private Icons.IconView overlayRowValue;
    private Icons.IconView accessRowValue;
    private boolean animationsPref = true;
    private boolean showWattsPref = true;
    private boolean bootReapplyPref = false;
    private final BarRow[] barRows = new BarRow[4];

    private int selectedMode = TuneEngine.MODE_EQUILIBRADO;
    private int activeMode = TuneEngine.MODE_STOCK; // -1 = unknown/unregistered
    private boolean busy;
    private boolean wasApplying;
    private boolean foreground;
    private boolean sheetOpen;
    private boolean sheetAnimating;
    private boolean sheetSwitchPending; // close->open: main stays blocked
    // Transition tokens: every sheet/page/setup/main transition bumps
    // its generation; stale animator/postDelayed callbacks from a
    // superseded transition must never re-show a ring (code82 About
    // float: ring resurfaced mid-morph, then glided to the button).
    private int sheetTransitionGen;
    private int settingsPageGen;
    private int setupTransitionGen;
    private int setupSelectionGen;
    private boolean setupRingHeld;
    private boolean entranceAnimating;
    private final StickDirection stickDirection = new StickDirection();
    private long sheetAnimStartMs;
    private long settingsPageAnimStartMs;
    // Single source of truth per layer: ring, stick/D-pad, touch and
    // A all read/write these. Android focus is best-effort only --
    // requestFocus() can silently fail (touch mode, page stack),
    // which left A activating the default/first item while the ring
    // sat elsewhere (Kenjiro, beta3 code80).
    private View selectedSheetView;
    private View selectedSetupView;
    private View selectedMainView;
    // Kenjiro code90: ring is controller-only. Hidden on open and
    // after touch; stick/D-pad navigation turns it on. A/B and
    // transitions preserve the current input mode.
    private boolean controllerRingOn;
    private boolean ringRestorePendingSheet;
    private static java.lang.ref.WeakReference<MainActivity> activeInstance;

    /** Panel touch over the app also hides the main ring. */
    static void noteExternalTouch() {
        MainActivity a = activeInstance != null ? activeInstance.get() : null;
        if (a != null) a.handler.post(a::noteTouchInput);
    }
    private final List<String> inputLog = new ArrayList<>();
    private long lastInputLogMs;
    private String lastInputLogKey = "";
    private boolean entranceDone;
    private int tickCount;
    private float uiScale = 1f;
    private boolean reducedMotion;

    private final Runnable ticker = new Runnable() {
        @Override public void run() {
            if (!foreground) return;
            tickCount++;
            updateChips();
            updateBars(false); // permanent left live feed, foreground only
            if (tickCount % 4 == 0 && !busy) refreshDetection(false);
            if (tickCount % 4 == 0) refreshNpuRow();
            if (tickCount % 4 == 0 && sheetOpen) {
                refreshCacheGuardRow();
                refreshShieldRow();
                refreshSettingsSummaries();
            }
            handler.postDelayed(this, 500);
        }
    };

    // ---------- helpers ----------

    private int dp(float v) {
        return Math.max(1, Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, v * uiScale,
                getResources().getDisplayMetrics())));
    }

    private float dpf(float v) {
        return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v * uiScale,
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

    private GradientDrawable glassCard(float radiusDp) {
        return glass(radiusDp, Color.argb(64, 255, 255, 255), 1f,
                Color.argb(46, 255, 255, 255), Color.argb(20, 255, 255, 255));
    }

    /**
     * Panel background: fully opaque deep-navy glass. The previous
     * alpha 238/242 let bright mode-row text bleed through the panel
     * (Kenjiro's Portal photo), so no alpha here at all; the gradient
     * and light border keep the glass feel.
     */
    private GradientDrawable panelGlass(float radiusDp) {
        return glass(radiusDp, Theme.withAlpha(Theme.cardLine(), 160), 1f,
                Theme.bgTop(), Theme.bgBottom());
    }

    private TextView text(String s, float size, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_DIP, size * uiScale);
        t.setTextColor(color);
        t.setSingleLine(true);
        t.setEllipsize(TextUtils.TruncateAt.END);
        t.setIncludeFontPadding(false);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    /** No scrollbar may ever draw anywhere in the app (Portal photo). */
    private void disableScrollBars(View v) {
        v.setVerticalScrollBarEnabled(false);
        v.setHorizontalScrollBarEnabled(false);
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = 0; i < g.getChildCount(); i++) disableScrollBars(g.getChildAt(i));
        }
    }

    private boolean isInSetup(View v) {
        View p = v;
        while (p != null) {
            if (p == setupOverlay) return true;
            android.view.ViewParent parent = p.getParent();
            p = parent instanceof View ? (View) parent : null;
        }
        return false;
    }

    private boolean isInSheet(View v) {
        View p = v;
        while (p != null) {
            if (p == settingsSheet || p == themeSheet || p == aboutSheet
                    || p == updateSheet || p == shieldSheet || p == npuSheet) return true;
            android.view.ViewParent parent = p.getParent();
            p = parent instanceof View ? (View) parent : null;
        }
        return false;
    }

    /** The one ring allowed to draw right now, by topmost layer. */
    private FocusRingView activeRing() {
        if (setupVisible) return setupRing;
        if (sheetOpen || sheetAnimating) return sheetRing;
        return focusRing;
    }

    private void noteTouchInput() {
        controllerRingOn = false;
        if (focusRing != null) focusRing.hideForTouch();
        if (sheetRing != null) sheetRing.hideForTouch();
        if (setupRing != null) setupRing.hideForTouch();
    }

    private void noteControllerNavigation() {
        controllerRingOn = true;
    }

    /** Show ring on current selection when stick moves but latch/edge
     *  produces no step (touch had hidden it, navigation is not blind). */
    private void showRingOnCurrentSelection() {
        if (setupVisible) {
            View target = selectedSetupView != null
                    ? selectedSetupView : setupDefaultFocus();
            if (target != null) focusSetupControl(target);
        } else if (sheetOpen || sheetAnimating) {
            View target = selectedSheetView != null
                    ? selectedSheetView : sheetDefaultFocus();
            if (target != null) focusSheetView(target);
        } else {
            View target = selectedMainView != null
                    ? selectedMainView : modeRows[selectedMode];
            if (target != null && focusRing != null) {
                selectedMainView = target;
                Object tag = target.getTag();
                focusRing.moveTo(target,
                        tag instanceof Float ? (Float) tag : 14f);
            }
        }
    }

    private void moveMainFocus(int direction) {
        View current = selectedMainView != null
                ? selectedMainView : getCurrentFocus();
        if (current == null || !current.isShown()) {
            current = modeRows[selectedMode];
        }
        // Explicit dashboard graph (code127): gear, 2x3 mode grid,
        // NPU card. No geometric search, no blank/dead stops.
        int[] order = {0, 1, 2, TuneEngine.MODE_AUTO,
                TuneEngine.MODE_CUSTOM, TuneEngine.MODE_STOCK};
        View target = current;
        if (current == gearBtn) {
            if (direction == View.FOCUS_DOWN
                    || direction == View.FOCUS_RIGHT)
                target = modeRows[order[0]];
        } else if (current == mainNpuCard) {
            if (direction == View.FOCUS_UP)
                target = modeRows[TuneEngine.MODE_CUSTOM];
        } else {
            int idx = -1;
            for (int i = 0; i < order.length; i++)
                if (modeRows[order[i]] == current) idx = i;
            if (idx >= 0) {
                int row = idx / 2, col = idx % 2;
                if (direction == View.FOCUS_LEFT)
                    target = col == 1 ? modeRows[order[idx - 1]] : gearBtn;
                else if (direction == View.FOCUS_RIGHT)
                    target = col == 0 ? modeRows[order[idx + 1]] : current;
                else if (direction == View.FOCUS_UP)
                    target = row == 0 ? gearBtn
                            : modeRows[order[idx - 2]];
                else if (direction == View.FOCUS_DOWN)
                    target = row == 2 ? mainNpuCard
                            : modeRows[order[idx + 2]];
            }
        }
        if (target == null) return;
        selectedMainView = target;
        target.requestFocus();
        if (focusRing != null) {
            Object tag = target.getTag();
            focusRing.moveTo(target,
                    tag instanceof Float ? (Float) tag : 14f);
        }
    }

    private void realignActiveRing() {
        if (sheetAnimating || settingsPageAnimating || entranceAnimating
                || (setupVisible && setupRingHeld)) return;
        FocusRingView ring = activeRing();
        if (ring != null) ring.realign();
    }

    /**
     * Freeze the main layer while any sheet/setup is on top: no main
     * D-pad/stick focus can be gained, so input cannot move the menu
     * underneath (Kenjiro confirmed stick moved main under About).
     */
    private void blockMainInput(boolean block) {
        if (mainContent == null) return;
        mainContent.setDescendantFocusability(block
                ? ViewGroup.FOCUS_BLOCK_DESCENDANTS
                : ViewGroup.FOCUS_AFTER_DESCENDANTS);
    }

    private View sheetDefaultFocus() {
        if (activeSheet == themeSheet) return themeCards[Theme.index()];
        if (activeSheet == aboutSheet) return aboutCloseBtn;
        if (activeSheet == updateSheet) return updateActionBtn;
        if (activeSheet == shieldSheet) return shieldCancelBtn;
        if (activeSheet == npuSheet) return npuConfirmBtn;
        if (activeSheet == settingsSheet) return settingsLandingFocus(settingsGroup);
        return settingsCloseBtn;
    }

    private boolean isInActiveSheet(View v) {
        if (v == null || activeSheet == null) return false;
        View p = v;
        while (p != null) {
            if (p == activeSheet) return true;
            android.view.ViewParent parent = p.getParent();
            p = parent instanceof View ? (View) parent : null;
        }
        return false;
    }

    /**
     * Route a D-pad/stick direction inside the active sheet only.
     * Explicit ordered chain, not FocusFinder: the organized
     * Settings pages live in a FrameLayout stack with hidden pages
     * focus-blocked, and geometric search from a card/row could
     * return null (Kenjiro: A opened a group, B went back, but the
     * stick could not move). The chain is the visible focusable
     * controls of the current page (or child sheet) in visual
     * order, Close/Back last; up/left step back, down/right step
     * forward, ends stop cleanly, never escape to the main layer.
     */
    private String moveSheetFocus(int direction) {
        if (activeSheet == null) return "blocked-no-active-sheet";
        List<View> chain = sheetFocusChain();
        if (chain.isEmpty()) return "blocked-chain-empty";
        View current = selectedSheetView;
        int idx = chain.indexOf(current);
        if (idx < 0) {
            current = getCurrentFocus();
            idx = chain.indexOf(current);
        }
        if (idx < 0) {
            View def = sheetDefaultFocus();
            View target = (def != null && chain.contains(def))
                    ? def : chain.get(0);
            focusSheetView(target);
            return "focused-default:" + viewLabel(target)
                    + " chain=" + chain.size();
        }
        int step = (direction == View.FOCUS_UP
                || direction == View.FOCUS_LEFT) ? -1 : 1;
        int next = idx + step;
        if (next < 0 || next >= chain.size()) {
            focusSheetView(current);
            return "edge-stay:" + viewLabel(current)
                    + " chain=" + chain.size();
        }
        focusSheetView(chain.get(next));
        return "moved:" + idx + "->" + next + ":"
                + viewLabel(chain.get(next)) + " chain=" + chain.size();
    }

    /** Which Settings page contains v, or -2 (close btn / other sheet). */
    private int settingsPageIndexOf(View v) {
        if (v == null) return -2;
        View cur = v;
        while (cur != null) {
            for (int i = 0; i < settingsPages.length; i++) {
                if (cur == settingsPages[i]) return i;
            }
            android.view.ViewParent parent = cur.getParent();
            cur = parent instanceof View ? (View) parent : null;
        }
        return -2;
    }

    private void rememberSettingsSelection(View target) {
        int idx = settingsPageIndexOf(target);
        if (idx >= 0) settingsPageSelection[idx] = target;
    }

    /** Landing selection for a Settings page: remembered item first,
     *  page default only when nothing was ever selected there. */
    private View settingsLandingFocus(int group) {
        int idx = group + 1;
        if (idx >= 0 && idx < settingsPageSelection.length) {
            View remembered = settingsPageSelection[idx];
            if (remembered != null
                    && settingsPageIndexOf(remembered) == idx) {
                return remembered;
            }
        }
        int saved = settingsGroup;
        settingsGroup = group;
        View def = settingsPageDefaultFocus();
        settingsGroup = saved;
        return def;
    }

    /** Focus + move the ring explicitly, even if Android thinks the
     *  view already had focus and fires no focus-change callback. */
    private void focusSheetView(View target) {
        if (target == null) return;
        selectedSheetView = target;
        updateThemePreviewFor(target);
        rememberSettingsSelection(target);
        target.requestFocus(); // best-effort; selection above is truth
        if (sheetRing != null) {
            sheetRing.bringToFront();
            Object tag = target.getTag();
            float radius = tag instanceof Float ? (Float) tag : 14f;
            sheetRing.moveTo(target, radius);
        }
    }

    /** A activates exactly the ring-selected sheet item. */
    private void activateSheetSelected() {
        List<View> chain = sheetFocusChain();
        View selected = selectedSheetView;
        int selIdx = chain.indexOf(selected);
        View target = selIdx >= 0 ? selected : sheetDefaultFocus();
        int actIdx = chain.indexOf(target);
        View androidFocus = getCurrentFocus();
        recordInput("type=activate page=" + inputPageLabel()
                + " selected=" + viewLabel(selected)
                + " selectedIndex=" + selIdx
                + " activated=" + viewLabel(target)
                + " activatedIndex=" + actIdx
                + " androidFocus=" + viewLabel(androidFocus)
                + " focusMismatch=" + (androidFocus != selected)
                + " mismatch=" + (target != selected)
                + " chain=" + chain.size());
        if (target != null) {
            focusSheetView(target);
            if (target.isClickable()) target.performClick();
        }
    }

    private String viewLabel(View v) {
        if (v == null) return "none";
        CharSequence cd = v.getContentDescription();
        if (cd != null && cd.length() > 0) return cd.toString();
        if (v instanceof Button) return ((Button) v).getText().toString();
        return v.getClass().getSimpleName() + "#" + v.getId();
    }

    /** Ring evidence for INPUT: target, bounds, visibility, alpha, Z. */
    private String ringState() {
        FocusRingView ring = activeRing();
        if (ring == null) return " ring=none";
        return " ring=" + ring.describe();
    }

    private String inputPageLabel() {
        if (setupVisible) return "setup-" + setupStep;
        if (activeSheet == settingsSheet) {
            if (settingsGroup < 0) return "settings-list";
            if (settingsGroup == 5) return "settings-permissions";
            return "settings-" + SETTINGS_GROUP_NAMES[settingsGroup];
        }
        if (activeSheet == themeSheet) return "theme";
        if (activeSheet == aboutSheet) return "about";
        if (activeSheet == updateSheet) return "updates";
        if (activeSheet == shieldSheet) return "shield-warning";
        if (activeSheet == npuSheet) return "npu-warning";
        return sheetOpen || sheetAnimating ? "sheet-unknown" : "main";
    }

    /** Transition input trap with a hard expiry: a cancelled or
     *  never-finishing animation can never lock stick/D-pad out. */
    private boolean inputTrapped() {
        long now = android.os.SystemClock.uptimeMillis();
        if (settingsPageAnimating
                && now - settingsPageAnimStartMs > 350) {
            settingsPageAnimating = false;
            recordInput("type=trap-expire page=" + inputPageLabel()
                    + " decision=settings-page-unlocked");
        }
        boolean pageTrap = settingsPageAnimating;
        boolean sheetTrap = sheetAnimating && sheetAnimStartMs > 0
                && now - sheetAnimStartMs <= 350;
        return pageTrap || sheetTrap;
    }

    private void recordInput(String msg) {
        synchronized (inputLog) {
            inputLog.add(LogFmt.line("Input", msg));
            while (inputLog.size() > 20) inputLog.remove(0);
        }
    }

    /** Throttle repeat/blocked spam so the last 20 stay useful. */
    private void recordInputThrottled(String key, String msg) {
        long now = android.os.SystemClock.uptimeMillis();
        if (key.equals(lastInputLogKey) && now - lastInputLogMs < 250) return;
        lastInputLogKey = key;
        lastInputLogMs = now;
        recordInput(msg);
    }

    private String inputSection() {
        StringBuilder sb = new StringBuilder();
        sb.append(LogFmt.section("INPUT"));
        synchronized (inputLog) {
            if (inputLog.isEmpty()) {
                sb.append(LogFmt.line("Input",
                        "no input events recorded this session"));
            } else {
                for (String line : inputLog) sb.append(line).append('\n');
            }
        }
        return sb.toString();
    }

    /** Visible focusable controls of the top sheet, visual order. */
    private List<View> sheetFocusChain() {
        List<View> out = new ArrayList<>();
        if (activeSheet == settingsSheet
                && settingsPages[0] != null) {
            int idx = settingsGroup + 1;
            if (idx >= 0 && idx < settingsPages.length
                    && settingsPages[idx] != null) {
                collectFocusables(settingsPages[idx], out);
            }
            if (settingsCloseBtn != null) out.add(settingsCloseBtn);
        } else if (activeSheet != null) {
            collectFocusables(activeSheet, out);
        }
        // Visual order: top-to-bottom, then left-to-right. Rows and
        // cards are full width, so this is their on-screen order;
        // the Theme grid reads row by row.
        final int[] loc = new int[2];
        out.sort((a, b) -> {
            a.getLocationOnScreen(loc);
            int ay = loc[1], ax = loc[0];
            b.getLocationOnScreen(loc);
            int by = loc[1], bx = loc[0];
            if (Math.abs(ay - by) > dp(12)) return Integer.compare(ay, by);
            return Integer.compare(ax, bx);
        });
        return out;
    }

    private void collectFocusables(View v, List<View> out) {
        if (v.getVisibility() != View.VISIBLE) return;
        // Clickable only: every real sheet control is clickable
        // (makeFocusable), containers like ScrollView are not and
        // must never become a blank ring stop.
        if (v.isFocusable() && v.isClickable() && v.isEnabled()
                && v.getWidth() > 0 && v.getHeight() > 0) {
            out.add(v);
        }
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            if (g.getDescendantFocusability()
                    == ViewGroup.FOCUS_BLOCK_DESCENDANTS) return;
            for (int i = 0; i < g.getChildCount(); i++) {
                collectFocusables(g.getChildAt(i), out);
            }
        }
    }

    /** No Android default focus rectangle, ever: our gliding ring is the focus. */
    private void makeFocusable(View v, float cornerRadiusDp) {
        v.setFocusable(true);
        v.setClickable(true);
        v.setDefaultFocusHighlightEnabled(false);
        v.setStateListAnimator(null);
        v.setTag(cornerRadiusDp);
        // Touch selects too: ring target = touched item, same as
        // stick/D-pad/A target. Return false so click still fires.
        v.setOnTouchListener((view, ev) -> {
            if (ev.getAction() == android.view.MotionEvent.ACTION_DOWN) {
                noteTouchInput();
                if (isInSetup(view)) {
                    selectedSetupView = view;
                    view.requestFocus();
                    if (!setupRingHeld && setupRing != null)
                        setupRing.moveTo(view, cornerRadiusDp);
                } else if (isInSheet(view)) {
                    focusSheetView(view);
                } else if (!setupVisible && !sheetOpen && !sheetAnimating
                        && !sheetSwitchPending && !entranceAnimating) {
                    selectedMainView = view;
                    view.requestFocus();
                    if (focusRing != null) focusRing.moveTo(view, cornerRadiusDp);
                }
            }
            return false;
        });
        v.setOnFocusChangeListener((view, hasFocus) -> {
            if (!hasFocus) return;
            // Each layer drives only its own ring: setup controls the
            // setup ring, sheet controls the sheet ring, main controls
            // the main ring. The main ring must never move under (or
            // over) setup or any sheet (Kenjiro's Portal photos), and
            // main D-pad focus is ignored while a sheet is open.
            if (isInSetup(view)) {
                // During the setup cascade the ring is held invisible;
                // focus events must not adopt/show it mid-translation.
                if (setupVisible && !setupRingHeld) {
                    selectedSetupView = view;
                    if (setupRing != null)
                        setupRing.moveTo(view, cornerRadiusDp);
                }
            } else if (isInSheet(view)) {
                // Only adopt Android focus when it is in the visible
                // chain AND no sheet/page transition is running.
                // Code82 missed About here: this listener checked
                // settingsPageAnimating but NOT sheetAnimating, so a
                // focus event during the 620 ms sheet morph re-showed
                // the ring with unscaled bounds (panel still scaling,
                // children still staggering) -- floating in the air,
                // below the button -- and the landing moveTo then
                // glided from that wrong rect. Hidden-page events
                // likewise must not steal selection (code81 flash).
                if (sheetOpen && !sheetAnimating && !settingsPageAnimating
                        && sheetFocusChain().contains(view)) {
                    selectedSheetView = view;
                    rememberSettingsSelection(view);
                    updateThemePreviewFor(view);
                    if (sheetRing != null)
                        sheetRing.moveTo(view, cornerRadiusDp);
                }
            } else if (!setupVisible && !sheetOpen && !sheetAnimating
                    && !sheetSwitchPending && !entranceAnimating) {
                selectedMainView = view;
                if (focusRing != null) focusRing.moveTo(view, cornerRadiusDp);
            }
        });
    }

    private ValueAnimator anim(long durationMs) {
        ValueAnimator a = new ValueAnimator();
        a.setDuration(reducedMotion ? 0 : durationMs);
        a.setInterpolator(EASE);
        running.add(a);
        a.addListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(Animator animation) { running.remove(a); }
            @Override public void onAnimationCancel(Animator animation) { running.remove(a); }
        });
        return a;
    }

    // ---------- background with soft glows ----------

    static class BgView extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        BgView(Context c) { super(c); }
        @Override protected void onDraw(Canvas canvas) {
            float w = getWidth(), h = getHeight();
            p.setShader(new LinearGradient(0, 0, w, h,
                    new int[]{Theme.bgTop(), Theme.bgBottom()},
                    null, Shader.TileMode.CLAMP));
            canvas.drawRect(0, 0, w, h, p);
            glow(canvas, w * 0.10f, -h * 0.15f, w * 0.55f, Theme.withAlpha(Theme.accent(), 90));
            glow(canvas, w * 0.95f, -h * 0.10f, w * 0.48f, Theme.withAlpha(Theme.accent2(), 85));
            glow(canvas, w * 0.45f, h * 1.18f, w * 0.50f, Theme.withAlpha(Theme.accent2(), 80));
            p.setShader(null);
        }
        private void glow(Canvas canvas, float cx, float cy, float r, int color) {
            p.setShader(new RadialGradient(cx, cy, r,
                    new int[]{color, Color.TRANSPARENT}, null, Shader.TileMode.CLAMP));
            canvas.drawCircle(cx, cy, r, p);
        }
    }

    // ---------- single gliding focus ring ----------

    /**
     * One shared rounded cyan ring that animates position AND size (and
     * corner radius) from the previously focused element to the new one.
     * Rapid D-pad moves retarget from the current interpolated bounds, so
     * it never lags, jumps, or duplicates.
     */
    class FocusRingView extends View {
        private final RectF rect = new RectF();
        private float radius;
        private boolean hasRect;
        private View target;
        private ValueAnimator moveAnim;
        private int generation;
        private boolean held;
        private final Paint glow = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);

        FocusRingView(Context c) {
            super(c);
            setClickable(false);
            setFocusable(false);
            // ROOT CAUSE of invisible Settings ring (code75): sheets
            // carry 18dp elevation, rings carried none. Android Z
            // order is elevation first, child order second, so the
            // sheet drew OVER the ring even though the ring was added
            // last. Focus moved, ring existed, sheet covered it.
            // Ring Z now sits far above every sheet/panel.
            setElevation(dpf(64));
            setTranslationZ(dpf(64));
            setAlpha(0f);
            setVisibility(View.GONE);
            glow.setStyle(Paint.Style.STROKE);
            glow.setColor(Theme.withAlpha(Theme.accent(), 110));
            stroke.setStyle(Paint.Style.STROKE);
            stroke.setColor(Theme.accent());
            fill.setStyle(Paint.Style.FILL);
            fill.setColor(Theme.withAlpha(Theme.accent(), 26));
        }

        String describe() {
            return viewLabel(target)
                    + " bounds=" + Math.round(rect.left) + "," + Math.round(rect.top)
                    + "-" + Math.round(rect.right) + "," + Math.round(rect.bottom)
                    + " visible=" + (getVisibility() == View.VISIBLE)
                    + " alpha=" + String.format(Locale.US, "%.2f", getAlpha())
                    + " z=" + Math.round(getElevation() + getTranslationZ())
                    + " hasRect=" + hasRect
                    + " held=" + held + " gen=" + generation;
        }

        /**
         * Hold invisible for a whole transition: alpha 0 + GONE,
         * target/bounds forgotten, generation bumped BEFORE cancelling
         * the glide so its cancel/end snap callback is stale and
         * cannot resurrect the ring. Next allowed moveTo snaps.
         */
        void hold() {
            generation++;
            held = true;
            target = null;
            hasRect = false;
            animate().cancel();
            setAlpha(0f);
            setVisibility(View.GONE);
            if (moveAnim != null) {
                ValueAnimator a = moveAnim;
                moveAnim = null;
                a.cancel();
            }
            invalidate();
        }

        void reset() { hold(); }

        /** Touch hides the ring quickly; selection truth is kept in
         *  selected*View, so next stick/D-pad move lands correctly. */
        void hideForTouch() {
            generation++;
            final int gen = generation;
            if (moveAnim != null) {
                ValueAnimator a = moveAnim;
                moveAnim = null;
                a.cancel();
            }
            animate().cancel();
            if (reducedMotion || getVisibility() != View.VISIBLE
                    || getAlpha() <= 0f) {
                setAlpha(0f);
                setVisibility(View.GONE);
                return;
            }
            animate().alpha(0f).setDuration(120).setInterpolator(EASE)
                    .withEndAction(() -> {
                        if (gen == generation && !controllerRingOn) {
                            setVisibility(View.GONE);
                        }
                    }).start();
        }

        /** True while this ring's layer is mid-transition. */
        private boolean transitionRunning() {
            if (this == sheetRing)
                return sheetAnimating || settingsPageAnimating;
            if (this == setupRing)
                return !setupVisible || setupRingHeld;
            return setupVisible || sheetOpen || sheetAnimating
                    || sheetSwitchPending || entranceAnimating;
        }

        void moveTo(View view, float cornerRadiusDp) {
            if (view == null || transitionRunning()) return;
            if (!controllerRingOn
                    || (this == focusRing && ringRestorePendingSheet)) {
                target = view;
                animate().cancel();
                setAlpha(0f);
                setVisibility(View.GONE);
                return;
            }
            animate().cancel();
            held = false;
            final int gen = ++generation;
            target = view;
            bringToFront();
            view.post(() -> {
                if (gen != generation || held || target != view
                        || transitionRunning() || !view.isShown()) return;
                if (view.getWidth() <= 0 || view.getHeight() <= 0) {
                    // Not laid out yet: retry next frame instead of
                    // latching onto wrong (stretched) bounds. Same
                    // generation: a hold/new move makes this stale.
                    view.post(() -> {
                        if (gen == generation && !held && target == view
                                && !transitionRunning())
                            moveTo(view, cornerRadiusDp);
                    });
                    return;
                }
                RectF dest = boundsInRoot(view);
                float destRadius = dpf(cornerRadiusDp);
                float inset = dpf(3f);
                dest.inset(-inset, -inset);
                destRadius += inset;
                boolean ringWasVisible = getVisibility() == View.VISIBLE
                        && getAlpha() > 0.95f;
                if (!hasRect || reducedMotion || !ringWasVisible) {
                    if (moveAnim != null) {
                        ValueAnimator old = moveAnim;
                        moveAnim = null;
                        old.cancel();
                    }
                    if (gen != generation || held) return;
                    rect.set(dest);
                    radius = destRadius;
                    hasRect = true;
                    setVisibility(View.VISIBLE);
                    if (reducedMotion) {
                        setAlpha(1f);
                    } else {
                        // Turn-on fades in at destination; it never
                        // glides across from an invisible old target.
                        setAlpha(0f);
                        animate().alpha(1f).setDuration(140)
                                .setInterpolator(EASE).start();
                    }
                    invalidate();
                    return;
                }
                if (moveAnim != null) { // retarget from current rect
                    ValueAnimator old = moveAnim;
                    moveAnim = null;
                    old.cancel();
                }
                if (gen != generation || held || transitionRunning()) return;
                final RectF from = new RectF(rect);
                final float fromRadius = radius;
                final float toRadius = destRadius;
                moveAnim = anim(380);
                moveAnim.setFloatValues(0f, 1f);
                moveAnim.addUpdateListener(a -> {
                    float t = (float) a.getAnimatedValue();
                    rect.left = from.left + (dest.left - from.left) * t;
                    rect.top = from.top + (dest.top - from.top) * t;
                    rect.right = from.right + (dest.right - from.right) * t;
                    rect.bottom = from.bottom + (dest.bottom - from.bottom) * t;
                    radius = fromRadius + (toRadius - fromRadius) * t;
                    invalidate();
                });
                // End OR cancel (e.g. onPause cancels every animator):
                // snap exactly onto the target so the ring can never be
                // left frozen mid-glide as a stretched pill.
                moveAnim.addListener(new AnimatorListenerAdapter() {
                    @Override public void onAnimationEnd(Animator animation) {
                        snapTo(view, gen);
                    }
                    @Override public void onAnimationCancel(Animator animation) {
                        snapTo(view, gen);
                    }
                });
                setAlpha(1f);
                setVisibility(View.VISIBLE);
                moveAnim.start();
            });
        }

        private void snapTo(View view, int gen) {
            if (!controllerRingOn) return;
            if (gen != generation || held || transitionRunning()
                    || target != view || !view.isShown()
                    || view.getWidth() <= 0 || view.getHeight() <= 0) return;
            RectF dest = boundsInRoot(view);
            float inset = dpf(3f);
            dest.inset(-inset, -inset);
            rect.set(dest);
            Object tag = view.getTag();
            radius = dpf(tag instanceof Float ? (Float) tag : 16f) + inset;
            hasRect = true;
            setAlpha(1f);
            setVisibility(View.VISIBLE);
            invalidate();
        }

        /** Snap back onto the current target after layout changes (no glide). */
        void realign() {
            // Only the topmost layer's ring may (re)appear, and never
            // during a transition: a main-ring realign while a sheet/
            // setup is open was the bleed in Kenjiro's photo, and a
            // sheet-ring realign mid-morph floats on unscaled bounds.
            if (!controllerRingOn) return;
            if (this != activeRing() || held || transitionRunning()) return;
            if (target == null || !target.isShown()) return;
            setAlpha(1f);
            bringToFront();
            RectF dest = boundsInRoot(target);
            float inset = dpf(3f);
            dest.inset(-inset, -inset);
            rect.set(dest);
            Object tag = target.getTag();
            radius = dpf(tag instanceof Float ? (Float) tag : 16f) + inset;
            hasRect = true;
            setVisibility(View.VISIBLE);
            invalidate();
        }

        void hide() { hold(); }

        private RectF boundsInRoot(View view) {
            int[] rootLoc = new int[2];
            int[] viewLoc = new int[2];
            root.getLocationOnScreen(rootLoc);
            view.getLocationOnScreen(viewLoc);
            float x = viewLoc[0] - rootLoc[0];
            float y = viewLoc[1] - rootLoc[1];
            return new RectF(x, y, x + view.getWidth(), y + view.getHeight());
        }

        @Override protected void onDraw(Canvas canvas) {
            if (held || !hasRect) return;
            // Refresh theme colors per draw (theme/LED change live).
            fill.setColor(Theme.withAlpha(Theme.accent(), 26));
            glow.setColor(Theme.withAlpha(Theme.accent(), 110));
            stroke.setColor(Theme.accent());
            canvas.drawRoundRect(rect, radius, radius, fill);
            glow.setStrokeWidth(dpf(9f));
            canvas.drawRoundRect(rect, radius, radius, glow);
            stroke.setStrokeWidth(dpf(3f));
            canvas.drawRoundRect(rect, radius, radius, stroke);
        }
    }

    // ---------- live bar ----------

    static class BarView extends View {
        float fillFrac = 0f;
        float capFrac = 1f;
        private final Paint track = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint cap = new Paint(Paint.ANTI_ALIAS_FLAG);
        BarView(Context c) {
            super(c);
            track.setColor(Color.argb(56, 255, 255, 255));
            cap.setColor(Color.WHITE);
        }
        @Override protected void onDraw(Canvas canvas) {
            float w = getWidth(), h = getHeight();
            float r = h / 2f;
            canvas.drawRoundRect(0, 0, w, h, r, r, track);
            float fw = Math.max(h, w * Math.min(1f, Math.max(0f, fillFrac)));
            // Style 3 cool-to-heat: gradient is mapped to the white
            // limit line, so heat colors only appear near the cap.
            float capX = Math.max(1f, w * Math.min(1f,
                    Math.max(0.05f, capFrac)));
            fill.setShader(new LinearGradient(0, 0, capX, 0,
                    new int[]{Color.rgb(34, 211, 238),
                            Color.rgb(74, 222, 128),
                            Color.rgb(250, 204, 21),
                            Color.rgb(251, 146, 60),
                            Color.rgb(244, 63, 94)},
                    new float[]{0f, 0.55f, 0.80f, 0.93f, 1f},
                    Shader.TileMode.CLAMP));
            canvas.drawRoundRect(0, 0, fw, h, r, r, fill);
            float cx = w * Math.min(1f, Math.max(0f, capFrac));
            cap.setStrokeWidth(Math.max(3f, h * 0.24f));
            canvas.drawLine(cx, -2, cx, h + 2, cap);
        }
    }

    static class BarRow {
        int policyIndex;
        LinearLayout line;
        TextView value;
        BarView bar;
        ValueAnimator fillAnim;
    }

    // ---------- apply button with shine sweep ----------

    class ShineButton extends Button {
        float shineT = -1f; // -1 idle, 0..1 sweeping
        private final Paint shinePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path clip = new Path();
        ShineButton(Context c) { super(c); }
        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            if (shineT < 0f) return;
            float w = getWidth(), h = getHeight();
            clip.reset();
            clip.addRoundRect(new RectF(0, 0, w, h), dpf(26), dpf(26), Path.Direction.CW);
            canvas.save();
            canvas.clipPath(clip);
            float cx = -w * 0.3f + shineT * w * 1.6f;
            shinePaint.setShader(new LinearGradient(cx - w * 0.25f, 0, cx + w * 0.25f, 0,
                    new int[]{Color.TRANSPARENT, Color.argb(140, 255, 255, 255),
                            Color.TRANSPARENT},
                    null, Shader.TileMode.CLAMP));
            canvas.drawRect(0, 0, w, h, shinePaint);
            canvas.restore();
        }
        void sweep() {
            if (reducedMotion) return;
            ValueAnimator a = anim(800);
            a.setFloatValues(0f, 1f);
            a.addUpdateListener(v -> { shineT = (float) v.getAnimatedValue(); invalidate(); });
            a.addListener(new AnimatorListenerAdapter() {
                @Override public void onAnimationEnd(Animator animation) {
                    shineT = -1f; invalidate();
                }
            });
            a.start();
        }
    }

    // ---------- lifecycle / UI build ----------

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        TuneEngine.installCrashCapture(this);
        Theme.load(this);
        if (savedInstanceState != null) {
            selectedMode = savedInstanceState.getInt("selectedMode", selectedMode);
        }
        android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
        float wDp = Math.max(dm.widthPixels, dm.heightPixels) / dm.density;
        float hDp = Math.min(dm.widthPixels, dm.heightPixels) / dm.density;
        uiScale = Math.min(1f, Math.min(wDp / 960f, hDp / 516f));
        if (uiScale <= 0f) uiScale = 1f;
        try {
            reducedMotion = Settings.Global.getFloat(getContentResolver(),
                    Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f;
        } catch (Exception ignored) { }
        android.content.SharedPreferences uiPrefs =
                getSharedPreferences("coldtune_ui", MODE_PRIVATE);
        animationsPref = uiPrefs.getBoolean("animations", true);
        showWattsPref = uiPrefs.getBoolean("showWatts", true);
        bootReapplyPref = ModeController.isBootReapply(this);
        if (!animationsPref) reducedMotion = true;
        boolean setupDone = uiPrefs.getBoolean("setupDone", false);
        if (setupDone && Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                        != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 7);
        }

        // Layout budget (960x516dp design canvas, uiScale shrinks to fit):
        // content padding 26/18/26/16 -> 482dp tall. LEFT col weight 1.15:
        // top row 48 + gap 12 + feed card flexible (~330: title 22 + 4 bar
        // rows x 40 + padding 32) + chips 38 + footer 18 + gaps = 482.
        // RIGHT col weight 1, 10dp side insets: active line 24 + status 34
        // + 4 mode rows x 64 + 3 gaps x 10 + apply 56 + gaps ~ 440, centered.
        // Columns are siblings; Settings sheet is an overlay above content.
        root = new FrameLayout(this);
        root.setClipChildren(false);
        root.setClipToPadding(false);
        root.addView(new BgView(this), new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout content = new LinearLayout(this);
        mainContent = content;
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(26), dp(14), dp(26), dp(14));
        content.setClipChildren(false);
        content.setClipToPadding(false);
        root.addView(content, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        content.addView(buildDashboardHeader(),
                new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, dp(48)));
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.HORIZONTAL);
        body.setClipChildren(false);
        body.setClipToPadding(false);
        LinearLayout.LayoutParams bodyLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        bodyLp.topMargin = dp(10);
        content.addView(body, bodyLp);
        body.addView(buildLeftColumn(), new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.MATCH_PARENT, 0.252f));
        LinearLayout.LayoutParams midLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.MATCH_PARENT, 0.341f);
        midLp.leftMargin = dp(14);
        body.addView(buildMiddleColumn(), midLp);
        LinearLayout.LayoutParams rightLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.MATCH_PARENT, 0.407f);
        rightLp.leftMargin = dp(14);
        body.addView(buildRightColumn(), rightLp);
        // Apply state object kept off-screen: C2 has no Apply
        // button, tapping a mode card applies it directly.
        applyBtn = new ShineButton(this);
        stylePillButton(applyBtn, 16);
        makeFocusable(applyBtn, 28f);
        applyBtn.setOnClickListener(v -> applySelectedDirect());

        // Scrim behind the Settings sheet: tapping anywhere outside the
        // sheet closes it (morph back to the gear). Not focusable, so
        // D-pad focus stays inside the sheet; B closes too.
        settingsScrim = new View(this);
        settingsScrim.setBackgroundColor(Color.argb(125, 4, 8, 20));
        settingsScrim.setClickable(true);
        settingsScrim.setFocusable(false);
        settingsScrim.setContentDescription("Close settings");
        settingsScrim.setVisibility(View.GONE);
        settingsScrim.setOnClickListener(v -> {
            if (sheetOpen && !sheetAnimating) closePanel();
        });
        root.addView(settingsScrim, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        buildSettingsSheet();
        FrameLayout.LayoutParams settingsLp = new FrameLayout.LayoutParams(dp(640),
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        settingsLp.topMargin = dp(14);
        settingsSheet.setVisibility(View.INVISIBLE);
        root.addView(settingsSheet, settingsLp);

        buildThemeSheet();
        // Fixed height: 14 top margin + 488 sheet = 502 of the 516dp
        // canvas, so the Back footer is always pinned on screen.
        FrameLayout.LayoutParams themeLp = new FrameLayout.LayoutParams(dp(470),
                dp(488), Gravity.TOP | Gravity.START);
        themeLp.topMargin = dp(14);
        themeLp.leftMargin = dp(18);
        themeSheet.setVisibility(View.INVISIBLE);
        root.addView(themeSheet, themeLp);

        buildAboutSheet();
        FrameLayout.LayoutParams aboutLp = new FrameLayout.LayoutParams(dp(850),
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        aboutLp.topMargin = dp(8);
        aboutSheet.setVisibility(View.INVISIBLE);
        root.addView(aboutSheet, aboutLp);

        buildUpdateSheet();
        FrameLayout.LayoutParams updateLp = new FrameLayout.LayoutParams(dp(640),
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        updateLp.topMargin = dp(14);
        updateSheet.setVisibility(View.INVISIBLE);
        root.addView(updateSheet, updateLp);

        buildShieldSheet();
        FrameLayout.LayoutParams shieldLp = new FrameLayout.LayoutParams(dp(640),
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        shieldLp.topMargin = dp(14);
        shieldSheet.setVisibility(View.INVISIBLE);
        root.addView(shieldSheet, shieldLp);

        buildNpuSheet();
        FrameLayout.LayoutParams npuLp = new FrameLayout.LayoutParams(dp(640),
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        npuLp.topMargin = dp(14);
        npuSheet.setVisibility(View.INVISIBLE);
        root.addView(npuSheet, npuLp);

        buildSetupOverlay();
        root.addView(setupOverlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // One ring layer per UI layer, stacked main < sheet < setup.
        // Only the topmost layer's ring may draw (activeRing()).
        focusRing = new FocusRingView(this);
        focusRing.hold();
        root.addView(focusRing, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        sheetRing = new FocusRingView(this);
        sheetRing.hold();
        root.addView(sheetRing, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        setupRing = new FocusRingView(this);
        setupRing.hold();
        root.addView(setupRing, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        root.getViewTreeObserver().addOnGlobalLayoutListener(this::realignActiveRing);

        disableScrollBars(root);
        // Fallback path: if generic motion ever reaches the view
        // hierarchy instead of Activity dispatch, root still routes
        // stick axes into the top sheet/setup layer.
        root.setOnGenericMotionListener((v, event) ->
                handleStickMotion(event, "root"));
        setContentView(root);
        refreshDetection(true);
        refreshNpuRow();
        updateChips();
        updateBars(true);
        refreshRows(false);
        refreshActiveLine();
        refreshApplyButton();
        if (!setupDone) {
            // First launch after this update: setup once, then never
            // again unless replayed from Settings.
            entranceDone = true;
            showSetup(false);
        } else {
            modeRows[selectedMode].requestFocus();
            runEntrance();
            int reopenGroup = uiPrefs.getInt("reopenSettingsGroup", -1);
            if (reopenGroup >= 0) {
                controllerRingOn = uiPrefs.getBoolean("ringControllerOn", false);
                ringRestorePendingSheet = controllerRingOn;
                uiPrefs.edit().remove("reopenSettingsGroup")
                        .remove("ringControllerOn").apply();
                handler.postDelayed(() -> {
                    showSettingsPage(reopenGroup, false);
                    openPanel(settingsSheet, gearBtn);
                }, 350);
            } else if (uiPrefs.getBoolean("reopenThemePicker", false)) {
                controllerRingOn = uiPrefs.getBoolean("ringControllerOn", false);
                ringRestorePendingSheet = controllerRingOn;
                uiPrefs.edit().remove("reopenThemePicker")
                        .remove("ringControllerOn").apply();
                settingsReturnGroup = 3; // Display
                handler.postDelayed(() -> openPanel(themeSheet, gearBtn), 350);
            }
        }
    }

    private FrameLayout buildDashboardHeader() {
        FrameLayout header = new FrameLayout(this);
        header.setClipChildren(false);
        header.setClipToPadding(false);
        // Actual round homescreen logo left of the name (code134
        // mockup). Display only: never a focus/nav stop.
        LinearLayout brand = new LinearLayout(this);
        brand.setOrientation(LinearLayout.HORIZONTAL);
        brand.setGravity(Gravity.CENTER_VERTICAL);
        brand.setFocusable(false);
        brand.setClickable(false);
        ImageView logoMark = new ImageView(this);
        int logoId = getResources().getIdentifier(
                "coldtune_logo", "drawable", getPackageName());
        if (logoId != 0) logoMark.setImageResource(logoId);
        logoMark.setScaleType(ImageView.ScaleType.FIT_CENTER);
        logoMark.setFocusable(false);
        logoMark.setClickable(false);
        logoMark.setImportantForAccessibility(
                View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        brand.addView(logoMark, new LinearLayout.LayoutParams(dp(38), dp(38)));
        TextView logo = text("ColdTune", 25, Theme.text(), true);
        logo.setFocusable(false);
        logo.setClickable(false);
        LinearLayout.LayoutParams logoTextLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        logoTextLp.leftMargin = dp(10);
        brand.addView(logo, logoTextLp);
        FrameLayout.LayoutParams logoLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.START | Gravity.CENTER_VERTICAL);
        header.addView(brand, logoLp);
        FrameLayout gear = new FrameLayout(this);
        gear.setContentDescription("Settings");
        gear.setBackground(glass(24, Theme.withAlpha(Theme.accent(), 90), 1f,
                Color.argb(46, 255, 255, 255), Color.argb(20, 255, 255, 255)));
        Icons.IconView gearIcon = new Icons.IconView(this, Icons.GEAR, Theme.text());
        FrameLayout.LayoutParams gearIconLp = new FrameLayout.LayoutParams(dp(26), dp(26));
        gearIconLp.gravity = Gravity.CENTER;
        gear.addView(gearIcon, gearIconLp);
        makeFocusable(gear, 24f);
        gear.setOnClickListener(v -> openSettingsFromGear());
        gearBtn = gear;
        header.addView(gear, new FrameLayout.LayoutParams(dp(46), dp(46),
                Gravity.CENTER));
        // Status/errors only, plain text right of the gear.
        statusLine = text("", 12, Theme.accent(), true);
        statusLine.setSingleLine(false);
        statusLine.setMaxLines(2);
        statusLine.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        FrameLayout.LayoutParams statusLp = new FrameLayout.LayoutParams(
                dp(330), ViewGroup.LayoutParams.MATCH_PARENT,
                Gravity.END | Gravity.CENTER_VERTICAL);
        header.addView(statusLine, statusLp);
        return header;
    }

    private GradientDrawable dashCard() {
        return glass(18, Theme.withAlpha(Theme.accent(), 90), 1f,
                Theme.withAlpha(Theme.card(), 215),
                Theme.withAlpha(Theme.bgBottom(), 200));
    }

    private LinearLayout buildLeftColumn() {
        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        LinearLayout tempCard = new LinearLayout(this);
        tempCard.setOrientation(LinearLayout.VERTICAL);
        tempCard.setGravity(Gravity.CENTER);
        tempCard.setBackground(dashCard());
        mainTempArc = new Icons.TempArcView(this, Theme.accent(),
                Theme.muted());
        mainTempArc.setArcText(Theme.text(), "CPU °C");
        tempCard.addView(mainTempArc,
                new LinearLayout.LayoutParams(dp(152), dp(152)));
        wattsText = text("— W", 27, Theme.accent(), true);
        wattsText.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams wattsLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        wattsLp.topMargin = dp(18);
        tempCard.addView(wattsText, wattsLp);
        wattsText.setVisibility(showWattsPref ? View.VISIBLE : View.GONE);
        left.addView(tempCard, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        LinearLayout batteryCard = new LinearLayout(this);
        batteryCard.setOrientation(LinearLayout.VERTICAL);
        batteryCard.setGravity(Gravity.CENTER);
        batteryCard.setBackground(dashCard());
        batteryTitle = text("— battery", 19, Theme.text(), true);
        batteryTitle.setGravity(Gravity.CENTER);
        batteryCard.addView(batteryTitle);
        batterySub = text("", 13, Theme.muted(), false);
        batterySub.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        subLp.topMargin = dp(7);
        batteryCard.addView(batterySub, subLp);
        LinearLayout.LayoutParams battLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(88));
        battLp.topMargin = dp(12);
        left.addView(batteryCard, battLp);
        return left;
    }

    private LinearLayout buildMiddleColumn() {
        LinearLayout mid = new LinearLayout(this);
        mid.setOrientation(LinearLayout.VERTICAL);
        feedCard = buildFeedCard();
        mid.addView(feedCard, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        LinearLayout ramCard = new LinearLayout(this);
        ramCard.setOrientation(LinearLayout.VERTICAL);
        ramCard.setGravity(Gravity.CENTER_VERTICAL);
        ramCard.setPadding(dp(22), dp(12), dp(22), dp(12));
        ramCard.setBackground(dashCard());
        ramText = text("RAM —%", 19, Theme.text(), true);
        ramCard.addView(ramText);
        ramBar = new BarView(this);
        ramBar.capFrac = 1f;
        LinearLayout.LayoutParams ramBarLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(12));
        ramBarLp.topMargin = dp(14);
        ramCard.addView(ramBar, ramBarLp);
        LinearLayout.LayoutParams ramLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(88));
        ramLp.topMargin = dp(12);
        mid.addView(ramCard, ramLp);
        return mid;
    }

    private LinearLayout buildRightColumn() {
        LinearLayout right = new LinearLayout(this);
        right.setOrientation(LinearLayout.VERTICAL);
        right.setClipChildren(false);
        right.setClipToPadding(false);
        int[] order = {0, 1, 2, TuneEngine.MODE_AUTO,
                TuneEngine.MODE_CUSTOM, TuneEngine.MODE_STOCK};
        mainModeStack = new FrameLayout(this);
        mainModeStack.setClipChildren(false);
        mainModeStack.setClipToPadding(false);
        mainModePill = new View(this);
        mainModePill.setBackground(glass(16,
                Theme.withAlpha(Theme.accent(), 230), 1.6f,
                Theme.withAlpha(Theme.accent(), 64),
                Theme.withAlpha(Theme.accent2(), 40)));
        mainModePill.setAlpha(0f);
        mainModePill.setFocusable(false);
        mainModePill.setClickable(false);
        mainModeStack.addView(mainModePill,
                new FrameLayout.LayoutParams(dp(10), dp(10)));
        mainModeCol = new LinearLayout(this);
        mainModeCol.setOrientation(LinearLayout.VERTICAL);
        mainModeCol.setClipChildren(false);
        mainModeCol.setClipToPadding(false);
        mainModeStack.addView(mainModeCol, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        for (int r = 0; r < 3; r++) {
            LinearLayout rowLine = new LinearLayout(this);
            rowLine.setOrientation(LinearLayout.HORIZONTAL);
            rowLine.setClipChildren(false);
            rowLine.setClipToPadding(false);
            for (int c = 0; c < 2; c++) {
                LinearLayout card = buildModeRow(order[r * 2 + c]);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
                if (c == 1) lp.leftMargin = dp(12);
                rowLine.addView(card, lp);
            }
            LinearLayout.LayoutParams lineLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
            if (r > 0) lineLp.topMargin = dp(12);
            mainModeCol.addView(rowLine, lineLp);
        }
        right.addView(mainModeStack, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        mainNpuCard = new LinearLayout(this);
        mainNpuCard.setOrientation(LinearLayout.HORIZONTAL);
        mainNpuCard.setGravity(Gravity.CENTER_VERTICAL);
        mainNpuCard.setPadding(dp(22), dp(10), dp(22), dp(10));
        mainNpuCard.setBackground(glass(18,
                Theme.withAlpha(Theme.accent(), 110), 1f,
                Color.argb(46, 255, 255, 255),
                Color.argb(20, 255, 255, 255)));
        mainNpuCard.setContentDescription("NPU");
        makeFocusable(mainNpuCard, 18f);
        mainNpuCard.setOnClickListener(v -> openMainNpu());
        FrameLayout chipBox = new FrameLayout(this);
        chipBox.setBackground(glass(24, 0, 0,
                Color.argb(40, 255, 255, 255),
                Color.argb(26, 255, 255, 255)));
        Icons.IconView chip = new Icons.IconView(this, Icons.CHIP,
                Theme.accent());
        chipBox.addView(chip, new FrameLayout.LayoutParams(
                dp(30), dp(30), Gravity.CENTER));
        mainNpuCard.addView(chipBox,
                new LinearLayout.LayoutParams(dp(48), dp(48)));
        TextView npuTitle = text("NPU", 23, Theme.text(), true);
        LinearLayout.LayoutParams npuTitleLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        npuTitleLp.leftMargin = dp(18);
        mainNpuCard.addView(npuTitle, npuTitleLp);
        mainNpuDot = new Icons.IconView(this, Icons.DOT, Theme.muted());
        mainNpuCard.addView(mainNpuDot,
                new LinearLayout.LayoutParams(dp(13), dp(13)));
        mainNpuState = text(" OFF", 19, Theme.text(), true);
        mainNpuCard.addView(mainNpuState);
        LinearLayout.LayoutParams npuLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(88));
        npuLp.topMargin = dp(12);
        right.addView(mainNpuCard, npuLp);
        return right;
    }

    /** Main NPU card: OFF opens the warning flow; ON or unsupported
     *  opens Settings > Advanced on the NPU card (credit/status). */
    private void openMainNpu() {
        NpuEnable.Status s = NpuEnable.status();
        if (s.probed && (s.on || !s.supported)) {
            showSettingsPage(2, false, npuTurnOnBtn);
            togglePanel(settingsSheet, mainNpuCard);
        } else {
            openNpuWarningFromMain();
        }
        refreshNpuRow();
    }

    private void openNpuWarningFromMain() {
        if (NpuEnable.isBusy()) {
            Toast.makeText(this,
                    "NPU turn-on is working; give it a few seconds.",
                    Toast.LENGTH_SHORT).show();
            return;
        }
        settingsReturnGroup = -1; // B/confirm returns to main
        togglePanel(npuSheet, mainNpuCard);
    }

    private void stylePillButton(Button b, float size) {
        b.setTextSize(TypedValue.COMPLEX_UNIT_DIP, size * uiScale);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        b.setTextColor(Color.WHITE);
        b.setAllCaps(false);
        b.setPadding(dp(20), 0, dp(20), 0);
    }

    private LinearLayout buildModeRow(final int mode) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.VERTICAL);
        row.setGravity(Gravity.CENTER);
        row.setPadding(dp(10), dp(8), dp(10), dp(8));
        row.setContentDescription(ModeController.modeName(mode));
        makeFocusable(row, 16f);
        row.setOnClickListener(v -> {
            selectMode(mode, true);
            if (!busy && mode != activeMode) applySelectedDirect();
        });

        LinearLayout topLine = new LinearLayout(this);
        topLine.setOrientation(LinearLayout.HORIZONTAL);
        topLine.setGravity(Gravity.CENTER_VERTICAL);
        topLine.addView(new View(this), new LinearLayout.LayoutParams(
                0, dp(1), 1f));
        FrameLayout iconBox = new FrameLayout(this);
        iconBox.setBackground(glass(24, 0, 0,
                Color.argb(40, 255, 255, 255), Color.argb(26, 255, 255, 255)));
        Icons.IconView icon = new Icons.IconView(this,
                Icons.MODE_ICON_TYPES[mode], Theme.muted());
        iconBox.addView(icon, new FrameLayout.LayoutParams(
                dp(28), dp(28), Gravity.CENTER));
        modeIconViews[mode] = icon;
        topLine.addView(iconBox, new LinearLayout.LayoutParams(dp(46), dp(46)));
        LinearLayout checkSlot = new LinearLayout(this);
        checkSlot.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        Icons.IconView check = new Icons.IconView(this, Icons.CHECK, Theme.accent());
        check.setVisibility(View.INVISIBLE);
        checkSlot.addView(check, new LinearLayout.LayoutParams(dp(24), dp(24)));
        checkViews[mode] = check;
        topLine.addView(checkSlot, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(topLine, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView label = text(ModeController.modeName(mode), 17,
                Theme.text(), true);
        label.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams labelLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        labelLp.topMargin = dp(7);
        row.addView(label, labelLp);
        if (mode == TuneEngine.MODE_AUTO) {
            row.setOnLongClickListener(v -> {
                int t = AutoFps.cycleTarget(this);
                refreshAutoTexts();
                Toast.makeText(this, "Auto target: " + t + " FPS",
                        Toast.LENGTH_SHORT).show();
                return true;
            });
        }
        modeRows[mode] = row;
        return row;
    }

    /** Live speeds card: label + value, bar below, white limit line. */
    private LinearLayout buildFeedCard() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setPadding(dp(22), dp(16), dp(22), dp(16));
        card.setBackground(dashCard());

        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        titleRow.addView(text("Live speeds", 18, Theme.text(), true),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        LinearLayout liveRow = new LinearLayout(this);
        liveRow.setOrientation(LinearLayout.HORIZONTAL);
        liveRow.setGravity(Gravity.CENTER_VERTICAL);
        liveRow.addView(new Icons.IconView(this, Icons.DOT, Theme.accent()),
                new LinearLayout.LayoutParams(dp(10), dp(10)));
        liveRow.addView(text(" LIVE", 12, Theme.accent(), true));
        titleRow.addView(liveRow);
        card.addView(titleRow);

        String[] clusters = TuneEngine.clusterNames();
        String[] barLabels = new String[]{"", "", "", "GPU"};
        for (int i = 0; i < Math.min(3, clusters.length); i++) barLabels[i] = clusters[i];
        for (int i = 0; i < 4; i++) {
            BarRow row = new BarRow();
            row.policyIndex = i;
            LinearLayout block = new LinearLayout(this);
            block.setOrientation(LinearLayout.VERTICAL);
            LinearLayout line = new LinearLayout(this);
            line.setOrientation(LinearLayout.HORIZONTAL);
            line.setGravity(Gravity.CENTER_VERTICAL);
            line.addView(text(barLabels[i], 14, Theme.muted(), true),
                    new LinearLayout.LayoutParams(0,
                            ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            row.value = text("…", 15, Theme.text(), true);
            row.value.setGravity(Gravity.END);
            line.addView(row.value);
            block.addView(line);
            row.bar = new BarView(this);
            LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(12));
            barLp.topMargin = dp(9);
            block.addView(row.bar, barLp);
            row.line = block;
            if (i < 3 && i >= TuneEngine.policyCount())
                block.setVisibility(View.GONE);
            LinearLayout.LayoutParams blockLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            blockLp.topMargin = dp(i == 0 ? 20 : 22);
            card.addView(block, blockLp);
            barRows[i] = row;
        }
        return card;
    }

    @Override protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putInt("selectedMode", selectedMode);
    }

    @Override protected void onResume() {
        super.onResume();
        activeInstance = new java.lang.ref.WeakReference<>(this);
        foreground = true;
        FpsHudService.setMainForeground(true); // HUD never covers own app
        // ColdTune is in front now: a game left behind is no longer
        // the current foreground, so Clear RAM may close it.
        QuickPanelService.noteCurrentTop(getPackageName());
        // App resume is a revival path: if LMK killed the survival
        // service while playing, restart it now that we are front.
        MemoryShield.reconcile(this, "app resume", false);
        // LED/fan drift check on app open (code96), incl. first
        // open after an update install.
        LedRestore.restoreAsync(this, "app resume");
        FanRestore.restoreAsync(this, "app resume");
        if (ColdTuneService.panelSurvival(this)
                || CacheGuard.isEnabled(this)
                || MemoryShield.isEnabled(this)) {
            try { ColdTuneService.refresh(this); } catch (Exception ignored) { }
        }
        // Warm the Memory Shield gate cache off the UI thread
        // (getprop spawns), then refresh its Settings row.
        new Thread(() -> {
            MemoryShield.available(this);
            handler.post(this::refreshShieldRow);
        }, "coldtune-shield-gate").start();
        refreshQuickPanelRows(); // permission status after system settings
        refreshUpdateRows();
        maybeAutoCheckUpdates();
        refreshCacheGuardRow(); // drop stats after playing
        refreshShieldRow();
        refreshFpsHudRow(); // HUD may have been toggled in panel
        refreshSettingsSummaries();
        QuickPanelService.refreshFloating(); // hidden over ColdTune itself
        FpsHudService.ensureRunning(this); // left-on HUD returns too
        if (setupVisible) {
            setupOverlay.setAlpha(1f);
            setupSteps[setupStep - 1].setAlpha(1f);
            refreshSetupPermissions(true);
            handler.removeCallbacks(setupPoll);
            handler.postDelayed(setupPoll, 1000);
            // Returning from system settings can drop focus; restore it
            // to a setup control so the D-pad keeps working.
            if (!isSetupControl(getCurrentFocus())) {
                focusSetupControl(isSetupControl(selectedSetupView)
                        ? selectedSetupView : setupDefaultFocus());
            }
        }
        if (!busy) refreshDetection(false);
        // onPause cancels the ring glide; re-couple exactly on return,
        // topmost layer only (never resurrect the main ring over a sheet).
        realignActiveRing();
        handler.removeCallbacks(ticker);
        handler.post(ticker);
    }

    @Override protected void onPause() {
        if (activeInstance != null && activeInstance.get() == this) {
            activeInstance.clear();
        }
        foreground = false;
        FpsHudService.setMainForeground(false); // HUD may return over game
        // Reopening main/sheets starts touch mode (ring hidden).
        // Setup keeps mode across Android permission screens.
        if (!setupVisible) controllerRingOn = false;
        QuickPanelService.noteMainPaused();
        handler.removeCallbacks(ticker);
        handler.removeCallbacks(setupPoll);
        // Invalidate every transition token first: animator cancel
        // fires end callbacks, and none may re-show a ring now.
        sheetTransitionGen++;
        settingsPageGen++;
        setupTransitionGen++;
        setupSelectionGen++;
        setupRingHeld = false;
        entranceAnimating = false;
        if (focusRing != null) focusRing.hold();
        if (sheetRing != null) sheetRing.hold();
        if (setupRing != null) setupRing.hold();
        for (ValueAnimator a : new ArrayList<>(running)) a.cancel();
        if (sheetOpen || sheetAnimating) {
            sheetOpen = false;
            sheetAnimating = false;
            sheetSwitchPending = false;
            settingsPageAnimating = false;
            activeSheet = null;
            if (settingsSheet != null) settingsSheet.setVisibility(View.INVISIBLE);
            if (themeSheet != null) themeSheet.setVisibility(View.INVISIBLE);
            if (aboutSheet != null) aboutSheet.setVisibility(View.INVISIBLE);
            if (updateSheet != null) updateSheet.setVisibility(View.INVISIBLE);
            if (shieldSheet != null) shieldSheet.setVisibility(View.INVISIBLE);
            if (npuSheet != null) npuSheet.setVisibility(View.INVISIBLE);
            settingsScrim.setVisibility(View.GONE);
            gearBtn.setRotation(0f);
            if (sheetRing != null) sheetRing.reset();
            if (focusRing != null) focusRing.reset();
            blockMainInput(false);
        }
        super.onPause();
    }

    @Override public boolean dispatchTouchEvent(MotionEvent event) {
        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
            noteTouchInput();
        }
        return super.dispatchTouchEvent(event);
    }

    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        inputTrapped(); // expire any stuck transition trap first
        int code = event.getKeyCode();
        if ((setupVisible || sheetOpen || sheetAnimating)
                && event.getAction() == KeyEvent.ACTION_DOWN) {
            recordInput("type=key source=0x"
                    + Integer.toHexString(event.getSource())
                    + " action=" + event.getAction()
                    + " keycode=" + code
                    + " scan=" + event.getScanCode()
                    + " repeat=" + event.getRepeatCount()
                    + " axes x=0 y=0 z=0 rz=0 hatX=0 hatY=0"
                    + " page=" + inputPageLabel()
                    + " focus=" + viewLabel(getCurrentFocus())
                    + " chain=" + sheetFocusChain().size()
                    + " decision=key-routed");
        }
        boolean down = event.getAction() == KeyEvent.ACTION_DOWN;
        boolean first = event.getRepeatCount() == 0;
        boolean dpad = code == KeyEvent.KEYCODE_DPAD_UP
                || code == KeyEvent.KEYCODE_DPAD_DOWN
                || code == KeyEvent.KEYCODE_DPAD_LEFT
                || code == KeyEvent.KEYCODE_DPAD_RIGHT;
        boolean activate = code == KeyEvent.KEYCODE_BUTTON_A
                || code == KeyEvent.KEYCODE_DPAD_CENTER
                || code == KeyEvent.KEYCODE_ENTER
                || code == KeyEvent.KEYCODE_NUMPAD_ENTER;
        boolean gamepadButton = code >= KeyEvent.KEYCODE_BUTTON_A
                && code <= KeyEvent.KEYCODE_BUTTON_MODE;

        // Topmost layer owns ALL gamepad input. While setup or any
        // sheet is open, D-pad/A/B/other buttons are routed there
        // only and consumed: the main menu underneath can never move,
        // scroll, or activate (Kenjiro confirmed stick/D-pad moved
        // main under About).
        if (setupVisible) {
            if (!down) return dpad || activate || gamepadButton
                    || code == KeyEvent.KEYCODE_BACK;
            if (code == KeyEvent.KEYCODE_BUTTON_B
                    || code == KeyEvent.KEYCODE_BACK) {
                if (first) {
                    if (setupStep == 2 && permIndex > 0)
                        showPermIndex(permIndex - 1);
                    else if (setupStep > 1) goSetupStep(setupStep - 1);
                    else if (setupReplay) finishSetup();
                    else finish();
                }
                return true;
            }
            if (dpad) {
                noteControllerNavigation();
                return handleSetupKey(code);
            }
            if (activate) return first && handleSetupKey(code) || true;
            return gamepadButton;
        }
        if (sheetOpen || sheetAnimating) {
            if (!down) return dpad || activate || gamepadButton
                    || code == KeyEvent.KEYCODE_BACK;
            if (code == KeyEvent.KEYCODE_BUTTON_B
                    || code == KeyEvent.KEYCODE_BACK) {
                if (first && !inputTrapped()) {
                    if (activeSheet == settingsSheet && settingsGroup >= 0) {
                        settingsBack();
                    } else if (activeSheet != settingsSheet
                            && settingsReturnGroup >= 0) {
                        returnToSettingsGroup();
                    } else {
                        closePanel();
                    }
                }
                return true;
            }
            if (dpad) noteControllerNavigation();
            if (inputTrapped())
                return dpad || activate || gamepadButton;
            if (dpad) {
                String decision = moveSheetFocus(
                        code == KeyEvent.KEYCODE_DPAD_UP ? View.FOCUS_UP
                        : code == KeyEvent.KEYCODE_DPAD_DOWN ? View.FOCUS_DOWN
                        : code == KeyEvent.KEYCODE_DPAD_LEFT ? View.FOCUS_LEFT
                        : View.FOCUS_RIGHT);
                recordInput("type=key source=0x"
                        + Integer.toHexString(event.getSource())
                        + " action=" + event.getAction()
                        + " keycode=" + code
                        + " page=" + inputPageLabel()
                        + " focus=" + viewLabel(getCurrentFocus())
                        + " decision=" + decision);
                return true;
            }
            if (activate) {
                if (first) activateSheetSelected();
                return true;
            }
            return gamepadButton;
        }

        if (down && dpad) {
            noteControllerNavigation();
            moveMainFocus(code == KeyEvent.KEYCODE_DPAD_UP ? View.FOCUS_UP
                    : code == KeyEvent.KEYCODE_DPAD_DOWN ? View.FOCUS_DOWN
                    : code == KeyEvent.KEYCODE_DPAD_LEFT ? View.FOCUS_LEFT
                    : View.FOCUS_RIGHT);
            return true;
        }
        if (down && first) {
            if (code == KeyEvent.KEYCODE_BUTTON_B
                    || code == KeyEvent.KEYCODE_BACK) {
                finish();
                return true;
            }
            if (code == KeyEvent.KEYCODE_BUTTON_A) {
                View f = selectedMainView != null
                        ? selectedMainView : getCurrentFocus();
                recordInput("type=activate page=main selected="
                        + viewLabel(f) + " activated=" + viewLabel(f)
                        + " androidFocus=" + viewLabel(getCurrentFocus())
                        + " focusMismatch=" + (getCurrentFocus() != f)
                        + " mismatch=false");
                if (f == applyBtn) {
                    if (!busy) applySelectedDirect();
                    return true;
                }
                if (f != null && f.isClickable()) {
                    f.performClick();
                    return true;
                }
            }
        }
        return super.dispatchKeyEvent(event);
    }

    /**
     * Left stick / hat axes: while setup or a sheet is open, consume
     * every joystick motion event and translate deflection into
     * D-pad movement inside that top layer only. The main menu
     * underneath receives nothing.
     */
    @Override public boolean dispatchGenericMotionEvent(MotionEvent event) {
        if (handleStickMotion(event, "activity")) return true;
        return super.dispatchGenericMotionEvent(event);
    }

    @Override public boolean onGenericMotionEvent(MotionEvent event) {
        if (handleStickMotion(event, "activity-on")) return true;
        return super.onGenericMotionEvent(event);
    }

    /**
     * Stick routing, deliberately source-agnostic: code73 required
     * the joystick class bit and the stick stayed dead on Kenjiro's
     * Portal while A/B worked, so any generic-motion event with a
     * deflected X/Y/Z/RZ/hat axis while setup/a sheet is open is
     * treated as stick input. Direction choice and latch live in
     * StickDirection: code74's INPUT log proved events arrive and
     * focus moves, but dominant-axis picking flipped Y -> X inside
     * one diagonal push and stepped backwards. Y now has priority
     * and the opposite step is latched until neutral or a clear
     * opposite push after 300 ms. Every decision, chosen direction
     * and latch reason are recorded for Copy report INPUT.
     */
    private boolean handleStickMotion(MotionEvent event, String via) {
        float ax = event.getAxisValue(MotionEvent.AXIS_X);
        float ay = event.getAxisValue(MotionEvent.AXIS_Y);
        float az = event.getAxisValue(MotionEvent.AXIS_Z);
        float arz = event.getAxisValue(MotionEvent.AXIS_RZ);
        float hatX = event.getAxisValue(MotionEvent.AXIS_HAT_X);
        float hatY = event.getAxisValue(MotionEvent.AXIS_HAT_Y);
        String axes = String.format(Locale.US,
                "axes x=%.2f y=%.2f z=%.2f rz=%.2f hatX=%.2f hatY=%.2f",
                ax, ay, az, arz, hatX, hatY);
        boolean trapped = !setupVisible && inputTrapped();
        StickDirection.Result r = stickDirection.process(
                ax, ay, az, arz, hatX, hatY,
                event.getEventTime(), !trapped);
        String dir = " dir=" + StickDirection.name(r.direction)
                + " latch=" + r.reason;
        String prefix = "type=motion via=" + via + " source=0x"
                + Integer.toHexString(event.getSource())
                + " action=" + event.getAction() + " keycode=- "
                + axes + dir
                + " page=" + inputPageLabel()
                + " focus=" + viewLabel(getCurrentFocus())
                + " chain=" + sheetFocusChain().size() + ringState();

        if (!r.step) {
            if (r.direction != 0 && !controllerRingOn) {
                // Stick moved to navigate even though latch/edge held
                // the step: ring turns on where selection already is.
                noteControllerNavigation();
                showRingOnCurrentSelection();
            }
            if ("neutral-reset".equals(r.reason)) {
                recordInput(prefix + " decision=neutral-reset");
            } else if ("neutral".equals(r.reason)
                    && Math.abs(ax) <= 0.05f && Math.abs(ay) <= 0.05f
                    && Math.abs(az) <= 0.05f && Math.abs(arz) <= 0.05f
                    && hatX == 0f && hatY == 0f) {
                recordInputThrottled("motion-no-axis",
                        prefix + String.format(Locale.US,
                                " pointer x=%.0f y=%.0f",
                                event.getX(), event.getY())
                        + " decision=no-axis-deflection");
            } else if (r.direction != 0
                    || Math.abs(ax) > 0.05f || Math.abs(ay) > 0.05f
                    || Math.abs(az) > 0.05f || Math.abs(arz) > 0.05f
                    || hatX != 0f || hatY != 0f) {
                recordInputThrottled(r.reason + "-" + r.direction,
                        prefix + " decision=" + r.reason);
            }
            // Main layer: only consume deflected stick events, so
            // neutral generic motion keeps stock behavior.
            return setupVisible || sheetOpen || sheetAnimating
                    || r.direction != 0;
        }

        noteControllerNavigation();
        String decision;
        if (setupVisible) {
            handleSetupKey(r.direction == View.FOCUS_UP
                    ? KeyEvent.KEYCODE_DPAD_UP
                    : r.direction == View.FOCUS_DOWN
                    ? KeyEvent.KEYCODE_DPAD_DOWN
                    : r.direction == View.FOCUS_LEFT
                    ? KeyEvent.KEYCODE_DPAD_LEFT
                    : KeyEvent.KEYCODE_DPAD_RIGHT);
            decision = "setup-move";
        } else if (sheetOpen || sheetAnimating) {
            decision = moveSheetFocus(r.direction);
        } else {
            moveMainFocus(r.direction);
            decision = "main-move:" + viewLabel(selectedMainView);
        }
        recordInput(prefix + " decision=" + decision + ringState());
        return true;
    }

    // ---------- entrance ----------

    private void runEntrance() {
        if (entranceDone || reducedMotion) { entranceDone = true; return; }
        entranceDone = true;
        entranceAnimating = true;
        if (mainModePill != null) mainModePill.setAlpha(0f);
        if (focusRing != null) focusRing.hold();
        List<View> views = new ArrayList<>();
        views.add(feedCard);
        for (LinearLayout r : modeRows) if (r != null) views.add(r);
        if (mainNpuCard != null) views.add(mainNpuCard);
        for (int i = 0; i < views.size(); i++) {
            View v = views.get(i);
            v.setAlpha(0f);
            v.setTranslationY(dpf(14));
            ValueAnimator a = anim(520);
            a.setStartDelay(i * 55L);
            a.setFloatValues(0f, 1f);
            a.addUpdateListener(x -> {
                float t = (float) x.getAnimatedValue();
                v.setAlpha(t);
                v.setTranslationY(dpf(14) * (1f - t));
            });
            a.start();
        }
        animateBarsIn();
        // Ring held while rows rise; snap directly onto the selected
        // mode row once the last row settles (no float/below-then-up).
        handler.postDelayed(() -> {
            entranceAnimating = false;
            if (mainModePill != null) {
                prevPillMode = -2;
                moveMainPill(false);
            }
            if (!setupVisible && !sheetOpen && !sheetAnimating
                    && focusRing != null) {
                View landing = selectedMainView != null
                        ? selectedMainView : modeRows[selectedMode];
                selectedMainView = landing;
                Object tag = landing.getTag();
                focusRing.moveTo(landing,
                        tag instanceof Float ? (Float) tag : 14f);
            }
            recordInput("type=sheet-transition phase=entrance-end"
                    + " ring=" + (focusRing != null
                            ? focusRing.describe() : "none"));
        }, 880);
    }

    // ---------- panel: Settings morphs from the gear (only panel) ----------

    private void togglePanel(LinearLayout panel, View opener) {
        if (sheetAnimating) return;
        if (sheetOpen && activeSheet == panel) closePanel();
        else if (sheetOpen) {
            // Sheet-to-sheet switch: main stays blocked/frozen in the
            // gap, its ring never reappears between sheets. Token:
            // closePanel bumps the generation; capture it so a pause
            // or newer transition makes this delayed open stale.
            sheetSwitchPending = true;
            closePanel();
            final int gen = sheetTransitionGen;
            handler.postDelayed(() -> {
                if (gen == sheetTransitionGen && sheetSwitchPending
                        && !sheetOpen)
                    openPanel(panel, opener);
            }, 540);
        }
        else openPanel(panel, opener);
    }

    private void openPanel(final LinearLayout panel, final View opener) {
        ringRestorePendingSheet = false;
        refreshQuickPanelRows();
        refreshSettingsSummaries();
        final int gen = ++sheetTransitionGen;
        sheetOpen = true;
        sheetAnimating = true;
        sheetAnimStartMs = android.os.SystemClock.uptimeMillis();
        sheetSwitchPending = false;
        activeSheet = panel;
        sheetOpener = opener;
        // Freeze/hide the main layer and HOLD every ring invisible
        // (alpha 0/GONE) from this moment until the incoming sheet
        // has fully morphed AND its stagger settled; only then does
        // the ring snap directly onto the landing control.
        blockMainInput(true);
        if (focusRing != null) focusRing.hold();
        if (sheetRing != null) sheetRing.hold();
        if (setupRing != null) setupRing.hold();
        // Landing selection chosen before the panel is visible, so
        // no focus event can adopt a first/default item meanwhile.
        final View landing = panel == themeSheet
                ? themeCards[Theme.index()]
                : panel == aboutSheet ? aboutCloseBtn
                : panel == updateSheet ? updateActionBtn
                : panel == shieldSheet ? shieldCancelBtn
                : panel == npuSheet ? npuConfirmBtn
                : panel == settingsSheet
                        ? settingsLandingFocus(settingsGroup)
                        : settingsCloseBtn;
        if (landing != null) {
            selectedSheetView = landing;
            rememberSettingsSelection(landing);
        }
        recordInput("type=sheet-transition phase=open-start gen=" + gen
                + " panel=" + inputPageLabel()
                + " target=" + viewLabel(landing)
                + " ring=hidden alpha=0 visibility=gone");
        disableScrollBars(root);
        // FLASH FIX: the panel is INVISIBLE but already laid out, so its
        // bounds are valid now. Compute pivot/start scale and apply the
        // morph start state (alpha 0, tiny scale, children hidden) BEFORE
        // setVisibility(VISIBLE). Previously VISIBLE came first and the
        // setup ran in panel.post(), so one full-size frame drew first.
        int[] openerLoc = new int[2];
        int[] panelLoc = new int[2];
        opener.getLocationOnScreen(openerLoc);
        panel.getLocationOnScreen(panelLoc);
        panel.setPivotX(openerLoc[0] + opener.getWidth() / 2f - panelLoc[0]);
        panel.setPivotY(openerLoc[1] + opener.getHeight() / 2f - panelLoc[1]);
        final float startScale = Math.max(0.06f,
                opener.getWidth() / (float) Math.max(1, panel.getWidth()));
        if (!reducedMotion) {
            panel.setAlpha(0f);
            panel.setScaleX(startScale);
            panel.setScaleY(startScale);
            prepareStagger(panel);
            panel.setLayerType(View.LAYER_TYPE_HARDWARE, null);
        }
        settingsScrim.setAlpha(reducedMotion ? 1f : 0f);
        settingsScrim.setVisibility(View.VISIBLE);
        if (!reducedMotion) {
            ValueAnimator scrimIn = anim(380);
            scrimIn.setFloatValues(0f, 1f);
            scrimIn.addUpdateListener(x ->
                    settingsScrim.setAlpha((float) x.getAnimatedValue()));
            scrimIn.start();
        }
        panel.setVisibility(View.VISIBLE);
        panel.postOnAnimation(() -> {
            if (gen != sheetTransitionGen || activeSheet != panel
                    || !sheetAnimating) return;
            animatePanel(panel, startScale, 1f, 0f, 1f, 620, () -> {
                if (gen != sheetTransitionGen || activeSheet != panel)
                    return;
                panel.setLayerType(View.LAYER_TYPE_NONE, null);
                panel.setScaleX(1f);
                panel.setScaleY(1f);
                panel.setAlpha(1f);
                // Stagger is timed to settle inside the morph, so
                // bounds are final now. Explicit ring sync, not
                // requestFocus alone. Selection may have been moved
                // by touch during the morph: snap to current
                // selection if it is in this sheet, else landing.
                sheetAnimating = false;
                if (panel == updateSheet) refreshUpdateSheet();
                if (panel == aboutSheet && aboutGauge != null)
                    aboutGauge.sweep();
                View target = selectedSheetView;
                if (target == null || !isInActiveSheet(target))
                    target = landing;
                if (target != null) focusSheetView(target);
                recordInput("type=sheet-transition phase=open-end gen="
                        + gen + " panel=" + inputPageLabel()
                        + " target=" + viewLabel(target)
                        + " ring=" + (sheetRing != null
                                ? sheetRing.describe() : "none"));
            });
            if (opener == gearBtn) animateGear(180f);
            staggerRows(panel);
        });
    }

    private void closePanel() {
        if (!sheetOpen && !sheetAnimating) return;
        final LinearLayout panel = activeSheet != null ? activeSheet : settingsSheet;
        final View opener = sheetOpener != null ? sheetOpener : gearBtn;
        final int gen = ++sheetTransitionGen;
        sheetOpen = false;
        sheetAnimating = true;
        sheetAnimStartMs = android.os.SystemClock.uptimeMillis();
        // Ring invisible from the first close frame; it must not
        // float over the shrinking sheet or the main screen.
        if (sheetRing != null) sheetRing.hold();
        if (focusRing != null) focusRing.hold();
        if (setupRing != null) setupRing.hold();
        recordInput("type=sheet-transition phase=close-start gen=" + gen
                + " panel=" + inputPageLabel()
                + " target=" + viewLabel(selectedSheetView)
                + " ring=hidden alpha=0 visibility=gone");
        int[] openerLoc = new int[2];
        int[] panelLoc = new int[2];
        opener.getLocationOnScreen(openerLoc);
        panel.getLocationOnScreen(panelLoc);
        panel.setPivotX(openerLoc[0] + opener.getWidth() / 2f - panelLoc[0]);
        panel.setPivotY(openerLoc[1] + opener.getHeight() / 2f - panelLoc[1]);
        float endScale = Math.max(0.06f,
                opener.getWidth() / (float) Math.max(1, panel.getWidth()));
        if (!reducedMotion) panel.setLayerType(View.LAYER_TYPE_HARDWARE, null);
        if (reducedMotion) {
            settingsScrim.setVisibility(View.GONE);
        } else {
            ValueAnimator scrimOut = anim(420);
            scrimOut.setFloatValues(settingsScrim.getAlpha(), 0f);
            scrimOut.addUpdateListener(x ->
                    settingsScrim.setAlpha((float) x.getAnimatedValue()));
            scrimOut.addListener(new AnimatorListenerAdapter() {
                @Override public void onAnimationEnd(Animator animation) {
                    settingsScrim.setVisibility(View.GONE);
                    settingsScrim.setAlpha(1f);
                }
            });
            scrimOut.start();
        }
        animatePanel(panel, panel.getScaleX(), endScale, panel.getAlpha(), 0f, 520, () -> {
            if (gen != sheetTransitionGen) return;
            panel.setAlpha(0f);
            panel.setVisibility(View.INVISIBLE);
            panel.setLayerType(View.LAYER_TYPE_NONE, null);
            panel.setScaleX(1f);
            panel.setScaleY(1f);
            panel.setAlpha(1f);
            sheetAnimating = false;
            activeSheet = null;
            if (!sheetSwitchPending) {
                settingsReturnGroup = -1;
                showSettingsPage(-1, false);
                // Fully closed: unfreeze main and snap its ring back
                // coupled onto the selected mode row.
                blockMainInput(false);
                if (focusRing != null) focusRing.hold();
                View landing = (opener == gearBtn
                        || opener == mainNpuCard)
                        ? opener : modeRows[selectedMode];
                selectedMainView = landing;
                landing.requestFocus();
                Object tag = landing.getTag();
                if (focusRing != null) focusRing.moveTo(
                        landing,
                        tag instanceof Float ? (Float) tag : 14f);
            }
            recordInput("type=sheet-transition phase=close-end gen="
                    + gen + " switchPending=" + sheetSwitchPending
                    + " ring=" + (sheetRing != null
                            ? sheetRing.describe() : "none"));
        });
        if (opener == gearBtn) animateGear(0f);
    }

    private void animatePanel(final LinearLayout panel, float fromScale, float toScale,
                              float fromAlpha, float toAlpha,
                              long duration, Runnable onEnd) {
        if (reducedMotion) {
            panel.setScaleX(toScale);
            panel.setScaleY(toScale);
            panel.setAlpha(toAlpha);
            onEnd.run();
            return;
        }
        panel.setScaleX(fromScale);
        panel.setScaleY(fromScale);
        panel.setAlpha(fromAlpha);
        ValueAnimator a = anim(duration);
        a.setFloatValues(0f, 1f);
        a.addUpdateListener(x -> {
            float t = (float) x.getAnimatedValue();
            float sc = fromScale + (toScale - fromScale) * t;
            panel.setScaleX(sc);
            panel.setScaleY(sc);
            panel.setAlpha(fromAlpha + (toAlpha - fromAlpha) * t);
        });
        a.addListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(Animator animation) { onEnd.run(); }
        });
        a.start();
    }

    /** Hide panel children before the panel becomes VISIBLE (flash fix). */
    private void prepareStagger(LinearLayout panel) {
        for (int i = 0; i < panel.getChildCount(); i++) {
            View v = panel.getChildAt(i);
            v.setAlpha(0f);
            v.setTranslationY(dpf(10));
        }
    }

    private void staggerRows(LinearLayout panel) {
        // Timed to settle INSIDE the 620 ms panel morph for any child
        // count (About footer previously ended ~850 ms, after the
        // ring landing: ring sat below, then the row rose into it).
        int count = Math.max(1, panel.getChildCount());
        long step = count > 1
                ? Math.min(45L, 200L / (count - 1)) : 0L;
        for (int i = 0; i < panel.getChildCount(); i++) {
            View v = panel.getChildAt(i);
            if (reducedMotion) { v.setAlpha(1f); v.setTranslationY(0f); continue; }
            ValueAnimator a = anim(340);
            a.setStartDelay(60L + i * step);
            a.setFloatValues(0f, 1f);
            a.addUpdateListener(x -> {
                float t = (float) x.getAnimatedValue();
                v.setAlpha(t);
                v.setTranslationY(dpf(10) * (1f - t));
            });
            a.start();
        }
    }

    // ---------- settings panel (gear) ----------

    private Icons.IconView chevronIcon() {
        Icons.IconView v = new Icons.IconView(this, Icons.CHEVRON, Theme.muted());
        v.setLayoutParams(new LinearLayout.LayoutParams(dp(24), dp(24)));
        return v;
    }

    private LinearLayout settingsRow(String title, String subtitle, View valueView,
                                     Runnable onTap) {
        return settingsRowH(title, subtitle, valueView, onTap, 56);
    }

    private LinearLayout settingsRowH(String title, String subtitle, View valueView,
                                      Runnable onTap, int heightDp) {
        return settingsRowH(title, subtitle, valueView, onTap,
                heightDp, 7, 6);
    }

    private LinearLayout settingsRowH(String title, String subtitle, View valueView,
                                      Runnable onTap, int heightDp,
                                      int padVDp, int marginTopDp) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(14), dp(padVDp), dp(14), dp(padVDp));
        row.setBackground(glass(25, Color.argb(48, 255, 255, 255), 1f,
                Color.argb(34, 255, 255, 255), Color.argb(18, 255, 255, 255)));
        makeFocusable(row, 25f);
        row.setContentDescription(title);
        row.setOnClickListener(v -> onTap.run());
        LinearLayout labels = new LinearLayout(this);
        labels.setOrientation(LinearLayout.VERTICAL);
        labels.addView(text(title, 15, Theme.text(), true));
        if (subtitle != null && !subtitle.isEmpty()) {
            if (subtitle.indexOf('\n') >= 0) {
                TextView sub = multiText(subtitle, 12, Theme.muted(), false, 2);
                sub.setEllipsize(null);
                labels.addView(sub);
            } else {
                labels.addView(text(subtitle, 12, Theme.muted(), false));
            }
        }
        row.addView(labels, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (valueView != null) row.addView(valueView);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(heightDp));
        lp.topMargin = dp(marginTopDp);
        row.setLayoutParams(lp);
        return row;
    }

    private TextView togglePill(boolean on) {
        TextView t = text(on ? "ON" : "OFF", 12, on ? Theme.onAccent() : Theme.muted(), true);
        t.setGravity(Gravity.CENTER);
        t.setPadding(dp(14), dp(6), dp(14), dp(6));
        t.setBackground(glass(14, on ? 0 : Color.argb(90, 255, 255, 255), on ? 0 : 1f,
                on ? Theme.accent() : Color.TRANSPARENT, on ? Theme.accent2() : Color.TRANSPARENT));
        return t;
    }

    /**
     * Toggle morph (code97): pill slides/pops and its drawn icon
     * fills in. Icon + ON/OFF text both stay. No motion when the
     * state did not change or Animations is off.
     */
    private void setTogglePill(TextView pill, boolean on) {
        if (pill == null) return;
        boolean changed = !pill.getText().toString()
                .equals(on ? "ON" : "OFF");
        TextView t = togglePill(on);
        pill.setText(t.getText());
        pill.setTextColor(t.getCurrentTextColor());
        pill.setBackground(t.getBackground());
        Icons.IconView icon = toggleIcons.get(pill);
        if (icon != null) {
            icon.setTint(on ? Theme.accent() : Theme.muted());
            icon.setMorph(on, changed && !reducedMotion);
        }
        if (changed && !reducedMotion) {
            pill.setTranslationX(dpf(on ? -6 : 6));
            pill.setScaleX(0.88f); pill.setScaleY(0.88f);
            pill.animate().translationX(0f).scaleX(1f).scaleY(1f)
                    .setDuration(340).setInterpolator(POP).start();
        } else {
            pill.setTranslationX(0f);
            pill.setScaleX(1f); pill.setScaleY(1f);
        }
    }

    /** Settings value cell: morphing drawn icon + ON/OFF pill. */
    private LinearLayout toggleValue(int icon, boolean on,
                                     TextView[] pillOut) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.HORIZONTAL);
        box.setGravity(Gravity.CENTER_VERTICAL);
        Icons.IconView iv = new Icons.IconView(this, icon,
                on ? Theme.accent() : Theme.muted());
        iv.setMorph(on, false);
        box.addView(iv, new LinearLayout.LayoutParams(dp(24), dp(24)));
        TextView pill = togglePill(on);
        LinearLayout.LayoutParams pillLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        pillLp.leftMargin = dp(8);
        box.addView(pill, pillLp);
        toggleIcons.put(pill, iv);
        pillOut[0] = pill;
        return box;
    }

    private void refreshTogglePills() {
        setTogglePill(animToggleValue, animationsPref);
        setTogglePill(wattsToggleValue, showWattsPref);
        if (bootToggleValue != null) {
            setTogglePill(bootToggleValue, bootReapplyPref);
        }
        setTogglePill(matchLedToggleValue, Theme.matchLed());
        refreshQuickPanelRows();
        refreshCacheGuardRow();
        refreshShieldRow();
        refreshFpsHudRow();
        refreshSettingsSummaries();
    }

    /** Cache Guard toggle pill + live drop stats in the subtitle. */
    private void refreshCacheGuardRow() {
        if (guardToggleValue == null) return;
        setTogglePill(guardToggleValue, CacheGuard.isEnabled(this));
        if (guardRowSubtitle != null) {
            guardRowSubtitle.setText(CacheGuard.subtitle());
        }
        refreshSettingsSummaries();
    }

    private void toggleCacheGuard() {
        boolean on = !CacheGuard.isEnabled(this);
        CacheGuard.setEnabled(this, on);
        try { ColdTuneService.refresh(this); } catch (Exception ignored) { }
        refreshCacheGuardRow();
        Toast.makeText(this, on
                ? "Cache Guard on. It frees clean file cache gently "
                        + "before memory runs out."
                : "Cache Guard off.",
                Toast.LENGTH_LONG).show();
    }

    /** Memory Shield pill + state subtitle (Off / On / unavailable / error). */
    private void refreshShieldRow() {
        if (shieldToggleValue == null) return;
        setTogglePill(shieldToggleValue, MemoryShield.isEnabled(this));
        if (shieldRowSubtitle != null) {
            shieldRowSubtitle.setText(MemoryShield.subtitle(this));
        }
        if (shieldRow != null) {
            shieldRow.setAlpha(MemoryShield.available(this)
                    || MemoryShield.isEnabled(this) ? 1f : 0.55f);
        }
        refreshSettingsSummaries();
    }

    private void toggleMemoryShield() {
        if (MemoryShield.isBusy()) {
            Toast.makeText(this, "Memory Shield is working; give it a few seconds.",
                    Toast.LENGTH_SHORT).show();
            return;
        }
        if (MemoryShield.isEnabled(this)) {
            // Turning OFF is direct: restore immediately, no warning.
            MemoryShield.appendLog(this,
                    "Memory Shield turn-off requested in Settings.");
            refreshShieldRow();
            MemoryShield.disable(this, (success, message) -> handler.post(() -> {
                try { ColdTuneService.refresh(this); } catch (Exception ignored) { }
                RevivalWatchdog.ensure(this, false, null);
                refreshShieldRow();
                Toast.makeText(this, message, Toast.LENGTH_LONG).show();
            }));
            return;
        }
        if (!MemoryShield.available(this)) {
            Toast.makeText(this, "Memory Shield is not proven on this device ("
                    + MemoryShield.gateReason(this)
                    + "). Nothing was changed.", Toast.LENGTH_LONG).show();
            refreshShieldRow();
            return;
        }
        // Turning ON first shows the warning sheet; Cancel is the
        // default focus so an accidental A press cannot enable it.
        settingsReturnGroup = 2; // Advanced
        togglePanel(shieldSheet, shieldRow != null ? shieldRow : gearBtn);
    }

    private void confirmMemoryShield() {
        MemoryShield.appendLog(this,
                "Memory Shield warning confirmed in Settings.");
        returnToSettingsGroup();
        refreshShieldRow();
        MemoryShield.enable(this, (success, message) -> handler.post(() -> {
            if (success) {
                RestartReceiver.arm(this);
                RevivalWatchdog.ensure(this, true, null);
                try { ColdTuneService.refresh(this); } catch (Exception ignored) { }
            }
            refreshShieldRow();
            Toast.makeText(this, message, Toast.LENGTH_LONG).show();
        }));
    }

    /** One clear warning before the global lmkd change. */
    private void buildShieldSheet() {
        shieldSheet = new LinearLayout(this);
        shieldSheet.setOrientation(LinearLayout.VERTICAL);
        shieldSheet.setPadding(dp(22), dp(16), dp(22), dp(16));
        shieldSheet.setBackground(panelGlass(26));
        shieldSheet.setElevation(dpf(18));

        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        titleRow.addView(new Icons.IconView(this, Icons.SHIELD, Theme.accent()),
                new LinearLayout.LayoutParams(dp(26), dp(26)));
        titleRow.addView(text("  Memory Shield", 17, Theme.text(), true));
        shieldSheet.addView(titleRow);

        TextView body = text("Experimental, Portal 2 only.\n\n"
                + "Android will only close background apps when memory "
                + "runs low. Your game and ColdTune stay alive, so M1/M2 "
                + "keep answering.\n\n"
                + "Background apps may close sooner. In extreme memory "
                + "the device can still freeze or be killed by the "
                + "kernel, so save your game first.\n\n"
                + "Turn Memory Shield off before a system update (OTA) "
                + "or before uninstalling ColdTune.",
                13, Theme.muted(), false);
        body.setSingleLine(false);
        body.setMaxLines(12);
        LinearLayout.LayoutParams bodyLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        bodyLp.topMargin = dp(12);
        shieldSheet.addView(body, bodyLp);

        LinearLayout buttons = new LinearLayout(this);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        buttons.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams buttonsLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        buttonsLp.topMargin = dp(16);

        shieldCancelBtn = new Button(this);
        shieldCancelBtn.setText("Cancel");
        stylePillButton(shieldCancelBtn, 13);
        shieldCancelBtn.setTextColor(Theme.muted());
        shieldCancelBtn.setBackground(glass(23,
                Color.argb(90, 255, 255, 255), 1f,
                Color.TRANSPARENT, Color.TRANSPARENT));
        makeFocusable(shieldCancelBtn, 23f);
        shieldCancelBtn.setOnClickListener(v -> returnToSettingsGroup());
        buttons.addView(shieldCancelBtn, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(46)));

        shieldConfirmBtn = new Button(this);
        shieldConfirmBtn.setText("Turn on Memory Shield");
        stylePillButton(shieldConfirmBtn, 13);
        shieldConfirmBtn.setTextColor(Theme.onAccent());
        shieldConfirmBtn.setBackground(glass(23, 0, 0,
                Theme.accent(), Theme.accent2()));
        makeFocusable(shieldConfirmBtn, 23f);
        shieldConfirmBtn.setOnClickListener(v -> confirmMemoryShield());
        LinearLayout.LayoutParams confirmLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(46));
        confirmLp.leftMargin = dp(12);
        buttons.addView(shieldConfirmBtn, confirmLp);

        shieldSheet.addView(buttons, buttonsLp);
    }

    // ---------- NPU (Settings > Advanced, approved mockup) ----------

    /** NPU card exactly like the mockup: chip icon in a circle,
     *  NPU + subtitle, OFF/ON pill, firmware row, big button. */
    private LinearLayout buildNpuCard() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(16), dp(10), dp(16), dp(12));
        card.setBackground(glass(24,
                Theme.withAlpha(Theme.accent2(), 190), 1.4f,
                Theme.withAlpha(Theme.accent2(), 52),
                Theme.withAlpha(Theme.accent(), 30)));
        card.setContentDescription("NPU");

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        FrameLayout chipCircle = new FrameLayout(this);
        GradientDrawable circle = new GradientDrawable();
        circle.setShape(GradientDrawable.OVAL);
        circle.setColor(Theme.withAlpha(Theme.accent2(), 70));
        circle.setStroke(dp(1.4f), Theme.accent2());
        chipCircle.setBackground(circle);
        Icons.IconView chip = new Icons.IconView(this, Icons.CHIP,
                Theme.accent2());
        FrameLayout.LayoutParams chipLp = new FrameLayout.LayoutParams(
                dp(34), dp(34), Gravity.CENTER);
        chipCircle.addView(chip, chipLp);
        top.addView(chipCircle, new LinearLayout.LayoutParams(dp(52), dp(52)));
        LinearLayout labels = new LinearLayout(this);
        labels.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams labelsLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        labelsLp.leftMargin = dp(16);
        labels.addView(text("NPU", 24, Theme.text(), true));
        top.addView(labels, labelsLp);
        npuStatusPill = text("\u25cf OFF", 13, Theme.muted(), true);
        npuStatusPill.setGravity(Gravity.CENTER);
        npuStatusPill.setPadding(dp(14), dp(6), dp(14), dp(6));
        npuStatusPill.setBackground(glass(16,
                Color.argb(110, 255, 255, 255), 1f,
                Color.argb(36, 0, 0, 0), Color.argb(36, 0, 0, 0)));
        top.addView(npuStatusPill);
        card.addView(top);

        LinearLayout firmwareRow = new LinearLayout(this);
        firmwareRow.setOrientation(LinearLayout.HORIZONTAL);
        firmwareRow.setGravity(Gravity.CENTER_VERTICAL);
        firmwareRow.setPadding(dp(14), dp(6), dp(14), dp(6));
        firmwareRow.setBackground(glass(16,
                Color.argb(60, 255, 255, 255), 1f,
                Color.argb(70, 0, 0, 0), Color.argb(70, 0, 0, 0)));
        firmwareRow.addView(text("Firmware", 13, Theme.muted(), false),
                new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        npuFirmwareValue = text("Checking\u2026", 13, Theme.muted(), true);
        firmwareRow.addView(npuFirmwareValue);
        LinearLayout.LayoutParams fwLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(34));
        fwLp.topMargin = dp(8);
        card.addView(firmwareRow, fwLp);

        npuResultText = text("", 12, Theme.amber(), false);
        npuResultText.setVisibility(View.GONE);
        LinearLayout.LayoutParams resultLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        resultLp.topMargin = dp(6);
        card.addView(npuResultText, resultLp);

        npuTurnOnBtn = new Button(this);
        npuTurnOnBtn.setText("Turn on NPU (until restart)");
        stylePillButton(npuTurnOnBtn, 15);
        npuTurnOnBtn.setTextColor(Theme.onAccent());
        npuTurnOnBtn.setBackground(glass(22, 0, 0,
                Theme.accent2(), Theme.accent()));
        npuTurnOnBtn.setContentDescription("Turn on NPU (until restart)");
        makeFocusable(npuTurnOnBtn, 22f);
        npuTurnOnBtn.setOnClickListener(v -> openNpuWarning());
        LinearLayout.LayoutParams btnLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(42));
        btnLp.topMargin = dp(8);
        card.addView(npuTurnOnBtn, btnLp);

        // Credit lives inside the NPU card, always visible in
        // OFF / ON / success / failure states (code123: it was
        // clipped at the page bottom and hidden on failure).
        npuCreditView = text(
                "NPU modules by The412Banner / O3P Tools + yantalibal-null (GPL-2.0)",
                12, Theme.text(), true);
        npuCreditView.setGravity(Gravity.CENTER);
        npuCreditView.setSingleLine(false);
        npuCreditView.setMaxLines(2);
        LinearLayout.LayoutParams creditLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        creditLp.topMargin = dp(7);
        card.addView(npuCreditView, creditLp);

        LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        card.setLayoutParams(cardLp);
        return card;
    }

    /** Live NPU status pill + firmware row; probe runs off-thread. */
    private void refreshNpuRow() {
        if (npuStatusPill == null) return;
        NpuEnable.refreshAsync(this, () -> handler.post(this::refreshNpuRowUi));
        refreshNpuRowUi();
    }

    private void refreshNpuRowUi() {
        if (npuStatusPill == null) return;
        NpuEnable.Status s = NpuEnable.status();
        boolean busy = NpuEnable.isBusy();
        if (!s.probed) {
            npuStatusPill.setText("\u25cf \u2026");
            npuFirmwareValue.setText("Checking\u2026");
            npuFirmwareValue.setTextColor(Theme.muted());
        } else if (s.on) {
            npuStatusPill.setText("\u25cf ON");
            npuStatusPill.setTextColor(Theme.onAccent());
            npuStatusPill.setBackground(glass(16, 0, 0,
                    Theme.accent(), Theme.accent2()));
            npuFirmwareValue.setText(s.firmware + " \u00b7 " + s.deviceLabel + " Supported");
            npuFirmwareValue.setTextColor(Theme.accent());
        } else {
            npuStatusPill.setText("\u25cf OFF");
            npuStatusPill.setTextColor(Theme.muted());
            npuStatusPill.setBackground(glass(16,
                    Color.argb(110, 255, 255, 255), 1f,
                    Color.argb(36, 0, 0, 0), Color.argb(36, 0, 0, 0)));
            if (s.supported) {
                npuFirmwareValue.setText(s.firmware + " \u00b7 " + s.deviceLabel + " Supported");
                npuFirmwareValue.setTextColor(Theme.accent());
            } else {
                npuFirmwareValue.setText(s.firmware + " \u00b7 Not supported");
                npuFirmwareValue.setTextColor(Theme.danger());
            }
        }
        if (npuTurnOnBtn != null) {
            npuTurnOnBtn.setText(busy ? "Turning on NPU\u2026"
                    : s.on ? "NPU is ON (until restart)"
                    : "Turn on NPU (until restart)");
            npuTurnOnBtn.setAlpha(!s.probed || s.supported ? 1f : 0.55f);
        }
        if (mainNpuState != null) {
            mainNpuState.setText(busy ? " …"
                    : !s.probed ? " …" : s.on ? " ON" : " OFF");
        }
        if (mainNpuDot != null) {
            mainNpuDot.setIcon(Icons.DOT, s.on
                    ? Color.rgb(74, 222, 128) : Theme.muted());
        }
        if (mainNpuCard != null) {
            mainNpuCard.setContentDescription(busy
                    ? "NPU turning on"
                    : s.on ? "NPU ON" : "NPU OFF");
        }
        refreshSettingsSummaries();
    }

    private void openNpuWarning() {
        if (NpuEnable.isBusy()) {
            Toast.makeText(this, "NPU turn-on is working; give it a few seconds.",
                    Toast.LENGTH_SHORT).show();
            return;
        }
        NpuEnable.Status s = NpuEnable.status();
        if (s.probed && !s.supported) {
            String msg = "NPU not turned on: " + s.gateReason
                    + ". Nothing was loaded.";
            showNpuResult(msg);
            MemoryShield.appendLog(this, "NPU refused in Settings: " + msg);
            Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
            return;
        }
        if (s.on && s.ready) {
            Toast.makeText(this,
                    "NPU is already ON. Restart turns it off again.",
                    Toast.LENGTH_LONG).show();
            return;
        }
        if (npuWarningBody != null) {
            npuWarningBody.setText(s.deviceLabel + ", firmware "
                    + s.testedFirmware + " only.\n"
                    + "NPU stays on until you restart.\n"
                    + "Restart turns it off again.\n"
                    + "Apps can use the AI chip after this.");
        }
        settingsReturnGroup = 2; // Advanced
        togglePanel(npuSheet, npuTurnOnBtn != null ? npuTurnOnBtn : gearBtn);
    }

    private void showNpuResult(String msg) {
        if (npuResultText == null) return;
        npuResultText.setText(msg);
        npuResultText.setSingleLine(false);
        npuResultText.setMaxLines(3);
        npuResultText.setVisibility(View.VISIBLE);
        // Credit stays visible on failure too; removing the
        // duplicate Advanced Save log row freed the height.
        if (npuCreditView != null)
            npuCreditView.setVisibility(View.VISIBLE);
        if (npuCredit2View != null)
            npuCredit2View.setVisibility(View.VISIBLE);
    }

    private void confirmNpuEnable() {
        MemoryShield.appendLog(this, "NPU warning confirmed in Settings.");
        returnToSettingsGroup();
        refreshNpuRow();
        NpuEnable.enable(this, (success, message) -> handler.post(() -> {
            refreshNpuRow();
            if (!success) showNpuResult(message);
            else {
                if (npuResultText != null)
                    npuResultText.setVisibility(View.GONE);
                if (npuCreditView != null)
                    npuCreditView.setVisibility(View.VISIBLE);
                if (npuCredit2View != null)
                    npuCredit2View.setVisibility(View.VISIBLE);
            }
            Toast.makeText(this, message, Toast.LENGTH_LONG).show();
        }));
        // Busy state on the button right away.
        handler.postDelayed(this::refreshNpuRow, 300);
    }

    /** Warning sheet exactly like the mockup: chip, easy words,
     *  Cancel / Turn on with the ring landing on Turn on. */
    private void buildNpuSheet() {
        npuSheet = new LinearLayout(this);
        npuSheet.setOrientation(LinearLayout.VERTICAL);
        npuSheet.setGravity(Gravity.CENTER_HORIZONTAL);
        npuSheet.setPadding(dp(28), dp(20), dp(28), dp(20));
        npuSheet.setBackground(panelGlass(26));
        npuSheet.setElevation(dpf(18));

        FrameLayout chipCircle = new FrameLayout(this);
        GradientDrawable circle = new GradientDrawable();
        circle.setShape(GradientDrawable.OVAL);
        circle.setColor(Theme.withAlpha(Theme.accent2(), 80));
        circle.setStroke(dp(1.4f), Theme.accent2());
        chipCircle.setBackground(circle);
        chipCircle.addView(new Icons.IconView(this, Icons.CHIP,
                Theme.accent2()), new FrameLayout.LayoutParams(
                dp(52), dp(52), Gravity.CENTER));
        npuSheet.addView(chipCircle,
                new LinearLayout.LayoutParams(dp(84), dp(84)));

        TextView title = text("Turn on NPU?", 26, Theme.text(), true);
        title.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        titleLp.topMargin = dp(14);
        npuSheet.addView(title, titleLp);

        TextView body = multiText("Portal 2 .338 / Portal 3 .259 only.\n"
                + "NPU stays on until you restart.\n"
                + "Restart turns it off again.\n"
                + "Apps can use the AI chip after this.",
                15, Theme.muted(), false, 4);
        npuWarningBody = body;
        body.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams bodyLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        bodyLp.topMargin = dp(10);
        npuSheet.addView(body, bodyLp);

        LinearLayout buttons = new LinearLayout(this);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams buttonsLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        buttonsLp.topMargin = dp(18);

        npuCancelBtn = new Button(this);
        npuCancelBtn.setText("Cancel");
        stylePillButton(npuCancelBtn, 15);
        npuCancelBtn.setTextColor(Theme.muted());
        npuCancelBtn.setBackground(glass(24,
                Color.argb(90, 255, 255, 255), 1f,
                Color.TRANSPARENT, Color.TRANSPARENT));
        makeFocusable(npuCancelBtn, 24f);
        npuCancelBtn.setOnClickListener(v -> returnToSettingsGroup());
        buttons.addView(npuCancelBtn, new LinearLayout.LayoutParams(
                0, dp(50), 1f));

        npuConfirmBtn = new Button(this);
        npuConfirmBtn.setText("Turn on");
        stylePillButton(npuConfirmBtn, 15);
        npuConfirmBtn.setTextColor(Theme.onAccent());
        npuConfirmBtn.setBackground(glass(24, 0, 0,
                Theme.accent2(), Theme.accent()));
        makeFocusable(npuConfirmBtn, 24f);
        npuConfirmBtn.setOnClickListener(v -> confirmNpuEnable());
        LinearLayout.LayoutParams confirmLp = new LinearLayout.LayoutParams(
                0, dp(50), 1f);
        confirmLp.leftMargin = dp(16);
        buttons.addView(npuConfirmBtn, confirmLp);

        npuSheet.addView(buttons, buttonsLp);
    }

    private void refreshFpsHudRow() {
        if (fpsHudToggleValue == null) return;
        setTogglePill(fpsHudToggleValue, FpsMeter.hudEnabled(this));
        refreshSettingsSummaries();
    }

    private void toggleFpsHud() {
        boolean on = !FpsMeter.hudEnabled(this);
        if (on && !QuickPanel.hasOverlay(this)) {
            Toast.makeText(this, "First grant permission to show "
                    + "the HUD over games.", Toast.LENGTH_LONG).show();
            openOverlaySettings();
            return;
        }
        FpsMeter.setHudEnabled(this, on);
        if (on) FpsHudService.start(this); else FpsHudService.stop(this);
        refreshFpsHudRow();
        Toast.makeText(this, on ? "FPS HUD on." : "FPS HUD off.",
                Toast.LENGTH_SHORT).show();
    }

    /** Quick panel M1/M2: toggle pill + permission status, plain English. */
    private void refreshQuickPanelRows() {
        if (quickToggleValue == null) return;
        boolean on = QuickPanel.isEnabled(this) && QuickPanel.ready(this);
        setTogglePill(quickToggleValue, on);
        if (quickRowSubtitle != null) {
            quickRowSubtitle.setText(QuickPanel.statusText(this));
        }
        if (overlayRowValue != null) {
            boolean ok = QuickPanel.hasOverlay(this);
            overlayRowValue.setIcon(ok ? Icons.CHECK : Icons.CHEVRON,
                    ok ? Theme.accent() : Theme.muted());
        }
        if (accessRowValue != null) {
            boolean ok = QuickPanel.hasAccessibility(this);
            accessRowValue.setIcon(ok ? Icons.CHECK : Icons.CHEVRON,
                    ok ? Theme.accent() : Theme.muted());
        }
        refreshTriggerMapCards();
        refreshSwitch(sticksToggleValue, sticksSwitchTrack,
                sticksSwitchKnob, QuickPanel.triggerSticks(this));
        refreshSwitch(floatingToggleValue, floatingSwitchTrack,
                floatingSwitchKnob, QuickPanel.triggerFloating(this));
        refreshPermissionStrip();
        refreshSettingsSummaries();
    }

    private void refreshTriggerPill(TextView pill, boolean on) {
        setTogglePill(pill, on);
    }

    /** Settings value cell: drawn icon + ON/OFF pill. */
    private LinearLayout triggerValue(int icon, boolean on, TextView[] pillOut) {
        return toggleValue(icon, on, pillOut);
    }

    private void afterTriggerChange(String message) {
        try { ColdTuneService.refresh(this); } catch (Exception ignored) { }
        RevivalWatchdog.ensure(this, true, null);
        QuickPanelService.refreshFloating();
        refreshQuickPanelRows();
        Toast.makeText(this, message, Toast.LENGTH_LONG).show();
    }

    /** Visual card order -> QuickPanel mapping value. */
    private static final int[] TRIGGER_MAP_ORDER = {
            QuickPanel.MAP_M1, QuickPanel.MAP_M2,
            QuickPanel.MAP_BOTH, QuickPanel.MAP_OFF};

    private void selectTriggerMap(int map) {
        QuickPanel.setTriggerMap(this, map);
        String msg;
        switch (map) {
            case QuickPanel.MAP_M1:
                msg = "Panel opens with M1 only. M2 stays free for your game.";
                break;
            case QuickPanel.MAP_M2:
                msg = "Panel opens with M2 only. M1 stays free for your game.";
                break;
            case QuickPanel.MAP_BOTH:
                msg = "Panel opens with M1 + M2.";
                break;
            default:
                msg = "M1 / M2 off. Both buttons stay free for your game.";
                break;
        }
        afterTriggerChange(msg);
    }

    /** Selected card = accent fill + check; others glass. */
    private void refreshTriggerMapCards() {
        int map = QuickPanel.triggerMap(this);
        for (int i = 0; i < triggerMapCards.length; i++) {
            LinearLayout card = triggerMapCards[i];
            if (card == null) continue;
            boolean selected = TRIGGER_MAP_ORDER[i] == map;
            card.setBackground(selected
                    ? glass(18, Theme.accent(), 1.5f,
                            Theme.accent(), Theme.accent2())
                    : glass(18, Color.argb(64, 255, 255, 255), 1f,
                            Color.argb(46, 255, 255, 255),
                            Color.argb(20, 255, 255, 255)));
            if (triggerMapTitles[i] != null) {
                triggerMapTitles[i].setTextColor(selected
                        ? Theme.onAccent() : Theme.text());
            }
            if (triggerMapDefaults[i] != null) {
                triggerMapDefaults[i].setTextColor(selected
                        ? Theme.onAccent() : Theme.muted());
            }
            if (triggerMapChecks[i] != null) {
                triggerMapChecks[i].setVisibility(selected
                        ? View.VISIBLE : View.INVISIBLE);
                triggerMapChecks[i].setTint(Theme.onAccent());
            }
        }
    }

    /** Mockup switch: state text + track with knob at the end. */
    private void refreshSwitch(TextView state, FrameLayout track,
                               View knob, boolean on) {
        if (state != null) {
            state.setText(on ? "On" : "Off");
            state.setTextColor(on ? Theme.accent() : Theme.muted());
        }
        if (track != null) {
            track.setBackground(glass(14, Color.argb(64, 255, 255, 255),
                    1f, on ? Theme.accent() : Color.argb(70, 255, 255, 255),
                    on ? Theme.accent2() : Color.argb(46, 255, 255, 255)));
        }
        if (knob != null) {
            FrameLayout.LayoutParams lp =
                    (FrameLayout.LayoutParams) knob.getLayoutParams();
            lp.gravity = (on ? Gravity.END : Gravity.START)
                    | Gravity.CENTER_VERTICAL;
            knob.setLayoutParams(lp);
        }
    }

    private TextView keyChip(String label) {
        TextView chip = text(label, 13, Color.WHITE, true);
        chip.setGravity(Gravity.CENTER);
        chip.setPadding(dp(10), dp(5), dp(10), dp(5));
        chip.setBackground(glass(10, Color.argb(90, 255, 255, 255), 1f,
                Color.argb(150, 0, 0, 0), Color.argb(110, 0, 0, 0)));
        return chip;
    }

    /** One mapping card: key chip(s) + title (+ Default) + check. */
    private LinearLayout triggerMapCard(int index, String title,
                                        String... chips) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setPadding(dp(16), dp(6), dp(14), dp(6));
        makeFocusable(card, 18f);
        card.setContentDescription(title);
        final int map = TRIGGER_MAP_ORDER[index];
        card.setOnClickListener(v -> selectTriggerMap(map));
        for (String chip : chips) {
            TextView c = keyChip(chip);
            LinearLayout.LayoutParams chipLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            chipLp.rightMargin = dp(8);
            card.addView(c, chipLp);
        }
        LinearLayout labels = new LinearLayout(this);
        labels.setOrientation(LinearLayout.VERTICAL);
        TextView titleView = text(title, 16, Theme.text(), true);
        labels.addView(titleView);
        TextView def = text("Default", 11, Theme.muted(), true);
        def.setVisibility(map == QuickPanel.MAP_BOTH
                ? View.VISIBLE : View.INVISIBLE);
        labels.addView(def);
        card.addView(labels, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Icons.IconView check = new Icons.IconView(this, Icons.CHECK,
                Theme.onAccent());
        check.setVisibility(View.INVISIBLE);
        card.addView(check, new LinearLayout.LayoutParams(dp(24), dp(24)));
        triggerMapCards[index] = card;
        triggerMapTitles[index] = titleView;
        triggerMapDefaults[index] = def;
        triggerMapChecks[index] = check;
        return card;
    }

    /** L3+R3 / Floating row: title left, On/Off + switch right. */
    private LinearLayout switchRow(String title, boolean on,
                                   Runnable onTap, TextView[] stateOut,
                                   FrameLayout[] trackOut, View[] knobOut) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(18), dp(6), dp(16), dp(6));
        row.setBackground(glass(22, Color.argb(48, 255, 255, 255), 1f,
                Color.argb(34, 255, 255, 255),
                Color.argb(18, 255, 255, 255)));
        makeFocusable(row, 22f);
        row.setContentDescription(title);
        row.setOnClickListener(v -> onTap.run());
        row.addView(text(title, 15, Theme.text(), true),
                new LinearLayout.LayoutParams(0,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView state = text(on ? "On" : "Off", 13,
                on ? Theme.accent() : Theme.muted(), true);
        row.addView(state);
        FrameLayout track = new FrameLayout(this);
        View knob = new View(this);
        knob.setBackground(glass(11, 0, 0, Color.WHITE, Color.WHITE));
        FrameLayout.LayoutParams knobLp = new FrameLayout.LayoutParams(
                dp(22), dp(22));
        knobLp.leftMargin = dp(3);
        knobLp.rightMargin = dp(3);
        knobLp.gravity = (on ? Gravity.END : Gravity.START)
                | Gravity.CENTER_VERTICAL;
        track.addView(knob, knobLp);
        LinearLayout.LayoutParams trackLp = new LinearLayout.LayoutParams(
                dp(54), dp(28));
        trackLp.leftMargin = dp(12);
        row.addView(track, trackLp);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(44));
        lp.topMargin = dp(6);
        row.setLayoutParams(lp);
        stateOut[0] = state;
        trackOut[0] = track;
        knobOut[0] = knob;
        return row;
    }

    private void toggleTriggerSticks() {
        boolean on = !QuickPanel.triggerSticks(this);
        QuickPanel.setTriggerSticks(this, on);
        afterTriggerChange(on
                ? "Both sticks trigger on: press L3 + R3 together."
                : "Both sticks trigger off. Single stick clicks always reach the game.");
    }

    private void toggleTriggerFloating() {
        boolean on = !QuickPanel.triggerFloating(this);
        if (on && !QuickPanel.hasOverlay(this)) {
            Toast.makeText(this, "First grant permission to show "
                    + "the floating button over games.", Toast.LENGTH_LONG).show();
            openOverlaySettings();
            return;
        }
        if (on && !QuickPanel.hasAccessibility(this)) {
            Toast.makeText(this, "Enable the accessibility service "
                    + "\u201CColdTune Quick Panel\u201D first.",
                    Toast.LENGTH_LONG).show();
            openAccessibilitySettings();
            return;
        }
        if (on && !QuickPanel.isEnabled(this)) QuickPanel.setEnabled(this, true);
        QuickPanel.setTriggerFloating(this, on);
        afterTriggerChange(on
                ? "Floating button on. Tap it for the panel, drag to move, long-press to turn it off."
                : "Floating button off.");
    }

    private void toggleQuickPanel() {
        if (QuickPanel.isEnabled(this) && QuickPanel.ready(this)) {
            QuickPanel.setEnabled(this, false);
            QuickPanelService.closeIfOpen();
            QuickPanelService.refreshFloating();
            try { ColdTuneService.refresh(this); } catch (Exception ignored) { }
            refreshQuickPanelRows();
            Toast.makeText(this, "Quick panel off. Panel buttons are back "
                    + "to their normal behavior.", Toast.LENGTH_LONG).show();
            return;
        }
        if (!QuickPanel.hasOverlay(this)) {
            Toast.makeText(this, "First grant permission to show "
                    + "the panel over games.", Toast.LENGTH_LONG).show();
            openOverlaySettings();
            return;
        }
        if (!QuickPanel.hasAccessibility(this)) {
            Toast.makeText(this, "Enable the accessibility service "
                    + "\u201CColdTune Quick Panel\u201D to hear panel buttons.",
                    Toast.LENGTH_LONG).show();
            openAccessibilitySettings();
            return;
        }
        QuickPanel.setEnabled(this, true);
        try { ColdTuneService.refresh(this); } catch (Exception ignored) { }
        RevivalWatchdog.ensure(this, true, null);
        QuickPanelService.refreshFloating();
        refreshQuickPanelRows();
        Toast.makeText(this, "Quick panel ready: " + QuickPanel.triggerSummary(this)
                + " opens and closes it, including inside games.",
                Toast.LENGTH_LONG).show();
    }

    private boolean ramBusy;

    /** Settings access to the same safe RAM Clear as the panel. */
    private void clearRamFromSettings() {
        if (ramBusy) return;
        ramBusy = true;
        final long beforeKb = RamClear.availKb();
        Toast.makeText(this, "Clearing RAM…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            // ColdTune itself is in front here; every other live
            // user app (including a game just left) gets closed.
            RamClear.Result res = RamClear.clearBackground(this,
                    getPackageName());
            handler.postDelayed(() -> {
                ramBusy = false;
                Toast.makeText(this,
                        RamClear.resultLine(beforeKb, RamClear.availKb(),
                                res),
                        Toast.LENGTH_LONG).show();
            }, 800);
        }).start();
    }

    private void openOverlaySettings() {
        try {
            Intent i = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:" + getPackageName()));
            startActivity(i);
        } catch (Exception e) {
            Toast.makeText(this, "Android Settings > Apps > ColdTune > "
                    + "Display over other apps.", Toast.LENGTH_LONG).show();
        }
    }

    private void openAccessibilitySettings() {
        try {
            startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
            Toast.makeText(this, "Find \u201CColdTune Quick Panel\u201D and turn it on.",
                    Toast.LENGTH_LONG).show();
        } catch (Exception e) {
            Toast.makeText(this, "Android Settings > Accessibility > "
                    + "ColdTune Quick Panel.", Toast.LENGTH_LONG).show();
        }
    }

    /** Ask Android to add the QS tile (API 33+); manual steps on older. */
    private void requestAddTile() {
        if (Build.VERSION.SDK_INT < 33) {
            Toast.makeText(this, "Pull down Quick Settings, tap Edit and add "
                    + "the ColdTune tile.", Toast.LENGTH_LONG).show();
            return;
        }
        try {
            StatusBarManager sbm = (StatusBarManager) getSystemService(
                    Context.STATUS_BAR_SERVICE);
            int iconId = getResources().getIdentifier(
                    "ic_status_gauge", "drawable", getPackageName());
            Icon icon = iconId != 0 ? Icon.createWithResource(this, iconId)
                    : Icon.createWithResource(this, android.R.drawable.ic_dialog_info);
            sbm.requestAddTileService(
                    new ComponentName(this, ColdTuneTileService.class),
                    "ColdTune", icon,
                    r -> handler.post(r),
                    result -> {
                        String msg;
                        if (result == StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED) {
                            msg = "ColdTune tile added to Quick Settings.";
                        } else if (result
                                == StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED) {
                            msg = "The ColdTune tile is already in Quick Settings.";
                        } else {
                            msg = "Not added. Pull down Quick Settings, tap Edit "
                                    + "and add ColdTune.";
                        }
                        Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
                    });
        } catch (Exception e) {
            Toast.makeText(this, "Pull down Quick Settings, tap Edit and add "
                    + "the ColdTune tile.", Toast.LENGTH_LONG).show();
        }
    }

    private void refreshAutoTexts() {
        if (autoSubView != null) autoSubView.setText("Target "
                + AutoFps.target(this) + " FPS · long-press changes target");
        if (autoTargetValue != null)
            autoTargetValue.setText(AutoFps.target(this) + " FPS");
        refreshSettingsSummaries();
        refreshActiveLine();
    }

    // ---------- organized Settings: groups + page stack ----------

    private static final String[] SETTINGS_GROUP_NAMES = {
            "Quick Panel", "Performance", "Advanced", "Display", "App"};
    private static final String[] SETTINGS_GROUP_SUBS = {
            "Panel, triggers and permissions",
            "Auto target, boot and quick tile",
            "NPU, Memory Shield, Cache Guard",
            "FPS HUD, theme and animations",
            "Updates, setup, report and About"};
    private static final int[] SETTINGS_GROUP_ICONS = {
            Icons.PANEL, Icons.BOLT, Icons.CHIP, Icons.SUN, Icons.GEAR};

    private void openSettingsFromGear() {
        if (sheetOpen && activeSheet == settingsSheet) {
            closePanel();
            return;
        }
        showSettingsPage(-1, false);
        togglePanel(settingsSheet, gearBtn);
    }

    private View settingsPageDefaultFocus() {
        int idx = settingsGroup + 1;
        if (idx >= 0 && idx < settingsGroupFirstRow.length
                && settingsGroupFirstRow[idx] != null) {
            return settingsGroupFirstRow[idx];
        }
        return settingsCloseBtn;
    }

    private void showSettingsPage(int group, boolean animate) {
        showSettingsPage(group, animate, null);
    }

    /** Show one Settings page: -1 list, 0..4 groups, 5 permissions.
     *  Landing selection (explicit target, else remembered page item,
     *  else page default) is chosen BEFORE the page becomes visible.
     *  During the crossfade the ring is hidden, then snaps directly
     *  onto the landing item: it never visibly sits on the first/
     *  default item and never glides from there (code81 back flash:
     *  default was focused at animation start, remembered card only
     *  restored by a 320 ms postDelayed). */
    private void showSettingsPage(int group, boolean animate,
                                  View explicitTarget) {
        final int pageGen = ++settingsPageGen;
        if (settingsPages[0] == null) { settingsGroup = group; return; }
        final int from = settingsGroup;
        settingsGroup = group;
        if (settingsBreadcrumb != null) {
            settingsBreadcrumb.setText(group < 0
                    ? ""
                    : group == 5 ? "Settings  >  Quick Panel  >  Permissions"
                    : "Settings  >  " + SETTINGS_GROUP_NAMES[group]);
        }
        if (settingsCloseBtn != null) {
            settingsCloseBtn.setText(group < 0 ? "Close" : "Back");
        }
        if (settingsHint != null) {
            settingsHint.setText(group < 0 ? "B  Close      A  Open"
                    : "B  Back      A  Select");
        }
        refreshSettingsSummaries();
        final LinearLayout incoming = settingsPages[group + 1];
        final LinearLayout outgoing = (from != group && from + 1 >= 0
                && from + 1 < settingsPages.length) ? settingsPages[from + 1] : null;
        incoming.setDescendantFocusability(
                ViewGroup.FOCUS_AFTER_DESCENDANTS);
        if (!animate || reducedMotion || outgoing == null || outgoing == incoming) {
            for (LinearLayout page : settingsPages) {
                if (page == null) continue;
                boolean show = page == incoming;
                page.setVisibility(show ? View.VISIBLE : View.GONE);
                page.setDescendantFocusability(show
                        ? ViewGroup.FOCUS_AFTER_DESCENDANTS
                        : ViewGroup.FOCUS_BLOCK_DESCENDANTS);
                page.setAlpha(1f);
                page.setTranslationX(0f);
                page.setScaleX(1f); page.setScaleY(1f);
                for (int i = 0; i < page.getChildCount(); i++) {
                    page.getChildAt(i).setAlpha(1f);
                    page.getChildAt(i).setTranslationY(0f);
                }
            }
            settingsPageAnimating = false;
            View landing = explicitTarget != null ? explicitTarget
                    : settingsLandingFocus(group);
            if (landing != null) {
                // Selection first, ring snapped (reset = no glide).
                selectedSheetView = landing;
                rememberSettingsSelection(landing);
                if (sheetOpen && activeSheet == settingsSheet) {
                    if (sheetRing != null) sheetRing.reset();
                    focusSheetView(landing);
                }
            }
            recordInput("type=sheet-transition phase=settings-page"
                    + " gen=" + pageGen + " from=" + from + " to=" + group
                    + " animate=false landing=" + viewLabel(landing)
                    + " ringFirst=" + viewLabel(landing));
            return;
        }
        // Crossfade/slide: incoming prepared before it becomes visible,
        // outgoing hidden only at the end, input trapped meanwhile.
        settingsPageAnimating = true;
        settingsPageAnimStartMs = android.os.SystemClock.uptimeMillis();
        final float dir = group > from ? 1f : -1f;
        final View landing = explicitTarget != null ? explicitTarget
                : settingsLandingFocus(group);
        // Selection = landing BEFORE incoming is visible; ring hidden
        // for the whole crossfade so no default/first frame can draw.
        if (landing != null) {
            selectedSheetView = landing;
            rememberSettingsSelection(landing);
        }
        if (sheetRing != null) sheetRing.reset();
        recordInput("type=sheet-transition phase=settings-page-start"
                + " gen=" + pageGen + " from=" + from + " to=" + group
                + " animate=true landing=" + viewLabel(landing)
                + " ring=hidden alpha=0 visibility=gone"
                + " ringFirst=" + viewLabel(landing));
        incoming.setAlpha(0f);
        incoming.setTranslationX(dpf(22) * dir);
        // Group-card morph: incoming page grows from the card side,
        // rows stagger in; ring stays hidden until landing (above).
        incoming.setPivotX(dir > 0 ? 0f : incoming.getWidth());
        incoming.setPivotY(0f);
        incoming.setScaleX(0.96f);
        incoming.setScaleY(0.97f);
        for (int i = 0; i < incoming.getChildCount(); i++) {
            View child = incoming.getChildAt(i);
            child.setAlpha(0f);
            child.setTranslationY(dpf(14));
        }
        incoming.setVisibility(View.VISIBLE);
        if (landing != null) landing.requestFocus(); // best-effort only
        ValueAnimator a = anim(300);
        a.setFloatValues(0f, 1f);
        a.addUpdateListener(x -> {
            float t = (float) x.getAnimatedValue();
            incoming.setAlpha(t);
            incoming.setTranslationX(dpf(22) * dir * (1f - t));
            incoming.setScaleX(0.96f + 0.04f * t);
            incoming.setScaleY(0.97f + 0.03f * t);
            for (int i = 0; i < incoming.getChildCount(); i++) {
                float local = Math.max(0f, Math.min(1f,
                        t * 1.6f - i * 0.08f));
                View child = incoming.getChildAt(i);
                child.setAlpha(local);
                child.setTranslationY(dpf(14) * (1f - local));
            }
            if (outgoing != null) {
                outgoing.setAlpha(1f - t);
                outgoing.setTranslationX(dpf(-14) * dir * t);
                outgoing.setScaleX(1f - 0.02f * t);
                outgoing.setScaleY(1f - 0.015f * t);
            }
        });
        a.addListener(new AnimatorListenerAdapter() {
            private boolean finished;
            @Override public void onAnimationEnd(Animator animation) {
                if (finished) return;
                finished = true;
                if (pageGen != settingsPageGen || !sheetOpen
                        || activeSheet != settingsSheet) return;
                if (outgoing != null && outgoing != incoming) {
                    outgoing.setVisibility(View.GONE);
                    outgoing.setDescendantFocusability(
                            ViewGroup.FOCUS_BLOCK_DESCENDANTS);
                    outgoing.setAlpha(1f);
                    outgoing.setTranslationX(0f);
                }
                incoming.setAlpha(1f);
                incoming.setTranslationX(0f);
                incoming.setScaleX(1f); incoming.setScaleY(1f);
                for (int i = 0; i < incoming.getChildCount(); i++) {
                    incoming.getChildAt(i).setAlpha(1f);
                    incoming.getChildAt(i).setTranslationY(0f);
                }
                if (outgoing != null) {
                    outgoing.setScaleX(1f); outgoing.setScaleY(1f);
                }
                settingsPageAnimating = false;
                // First visible ring position = landing item, snapped
                // (ring was reset/hidden during the crossfade).
                if (landing != null) focusSheetView(landing);
                recordInput("type=sheet-transition"
                        + " phase=settings-page-end gen=" + pageGen
                        + " to=" + group
                        + " ringFirst=" + viewLabel(landing)
                        + " selected=" + viewLabel(selectedSheetView)
                        + " ring=" + (sheetRing != null
                                ? sheetRing.describe() : "none"));
            }
            @Override public void onAnimationCancel(Animator animation) {
                onAnimationEnd(animation);
            }
        });
        a.start();
    }

    private void openSettingsGroup(int group) {
        if (settingsPageAnimating) return;
        showSettingsPage(group, true);
    }

    private void settingsBack() {
        if (settingsPageAnimating) return;
        if (settingsGroup == 5) {
            // Land directly on the Permissions strip he came from.
            recordInput("type=settings-back from=5 target="
                    + viewLabel(permissionStrip));
            showSettingsPage(0, true, permissionStrip);
        } else if (settingsGroup >= 0) {
            int back = settingsGroup;
            // Land directly on that group card, never first/default.
            recordInput("type=settings-back from=" + back + " target="
                    + viewLabel(settingsGroupCards[back]));
            showSettingsPage(-1, true, settingsGroupCards[back]);
        } else {
            closePanel();
        }
    }

    /** Open a child sheet from a group; B/Close returns to that group. */
    private void openChildSheet(LinearLayout sheet, int group) {
        settingsReturnGroup = group;
        togglePanel(sheet, gearBtn);
    }

    private void returnToSettingsGroup() {
        int group = settingsReturnGroup;
        settingsReturnGroup = -1;
        if (group < 0) {
            closePanel();
            return;
        }
        showSettingsPage(group, false);
        togglePanel(settingsSheet, gearBtn);
    }

    private void refreshPermissionStrip() {
        if (permissionStrip == null) return;
        boolean overlay = QuickPanel.hasOverlay(this);
        boolean access = QuickPanel.hasAccessibility(this);
        boolean ready = overlay && access;
        if (permissionStripText != null) {
            permissionStripText.setText(ready
                    ? "Permissions ready: over games + accessibility"
                    : !overlay && !access
                            ? "Permissions missing: over games + accessibility"
                            : !overlay ? "Permission missing: over games"
                            : "Permission missing: accessibility");
            permissionStripText.setTextColor(ready
                    ? Theme.text() : Theme.amber());
        }
        if (permissionStripIcon != null) {
            permissionStripIcon.setIcon(ready ? Icons.CHECK : Icons.SHIELD,
                    ready ? Theme.accent() : Theme.amber());
        }
        permissionStrip.setBackground(glass(18,
                ready ? Theme.withAlpha(Theme.accent(), 150)
                        : Theme.withAlpha(Theme.amber(), 170),
                1.2f,
                ready ? Theme.withAlpha(Theme.accent(), 42)
                        : Theme.withAlpha(Theme.amber(), 40),
                ready ? Theme.withAlpha(Theme.accent2(), 30)
                        : Theme.withAlpha(Theme.amber(), 24)));
    }

    /** Live one-line summary on each group card. */
    private void refreshSettingsSummaries() {
        if (settingsGroupSummaries[0] == null) return;
        boolean panelReady = QuickPanel.ready(this);
        settingsGroupSummaries[0].setText(!panelReady ? "Permission missing"
                : QuickPanel.isEnabled(this) ? "Ready" : "Off");
        settingsGroupSummaries[0].setTextColor(panelReady
                ? Theme.accent() : Theme.amber());
        settingsGroupSummaries[1].setText("Auto " + AutoFps.target(this));
        settingsGroupSummaries[2].setText(NpuEnable.status().on
                ? "NPU ON" : MemoryShield.isEnabled(this)
                ? "Shield ON" : "NPU OFF");
        settingsGroupSummaries[3].setText(Theme.NAMES[Theme.index()]
                + (Theme.matchLed() ? " · LED" : ""));
        String v = Updater.installedVersionName(this);
        int dash = v.indexOf('-');
        settingsGroupSummaries[4].setText("v" + (dash > 0 ? v.substring(0, dash) : v));
        if (themeRowValue != null) {
            themeRowValue.setText(Theme.NAMES[Theme.index()]
                    + (Theme.matchLed() ? " · LED" : ""));
        }
        if (matchLedToggleValue != null) {
            TextView t = togglePill(Theme.matchLed());
            matchLedToggleValue.setText(t.getText());
            matchLedToggleValue.setTextColor(t.getCurrentTextColor());
            matchLedToggleValue.setBackground(t.getBackground());
        }
    }

    private LinearLayout settingsGroupCard(int group) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setPadding(dp(18), dp(8), dp(16), dp(8));
        card.setBackground(glass(20, Theme.withAlpha(Theme.cardLine(), 130), 1f,
                Color.argb(40, 255, 255, 255), Color.argb(18, 255, 255, 255)));
        card.setContentDescription(SETTINGS_GROUP_NAMES[group] + " settings");
        makeFocusable(card, 20f);
        card.setOnClickListener(v -> openSettingsGroup(group));
        card.addView(new Icons.IconView(this, SETTINGS_GROUP_ICONS[group],
                Theme.accent()), new LinearLayout.LayoutParams(dp(26), dp(26)));
        LinearLayout labels = new LinearLayout(this);
        labels.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams labelsLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        labelsLp.leftMargin = dp(16);
        labels.addView(text(SETTINGS_GROUP_NAMES[group], 19, Theme.text(), true));
        labels.addView(text(SETTINGS_GROUP_SUBS[group], 13, Theme.muted(), false));
        card.addView(labels, labelsLp);
        TextView summary = text("", 15, Theme.accent(), true);
        settingsGroupSummaries[group] = summary;
        card.addView(summary);
        Icons.IconView chevron = chevronIcon();
        LinearLayout.LayoutParams chevLp = new LinearLayout.LayoutParams(dp(26), dp(26));
        chevLp.leftMargin = dp(8);
        card.addView(chevron, chevLp);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(62));
        lp.topMargin = dp(group == 0 ? 0 : 8);
        card.setLayoutParams(lp);
        settingsGroupCards[group] = card;
        return card;
    }

    private LinearLayout settingsGroupPage(String title, String subtitle) {
        // Code124: subpage headers are title only. Descriptions
        // live only on the main Settings group cards.
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        TextView head = text(title, 21, Theme.text(), true);
        LinearLayout.LayoutParams headLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        headLp.bottomMargin = dp(6);
        page.addView(head, headLp);
        return page;
    }

    private void buildSettingsSheet() {
        settingsSheet = new LinearLayout(this);
        settingsSheet.setOrientation(LinearLayout.VERTICAL);
        settingsSheet.setPadding(dp(22), dp(16), dp(22), dp(14));
        settingsSheet.setBackground(panelGlass(26));
        settingsSheet.setElevation(dpf(18));

        LinearLayout settingsTitle = new LinearLayout(this);
        settingsTitle.setOrientation(LinearLayout.HORIZONTAL);
        settingsTitle.setGravity(Gravity.CENTER_VERTICAL);
        settingsTitle.addView(new Icons.IconView(this, Icons.GEAR, Theme.accent()),
                new LinearLayout.LayoutParams(dp(24), dp(24)));
        settingsTitle.addView(text("  Settings", 18, Theme.text(), true));
        settingsBreadcrumb = text("",
                13, Theme.muted(), false);
        settingsBreadcrumb.setGravity(Gravity.END);
        settingsTitle.addView(settingsBreadcrumb, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        settingsSheet.addView(settingsTitle);

        // Page stack: group list + 5 groups + permissions. Fixed height
        // so the sheet never jumps and Close/Back stays pinned below.
        // Budget on the 516dp canvas: top 14 + padding 30 + title 24
        // + pages 356 + footer 48 = 472dp, inside the screen.
        FrameLayout pages = new FrameLayout(this);
        LinearLayout.LayoutParams pagesLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(356));
        pagesLp.topMargin = dp(10);
        settingsSheet.addView(pages, pagesLp);

        // ---- main: 5 group cards ----
        LinearLayout mainPage = new LinearLayout(this);
        mainPage.setOrientation(LinearLayout.VERTICAL);
        for (int g = 0; g < 5; g++) mainPage.addView(settingsGroupCard(g));
        settingsPages[0] = mainPage;
        settingsGroupFirstRow[0] = settingsGroupCards[0];
        pages.addView(mainPage, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));

        // ---- 1 Quick Panel ----
        // Code132 mapping page, mockup exact in content/order:
        // header (master toggle kept on the title row so the
        // panel can still be turned off), Open panel with, the
        // 2x2 mapping grid, free-button note, L3+R3 and Floating
        // switch rows, permission strip. Height budget inside
        // the fixed 356dp page: 48 header + 22 label + 108 grid
        // + 24 note + 100 switches + 48 strip = 350dp.
        LinearLayout quickPage = new LinearLayout(this);
        quickPage.setOrientation(LinearLayout.VERTICAL);
        TextView[] pillBox = new TextView[1];
        LinearLayout quickHeader = new LinearLayout(this);
        quickHeader.setOrientation(LinearLayout.HORIZONTAL);
        quickHeader.setGravity(Gravity.CENTER_VERTICAL);
        makeFocusable(quickHeader, 18f);
        quickHeader.setContentDescription("Quick Panel");
        quickHeader.setOnClickListener(v -> toggleQuickPanel());
        LinearLayout quickLabels = new LinearLayout(this);
        quickLabels.setOrientation(LinearLayout.VERTICAL);
        quickLabels.addView(text("Quick Panel", 21, Theme.text(), true));
        quickRowSubtitle = text(QuickPanel.statusText(this), 12,
                Theme.muted(), false);
        quickLabels.addView(quickRowSubtitle);
        quickHeader.addView(quickLabels, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        quickHeader.addView(toggleValue(Icons.PANEL,
                QuickPanel.isEnabled(this) && QuickPanel.ready(this),
                pillBox));
        quickToggleValue = pillBox[0];
        quickHeader.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48)));
        quickPage.addView(quickHeader);
        settingsGroupFirstRow[1] = quickHeader;

        TextView openWith = text("Open panel with", 14,
                Theme.muted(), false);
        LinearLayout.LayoutParams openWithLp =
                new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT);
        openWithLp.topMargin = dp(4);
        openWithLp.bottomMargin = dp(2);
        quickPage.addView(openWith, openWithLp);

        String[] mapTitles = {"M1 only", "M2 only", "M1 + M2", "Off"};
        String[][] mapChips = {{"M1"}, {"M2"}, {"M1", "M2"}, {"-"}};
        for (int r = 0; r < 2; r++) {
            LinearLayout gridRow = new LinearLayout(this);
            gridRow.setOrientation(LinearLayout.HORIZONTAL);
            for (int c = 0; c < 2; c++) {
                int i = r * 2 + c;
                LinearLayout card = triggerMapCard(i, mapTitles[i],
                        mapChips[i]);
                LinearLayout.LayoutParams cardLp =
                        new LinearLayout.LayoutParams(0, dp(50), 1f);
                if (c == 0) cardLp.rightMargin = dp(8);
                gridRow.addView(card, cardLp);
            }
            LinearLayout.LayoutParams gridLp =
                    new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, dp(50));
            gridLp.topMargin = dp(r == 0 ? 2 : 8);
            quickPage.addView(gridRow, gridLp);
        }
        refreshTriggerMapCards();

        TextView freeNote = text(
                "The other button stays free for your game.", 13,
                Theme.accent(), false);
        freeNote.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams noteLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        noteLp.topMargin = dp(8);
        noteLp.bottomMargin = dp(2);
        quickPage.addView(freeNote, noteLp);

        TextView[] stateBox = new TextView[1];
        FrameLayout[] trackBox = new FrameLayout[1];
        View[] knobBox = new View[1];
        quickPage.addView(switchRow("L3 + R3",
                QuickPanel.triggerSticks(this),
                this::toggleTriggerSticks, stateBox, trackBox, knobBox));
        sticksToggleValue = stateBox[0];
        sticksSwitchTrack = trackBox[0];
        sticksSwitchKnob = knobBox[0];
        quickPage.addView(switchRow("Floating button",
                QuickPanel.triggerFloating(this),
                this::toggleTriggerFloating, stateBox, trackBox, knobBox));
        floatingToggleValue = stateBox[0];
        floatingSwitchTrack = trackBox[0];
        floatingSwitchKnob = knobBox[0];
        refreshSwitch(sticksToggleValue, sticksSwitchTrack,
                sticksSwitchKnob, QuickPanel.triggerSticks(this));
        refreshSwitch(floatingToggleValue, floatingSwitchTrack,
                floatingSwitchKnob, QuickPanel.triggerFloating(this));

        permissionStrip = new LinearLayout(this);
        permissionStrip.setOrientation(LinearLayout.HORIZONTAL);
        permissionStrip.setGravity(Gravity.CENTER_VERTICAL);
        permissionStrip.setPadding(dp(16), dp(6), dp(14), dp(6));
        permissionStrip.setContentDescription("Panel permissions");
        makeFocusable(permissionStrip, 18f);
        permissionStrip.setOnClickListener(v -> openSettingsGroup(5));
        permissionStripIcon = new Icons.IconView(this, Icons.CHECK, Theme.accent());
        permissionStrip.addView(permissionStripIcon,
                new LinearLayout.LayoutParams(dp(24), dp(24)));
        permissionStripText = text("", 14, Theme.text(), true);
        LinearLayout.LayoutParams stripTextLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        stripTextLp.leftMargin = dp(12);
        permissionStrip.addView(permissionStripText, stripTextLp);
        permissionStrip.addView(chevronIcon());
        LinearLayout.LayoutParams stripLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(42));
        stripLp.topMargin = dp(6);
        permissionStrip.setLayoutParams(stripLp);
        quickPage.addView(permissionStrip);
        settingsPages[1] = quickPage;
        pages.addView(quickPage, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));

        // ---- permissions sub-page ----
        LinearLayout permPage = settingsGroupPage("Permissions",
                "ColdTune only needs these two for the panel.");
        overlayRowValue = new Icons.IconView(this, Icons.CHEVRON, Theme.muted());
        overlayRowValue.setLayoutParams(new LinearLayout.LayoutParams(dp(24), dp(24)));
        LinearLayout overlayRow = settingsRow("Permission: over games",
                "", overlayRowValue,
                this::openOverlaySettings);
        permPage.addView(overlayRow);
        settingsGroupFirstRow[6] = overlayRow;
        accessRowValue = new Icons.IconView(this, Icons.CHEVRON, Theme.muted());
        accessRowValue.setLayoutParams(new LinearLayout.LayoutParams(dp(24), dp(24)));
        permPage.addView(settingsRow("Permission: accessibility",
                "", accessRowValue,
                this::openAccessibilitySettings));
        settingsPages[6] = permPage;
        pages.addView(permPage, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));

        // ---- 2 Performance ----
        LinearLayout perfPage = settingsGroupPage("Performance",
                "How hard the Portal is allowed to work.");
        autoTargetValue = text(AutoFps.target(this) + " FPS", 13,
                Theme.accent(), true);
        LinearLayout autoRow = settingsRow("Auto FPS target",
                "",
                autoTargetValue, () -> {
                    int t = AutoFps.cycleTarget(this);
                    refreshAutoTexts();
                    Toast.makeText(this, "Auto target: " + t + " FPS",
                            Toast.LENGTH_SHORT).show();
                });
        perfPage.addView(autoRow);
        settingsGroupFirstRow[2] = autoRow;
        perfPage.addView(settingsRow("Reapply on boot",
                "",
                toggleValue(Icons.CLOCK, bootReapplyPref, pillBox), () -> {
                    bootReapplyPref = !bootReapplyPref;
                    ModeController.setBootReapply(this, bootReapplyPref);
                    if (bootReapplyPref && ModeController.isManualMode(activeMode)
                            && activeMode != TuneEngine.MODE_CUSTOM) {
                        ModeController.recordVerifiedMode(this, activeMode);
                    }
                    refreshTogglePills();
                    Toast.makeText(this, bootReapplyPref
                            ? "After restart, your last mode will come back on its own."
                            : "After restart, the console will stay on Stock.",
                            Toast.LENGTH_SHORT).show();
                }));
        bootToggleValue = pillBox[0];
        perfPage.addView(settingsRow("Add quick tile",
                "", chevronIcon(),
                this::requestAddTile));
        TextView safety = text("Safety: only lowers limits, never overclocking "
                + "or voltages. Do not use another tuner at the same time.",
                12, Theme.muted(), false);
        safety.setSingleLine(false);
        safety.setMaxLines(2);
        LinearLayout.LayoutParams safetyLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        safetyLp.topMargin = dp(12);
        safetyLp.leftMargin = dp(4);
        perfPage.addView(safety, safetyLp);
        settingsPages[2] = perfPage;
        pages.addView(perfPage, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));

        // ---- 3 Advanced (mockup: Settings > Advanced) ----
        // NPU card on top (credit inside card, always visible),
        // then Memory Shield / Cache Guard rows. No duplicate
        // Save log here; Settings > App keeps "Save log file".
        LinearLayout memoryPage = settingsGroupPage("Advanced",
                "NPU, Memory Shield and Cache Guard.");
        memoryPage.addView(buildNpuCard());
        settingsGroupFirstRow[3] = npuTurnOnBtn;
        shieldRow = settingsRowH("Memory Shield",
                MemoryShield.subtitle(this),
                toggleValue(Icons.SHIELD, MemoryShield.isEnabled(this),
                        pillBox), this::toggleMemoryShield, 50, 4, 6);
        shieldToggleValue = pillBox[0];
        shieldRowSubtitle = (TextView) ((LinearLayout) shieldRow.getChildAt(0))
                .getChildAt(1);
        memoryPage.addView(shieldRow);
        LinearLayout guardRow = settingsRowH("Cache Guard",
                CacheGuard.subtitle(),
                toggleValue(Icons.MEMORY, CacheGuard.isEnabled(this),
                        pillBox),
                this::toggleCacheGuard, 50, 4, 6);
        guardToggleValue = pillBox[0];
        guardRowSubtitle = (TextView) ((LinearLayout) guardRow.getChildAt(0))
                .getChildAt(1);
        memoryPage.addView(guardRow);
        // No Save log row here: Settings > App already has
        // "Save log file" (code123 duplicate removal). Nav chain
        // is NPU button -> Memory Shield -> Cache Guard -> Back,
        // no blank stop where the row was.
        npuCredit2View = text("ColdTune stays MIT \u00b7 Portal 3 NPU experimental",
                11, Theme.muted(), false);
        npuCredit2View.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams credit2Lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        credit2Lp.topMargin = dp(8);
        memoryPage.addView(npuCredit2View, credit2Lp);
        settingsPages[3] = memoryPage;
        pages.addView(memoryPage, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));

        // ---- 4 Display ----
        // Six rows (code113 removed Animate HUD bars with the
        // bars): 44dp rows; 47 header + 6x50 = 347 of 356dp.
        LinearLayout displayPage = settingsGroupPage("Display",
                "What you see on screen.");
        LinearLayout hudRow = settingsRowH("FPS HUD",
                "",
                toggleValue(Icons.HUD, FpsMeter.hudEnabled(this), pillBox),
                this::toggleFpsHud, 46);
        fpsHudToggleValue = pillBox[0];
        displayPage.addView(hudRow);
        settingsGroupFirstRow[4] = hudRow;
        displayPage.addView(settingsRowH("Reset HUD position",
                "", chevronIcon(), () -> {
                    FpsHudService.resetPosition(this);
                    Toast.makeText(this, "HUD position reset.",
                            Toast.LENGTH_SHORT).show();
                }, 46));
        themeRowValue = text(Theme.NAMES[Theme.index()]
                + (Theme.matchLed() ? " \u00b7 LED" : ""), 13, Theme.accent(), true);
        displayPage.addView(settingsRowH("Theme",
                "", themeRowValue,
                () -> openChildSheet(themeSheet, 3), 46));
        displayPage.addView(settingsRowH("Match LED color",
                "",
                toggleValue(Icons.LED, Theme.matchLed(), pillBox),
                this::toggleMatchLed, 46));
        matchLedToggleValue = pillBox[0];
        displayPage.addView(settingsRowH("Animations",
                "",
                toggleValue(Icons.BOLT, animationsPref, pillBox), () -> {
                    animationsPref = !animationsPref;
                    getSharedPreferences("coldtune_ui", MODE_PRIVATE).edit()
                            .putBoolean("animations", animationsPref).apply();
                    boolean systemOff = false;
                    try {
                        systemOff = Settings.Global.getFloat(getContentResolver(),
                                Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f;
                    } catch (Exception ignored) { }
                    reducedMotion = systemOff || !animationsPref;
                    refreshTogglePills();
                }, 46));
        animToggleValue = pillBox[0];
        displayPage.addView(settingsRowH("Show power use",
                "",
                toggleValue(Icons.GAUGE, showWattsPref, pillBox), () -> {
                    showWattsPref = !showWattsPref;
                    getSharedPreferences("coldtune_ui", MODE_PRIVATE).edit()
                            .putBoolean("showWatts", showWattsPref).apply();
                    if (wattsText != null) wattsText.setVisibility(showWattsPref ? View.VISIBLE : View.GONE);
                    refreshTogglePills();
                }, 46));
        wattsToggleValue = pillBox[0];
        settingsPages[4] = displayPage;
        pages.addView(displayPage, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));

        // ---- 5 App ----
        LinearLayout appPage = settingsGroupPage("App",
                "Updates, setup and information.");
        Icons.IconView updateIcon = new Icons.IconView(this, Icons.DOWNLOAD,
                Theme.accent());
        updateIcon.setLayoutParams(new LinearLayout.LayoutParams(dp(24), dp(24)));
        // One Updates option (code123): Check / Auto check /
        // Channel live inside the Updates sheet, titles only.
        LinearLayout updateRow = settingsRowH("Updates",
                updateRowSubtitleText(), updateIcon,
                () -> openChildSheet(updateSheet, 4), 54, 5, 6);
        updateRowSubtitle = (TextView) ((LinearLayout) updateRow.getChildAt(0))
                .getChildAt(1);
        appPage.addView(updateRow);
        settingsGroupFirstRow[5] = updateRow;
        appPage.addView(settingsRowH("Run setup again",
                "", chevronIcon(), () -> {
                    sheetTransitionGen++;
                    settingsPageGen++;
                    sheetOpen = false;
                    sheetAnimating = false;
                    sheetSwitchPending = false;
                    settingsPageAnimating = false;
                    settingsReturnGroup = -1;
                    activeSheet = null;
                    settingsSheet.setVisibility(View.INVISIBLE);
                    themeSheet.setVisibility(View.INVISIBLE);
                    aboutSheet.setVisibility(View.INVISIBLE);
                    updateSheet.setVisibility(View.INVISIBLE);
                    shieldSheet.setVisibility(View.INVISIBLE);
                    npuSheet.setVisibility(View.INVISIBLE);
                    settingsScrim.setVisibility(View.GONE);
                    gearBtn.setRotation(0f);
                    if (sheetRing != null) sheetRing.reset();
                    if (focusRing != null) focusRing.reset();
                    showSettingsPage(-1, false);
                    showSetup(true);
                }, 54, 5, 6));
        Icons.IconView ramIcon = new Icons.IconView(this, Icons.BROOM,
                Theme.accent());
        ramIcon.setLayoutParams(new LinearLayout.LayoutParams(dp(24), dp(24)));
        appPage.addView(settingsRowH("Clear RAM",
                "",
                ramIcon, this::clearRamFromSettings, 54, 5, 6));
        appPage.addView(settingsRowH("Save log file",
                "", chevronIcon(),
                this::copyReport, 54, 5, 6));
        appPage.addView(settingsRowH("About ColdTune",
                "Version " + Updater.installedVersionName(this) + " (code " + Updater.installedVersionCode(this) + ")\nCreated by Kenny-PR",
                chevronIcon(), () -> openChildSheet(aboutSheet, 4), 68, 5, 6));
        settingsPages[5] = appPage;
        pages.addView(appPage, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));

        // Footer: hints left, Close/Back pinned right.
        LinearLayout footer = new LinearLayout(this);
        footer.setOrientation(LinearLayout.HORIZONTAL);
        footer.setGravity(Gravity.CENTER_VERTICAL);
        settingsHint = text("B  Close      A  Open", 12, Theme.muted(), true);
        footer.addView(settingsHint, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        settingsCloseBtn = new Button(this);
        settingsCloseBtn.setText("Close");
        stylePillButton(settingsCloseBtn, 13);
        settingsCloseBtn.setTextColor(Theme.accent());
        settingsCloseBtn.setBackground(new ColorDrawable(Color.TRANSPARENT));
        makeFocusable(settingsCloseBtn, 23f);
        settingsCloseBtn.setOnClickListener(v -> {
            if (settingsGroup >= 0) settingsBack();
            else closePanel();
        });
        footer.addView(settingsCloseBtn, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(42)));
        LinearLayout.LayoutParams footerLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(42));
        footerLp.topMargin = dp(6);
        settingsSheet.addView(footer, footerLp);

        showSettingsPage(-1, false);
        refreshPermissionStrip();
        refreshSettingsSummaries();
    }

    // ---------- built-in updater ----------

    private String updateRowSubtitleText() {
        String status = Updater.lastStatus(this);
        String base = "Installed " + Updater.installedVersionName(this)
                + " · " + Updater.channelName(this) + " channel";
        return status.isEmpty() ? base : base + " · " + status;
    }

    private void refreshUpdateRows() {
        if (updateRowSubtitle != null) {
            updateRowSubtitle.setText(updateRowSubtitleText());
        }
        if (autoCheckToggleValue != null) {
            setTogglePill(autoCheckToggleValue, Updater.autoCheck(this));
        }
        if (channelValue != null) {
            channelValue.setText(Updater.channelName(this));
        }
        refreshSettingsSummaries();
    }

    /** Daily silent check; only speaks up when an update exists. */
    private void maybeAutoCheckUpdates() {
        if (!Updater.autoCheckDue(this) || updateBusy) return;
        Updater.check(this, false, (release, latestTag, error) ->
                handler.post(() -> {
                    refreshUpdateRows();
                    if (release != null) {
                        pendingRelease = release;
                        String seen = getSharedPreferences(Updater.PREFS,
                                MODE_PRIVATE).getString("notifiedTag", "");
                        if (!release.tag.equals(seen)) {
                            getSharedPreferences(Updater.PREFS, MODE_PRIVATE)
                                    .edit().putString("notifiedTag", release.tag)
                                    .apply();
                            Toast.makeText(this, "ColdTune update available: "
                                            + release.tag
                                            + " — Settings, Check for updates.",
                                    Toast.LENGTH_LONG).show();
                        }
                    }
                }));
    }

    private void buildUpdateSheet() {
        updateSheet = new LinearLayout(this);
        updateSheet.setOrientation(LinearLayout.VERTICAL);
        updateSheet.setPadding(dp(22), dp(16), dp(22), dp(16));
        updateSheet.setBackground(panelGlass(26));
        updateSheet.setElevation(dpf(18));

        LinearLayout title = new LinearLayout(this);
        title.setOrientation(LinearLayout.HORIZONTAL);
        title.setGravity(Gravity.CENTER_VERTICAL);
        title.addView(new Icons.IconView(this, Icons.DOWNLOAD, Theme.accent()),
                new LinearLayout.LayoutParams(dp(24), dp(24)));
        title.addView(text("  Updates", 17, Theme.text(), true));
        updateSheet.addView(title);

        updateStatusText = multiText("", 14, Theme.text(), false, 3);
        LinearLayout.LayoutParams statusLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        statusLp.topMargin = dp(10);
        updateSheet.addView(updateStatusText, statusLp);

        // Other two update controls, titles only; Check now is
        // footer action. Nav Auto -> Channel -> Check -> Close.
        TextView[] pillBox = new TextView[1];
        updateSheet.addView(settingsRowH("Auto check for updates", "",
                toggleValue(Icons.DOWNLOAD, Updater.autoCheck(this),
                        pillBox), () -> {
                    boolean on = !Updater.autoCheck(this);
                    Updater.setAutoCheck(this, on);
                    refreshUpdateRows();
                    Toast.makeText(this, on
                            ? "ColdTune will check for updates once a day."
                            : "Automatic update checks off.",
                            Toast.LENGTH_SHORT).show();
                }, 54, 6, 8));
        autoCheckToggleValue = pillBox[0];
        channelValue = text(Updater.channelName(this), 13, Theme.accent(), true);
        updateSheet.addView(settingsRowH("Update channel", "",
                channelValue, () -> {
                    boolean beta = !Updater.betaChannel(this);
                    Updater.setBetaChannel(this, beta);
                    pendingRelease = null;
                    refreshUpdateRows();
                    refreshUpdateSheet();
                    Toast.makeText(this, "Update channel: "
                            + Updater.channelName(this), Toast.LENGTH_SHORT).show();
                }, 54, 6, 8));

        ScrollView notesScroll = new ScrollView(this);
        // ScrollView is focusable by default; it must never be a
        // ring stop (floating blank, same bug as panel code90).
        notesScroll.setFocusable(false);
        notesScroll.setVerticalScrollBarEnabled(false);
        notesScroll.setHorizontalScrollBarEnabled(false);
        notesScroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        updateNotesText = multiText("", 12.5f, Theme.muted(), false, 60);
        updateNotesText.setSingleLine(false);
        notesScroll.addView(updateNotesText, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams notesLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(118));
        notesLp.topMargin = dp(8);
        updateSheet.addView(notesScroll, notesLp);

        updateProgress = new ProgressBar(this, null,
                android.R.attr.progressBarStyleHorizontal);
        updateProgress.setMax(100);
        updateProgress.setProgress(0);
        updateProgress.setVisibility(View.GONE);
        try {
            updateProgress.getProgressDrawable().setTint(Theme.accent());
        } catch (Exception ignored) { }
        LinearLayout.LayoutParams progLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(10));
        progLp.topMargin = dp(10);
        updateSheet.addView(updateProgress, progLp);

        LinearLayout footer = new LinearLayout(this);
        footer.setOrientation(LinearLayout.HORIZONTAL);
        footer.setGravity(Gravity.CENTER_VERTICAL);
        TextView privacy = text("Checks GitHub releases only. No tracking.",
                12, Theme.muted(), false);
        footer.addView(privacy, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        updateActionBtn = new Button(this);
        updateActionBtn.setText("Check now");
        stylePillButton(updateActionBtn, 13);
        updateActionBtn.setTextColor(Theme.onAccent());
        GradientDrawable actionBg = new GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{Theme.accent(), Theme.accent2()});
        actionBg.setCornerRadius(dpf(21));
        updateActionBtn.setBackground(actionBg);
        makeFocusable(updateActionBtn, 21f);
        updateActionBtn.setOnClickListener(v -> onUpdateAction());
        footer.addView(updateActionBtn,
                new LinearLayout.LayoutParams(dp(210), dp(42)));

        updateCloseBtn = new Button(this);
        updateCloseBtn.setText("Close");
        stylePillButton(updateCloseBtn, 13);
        updateCloseBtn.setTextColor(Theme.accent());
        updateCloseBtn.setBackground(new ColorDrawable(Color.TRANSPARENT));
        makeFocusable(updateCloseBtn, 21f);
        updateCloseBtn.setOnClickListener(v -> returnToSettingsGroup());
        LinearLayout.LayoutParams closeLp = new LinearLayout.LayoutParams(
                dp(110), dp(42));
        closeLp.leftMargin = dp(10);
        footer.addView(updateCloseBtn, closeLp);

        LinearLayout.LayoutParams footerLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        footerLp.topMargin = dp(12);
        updateSheet.addView(footer, footerLp);
        refreshUpdateSheet();
    }

    private void refreshUpdateSheet() {
        if (updateStatusText == null) return;
        String installed = Updater.installedVersionName(this);
        if (pendingRelease != null) {
            updateStatusText.setText("Update available: " + pendingRelease.tag
                    + (pendingRelease.prerelease ? " (pre-release)" : "")
                    + "\nInstalled: " + installed + " · Channel: "
                    + Updater.channelName(this)
                    + (pendingRelease.apkSize > 0
                            ? " · " + String.format(Locale.US, "%.1f MB",
                                    pendingRelease.apkSize / 1048576.0)
                            : ""));
            String notes = pendingRelease.notes == null
                    ? "" : pendingRelease.notes.trim();
            updateNotesText.setText(notes.isEmpty()
                    ? "No release notes." : notes);
            updateActionBtn.setText("Download and install");
        } else {
            String status = Updater.lastStatus(this);
            updateStatusText.setText("Installed: " + installed
                    + " · Channel: " + Updater.channelName(this)
                    + (status.isEmpty() ? "" : "\n" + status));
            updateNotesText.setText("ColdTune checks the Kenny-PR/ColdTune "
                    + "releases on GitHub. Stable sees full releases; Beta "
                    + "also sees pre-releases. Downloads are verified "
                    + "(SHA-256 when published, package and signing "
                    + "certificate always) and Android asks you to confirm "
                    + "the install. Nothing installs silently.");
            updateActionBtn.setText("Check now");
        }
        updateActionBtn.setEnabled(!updateBusy);
        updateActionBtn.setAlpha(updateBusy ? 0.55f : 1f);
    }

    private void onUpdateAction() {
        if (updateBusy) return;
        if (pendingRelease == null) {
            updateBusy = true;
            updateStatusText.setText("Checking GitHub releases...");
            refreshUpdateSheetBusy("Checking...");
            Updater.check(this, true, (release, latestTag, error) ->
                    handler.post(() -> {
                        updateBusy = false;
                        pendingRelease = release;
                        refreshUpdateRows();
                        refreshUpdateSheet();
                        if (error != null) {
                            updateStatusText.setText(error);
                        } else if (release == null) {
                            updateStatusText.setText("You are up to date.\n"
                                    + "Installed: "
                                    + Updater.installedVersionName(this)
                                    + " · Latest " + Updater.channelName(this)
                                    + ": " + latestTag);
                        }
                    }));
            return;
        }
        // Download + verify + system-confirmed install.
        if (!Updater.canInstall(this)) {
            Toast.makeText(this, "Allow ColdTune to install updates, "
                    + "then tap Download again.", Toast.LENGTH_LONG).show();
            try {
                startActivity(Updater.unknownSourcesIntent(this));
            } catch (Exception e) {
                Toast.makeText(this, "Could not open install permission "
                        + "settings.", Toast.LENGTH_LONG).show();
            }
            return;
        }
        updateBusy = true;
        updateProgress.setVisibility(View.VISIBLE);
        updateProgress.setProgress(0);
        refreshUpdateSheetBusy("Downloading... 0%");
        final Updater.Release rel = pendingRelease;
        Updater.download(this, rel, new Updater.DownloadCallback() {
            @Override public void onProgress(int percent, long done, long total) {
                handler.post(() -> {
                    updateProgress.setProgress(percent);
                    updateActionBtn.setText("Downloading... " + percent + "%");
                });
            }

            @Override public void onDone(File apk, String error) {
                handler.post(() -> {
                    updateBusy = false;
                    updateProgress.setVisibility(View.GONE);
                    if (error != null || apk == null) {
                        refreshUpdateSheet();
                        updateStatusText.setText(error != null ? error
                                : "Download failed.");
                        return;
                    }
                    updateStatusText.setText("Verified. Android will ask "
                            + "you to confirm the install of " + rel.tag + ".");
                    refreshUpdateSheet();
                    try {
                        Updater.install(MainActivity.this, apk);
                    } catch (Exception e) {
                        updateStatusText.setText("Install could not start: "
                                + Updater.friendlyError(e));
                    }
                });
            }
        });
    }

    private void refreshUpdateSheetBusy(String label) {
        updateActionBtn.setEnabled(false);
        updateActionBtn.setAlpha(0.55f);
        updateActionBtn.setText(label);
    }

    // ---------- theme picker ----------

    private void applyThemeChoice(int idx) {
        applyThemeChoice(idx, themeCards[Theme.clampIndex(idx)]);
    }

    /**
     * Theme commit (code97): circular reveal spreads from the
     * card pressed, then recreate applies the palette. Preview
     * live-recolor unchanged; ring layer stays on top and the
     * selection never moves during the reveal.
     */
    private void applyThemeChoice(int idx, View source) {
        if (themeCommitting) return;
        themeCommitting = true;
        getSharedPreferences("coldtune_ui", MODE_PRIVATE).edit()
                .putInt("theme", Theme.clampIndex(idx))
                .putBoolean("reopenThemePicker", true)
                .putBoolean("ringControllerOn", controllerRingOn).apply();
        int[] pal = Theme.palette(idx);
        revealThenRecreate(source, pal[1], pal[4]);
    }

    private void toggleMatchLed() {
        toggleMatchLed(themeMatchCard);
    }

    private void toggleMatchLed(View source) {
        if (themeCommitting) return;
        themeCommitting = true;
        getSharedPreferences("coldtune_ui", MODE_PRIVATE).edit()
                .putBoolean("themeMatchLed", !Theme.matchLed())
                .putInt("reopenSettingsGroup", 3)
                .putBoolean("ringControllerOn", controllerRingOn).apply();
        revealThenRecreate(source, Theme.bgBottom(), Theme.accent());
    }

    private void revealThenRecreate(View source, int fill, int ring) {
        if (reducedMotion || root == null || source == null) {
            Theme.load(this);
            recreate();
            overridePendingTransition(android.R.anim.fade_in,
                    android.R.anim.fade_out);
            return;
        }
        int[] sLoc = new int[2];
        int[] rLoc = new int[2];
        source.getLocationOnScreen(sLoc);
        root.getLocationOnScreen(rLoc);
        float cx = sLoc[0] - rLoc[0] + source.getWidth() / 2f;
        float cy = sLoc[1] - rLoc[1] + source.getHeight() / 2f;
        float maxR = (float) Math.hypot(
                Math.max(cx, root.getWidth() - cx),
                Math.max(cy, root.getHeight() - cy));
        Icons.RevealView reveal = new Icons.RevealView(this);
        root.addView(reveal, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT));
        // Ring stays visible above the reveal, selection unmoved.
        if (focusRing != null) focusRing.bringToFront();
        if (sheetRing != null) sheetRing.bringToFront();
        if (setupRing != null) setupRing.bringToFront();
        ValueAnimator a = anim(520);
        a.setFloatValues(0f, 1f);
        a.addUpdateListener(x -> reveal.setReveal(cx, cy,
                maxR * (float) x.getAnimatedValue(),
                Theme.withAlpha(fill, 235), ring));
        a.addListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(Animator an) {
                Theme.load(MainActivity.this);
                recreate();
                overridePendingTransition(android.R.anim.fade_in,
                        android.R.anim.fade_out);
            }
        });
        a.start();
    }

    private View themeDot(int color) {
        View d = new View(this);
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.OVAL);
        g.setColor(color);
        d.setBackground(g);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(dp(13), dp(13));
        lp.leftMargin = dp(5);
        d.setLayoutParams(lp);
        return d;
    }


    /** Recolor the mini-panel preview as the ring moves; A commits. */
    private void updateThemePreviewFor(View target) {
        if (themePreview == null || target == null) return;
        int idx = -2;
        for (int i = 0; i < themeCards.length; i++)
            if (themeCards[i] == target) idx = i;
        if (target == themeMatchCard) idx = -1;
        if (idx == -2) return;
        int[] pal = Theme.palette(idx >= 0 ? idx : Theme.index());
        int accent = idx == -1 ? Theme.accent() : pal[4];
        int accent2 = idx == -1 ? Theme.accent2() : pal[5];
        themePreview.setBackground(glass(18,
                Theme.withAlpha(accent, 170), 1.2f, pal[2], pal[1]));
        if (themePreviewTitle != null) {
            themePreviewTitle.setText(idx == -1 ? "Match LED color"
                    : Theme.NAMES[idx]);
            themePreviewTitle.setTextColor(pal[6]);
        }
        if (themePreviewMeta != null) {
            themePreviewMeta.setText("42°C · 60 FPS · Balanced");
            themePreviewMeta.setTextColor(pal[7]);
        }
        if (themePreviewPill != null) {
            themePreviewPill.setBackground(glass(99,
                    Theme.withAlpha(accent, 220), 1f,
                    Theme.withAlpha(accent, 90),
                    Theme.withAlpha(accent2, 60)));
        }
        if (!reducedMotion) {
            themePreview.setScaleX(0.985f); themePreview.setScaleY(0.985f);
            themePreview.animate().scaleX(1f).scaleY(1f)
                    .setDuration(220).setInterpolator(EASE).start();
        }
    }

    private void buildThemeSheet() {
        themeSheet = new LinearLayout(this);
        themeSheet.setOrientation(LinearLayout.VERTICAL);
        themeSheet.setPadding(dp(18), dp(12), dp(18), dp(12));
        themeSheet.setBackground(panelGlass(26));
        themeSheet.setElevation(dpf(18));

        LinearLayout title = new LinearLayout(this);
        title.setOrientation(LinearLayout.HORIZONTAL);
        title.setGravity(Gravity.CENTER_VERTICAL);
        title.addView(new Icons.IconView(this, Icons.SUN, Theme.accent()),
                new LinearLayout.LayoutParams(dp(24), dp(24)));
        title.addView(text("  Theme", 17, Theme.text(), true));
        themeSheet.addView(title);
        // Live mini-panel preview: recolors as the ring moves.
        themePreview = new LinearLayout(this);
        themePreview.setOrientation(LinearLayout.VERTICAL);
        themePreview.setPadding(dp(14), dp(7), dp(14), dp(7));
        themePreviewTitle = text(Theme.NAMES[Theme.index()], 15,
                Theme.text(), true);
        themePreview.addView(themePreviewTitle);
        themePreviewMeta = text("42°C · 60 FPS · Balanced", 11,
                Theme.muted(), false);
        themePreview.addView(themePreviewMeta);
        themePreviewPill = new View(this);
        LinearLayout.LayoutParams pillLp = new LinearLayout.LayoutParams(
                dp(150), dp(8));
        pillLp.topMargin = dp(5);
        themePreview.addView(themePreviewPill, pillLp);
        LinearLayout.LayoutParams previewLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(56));
        previewLp.topMargin = dp(8);
        themeSheet.addView(themePreview, previewLp);
        updateThemePreviewFor(themeCards[Theme.index()] == null
                ? themePreview : themeCards[Theme.index()]);

        for (int i = 0; i < Theme.NAMES.length; i++) {
            final int idx = i;
            int[] pal = Theme.palette(i);
            boolean selected = i == Theme.index();
            LinearLayout card = new LinearLayout(this);
            card.setOrientation(LinearLayout.HORIZONTAL);
            card.setGravity(Gravity.CENTER_VERTICAL);
            card.setPadding(dp(10), dp(5), dp(10), dp(5));
            card.setBackground(glass(20,
                    selected ? pal[4] : Theme.withAlpha(Theme.cardLine(), 120),
                    selected ? 1.8f : 1f, pal[2], pal[1]));
            makeFocusable(card, 20f);
            card.setOnClickListener(v -> applyThemeChoice(idx, card));
            // Mini preview: theme gradient with its two accent dots.
            LinearLayout preview = new LinearLayout(this);
            preview.setOrientation(LinearLayout.HORIZONTAL);
            preview.setGravity(Gravity.CENTER);
            GradientDrawable pg = new GradientDrawable(
                    GradientDrawable.Orientation.TL_BR, new int[]{pal[0], pal[1]});
            pg.setCornerRadius(dpf(12));
            pg.setStroke(dp(1f), pal[3]);
            preview.setBackground(pg);
            preview.addView(themeDot(pal[4]));
            preview.addView(themeDot(pal[5]));
            card.addView(preview, new LinearLayout.LayoutParams(dp(64), dp(34)));
            LinearLayout labels = new LinearLayout(this);
            labels.setOrientation(LinearLayout.VERTICAL);
            LinearLayout.LayoutParams labelsLp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            labelsLp.leftMargin = dp(14);
            labels.addView(text(Theme.NAMES[i], 15, pal[6], true));
            card.addView(labels, labelsLp);
            if (selected) {
                card.addView(new Icons.IconView(this, Icons.CHECK, pal[4]),
                        new LinearLayout.LayoutParams(dp(26), dp(26)));
            }
            LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(44));
            cardLp.topMargin = dp(5);
            themeSheet.addView(card, cardLp);
            themeCards[i] = card;
        }

        // Match LED as a picker card too: preview follows ring, A toggles.
        themeMatchCard = new LinearLayout(this);
        themeMatchCard.setOrientation(LinearLayout.HORIZONTAL);
        themeMatchCard.setGravity(Gravity.CENTER_VERTICAL);
        themeMatchCard.setPadding(dp(10), dp(5), dp(10), dp(5));
        themeMatchCard.setBackground(glass(20,
                Theme.matchLed() ? Theme.accent()
                        : Theme.withAlpha(Theme.cardLine(), 120),
                Theme.matchLed() ? 1.8f : 1f,
                Theme.withAlpha(Theme.card(), 160),
                Theme.withAlpha(Theme.bgBottom(), 140)));
        makeFocusable(themeMatchCard, 20f);
        themeMatchCard.setOnClickListener(v -> toggleMatchLed(themeMatchCard));
        themeMatchCard.addView(new Icons.IconView(this, Icons.LED,
                Theme.accent()), new LinearLayout.LayoutParams(dp(34), dp(34)));
        LinearLayout matchLabels = new LinearLayout(this);
        matchLabels.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams matchLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        matchLp.leftMargin = dp(14);
        matchLabels.addView(text("Match LED color", 15, Theme.text(), true));
        matchLabels.addView(text(Theme.matchLed() ? "On"
                : "Off", 11, Theme.muted(), false));
        themeMatchCard.addView(matchLabels, matchLp);
        if (Theme.matchLed()) {
            themeMatchCard.addView(new Icons.IconView(this, Icons.CHECK,
                    Theme.accent()), new LinearLayout.LayoutParams(dp(26), dp(26)));
        }
        LinearLayout.LayoutParams matchCardLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(44));
        matchCardLp.topMargin = dp(5);
        themeSheet.addView(themeMatchCard, matchCardLp);
        updateThemePreviewFor(themeCards[Theme.index()]);

        // Spacer pins the footer to the bottom of the fixed-height
        // sheet, so Back can never fall below the visible screen.
        View themeSpacer = new View(this);
        themeSheet.addView(themeSpacer, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        LinearLayout themeFooter = new LinearLayout(this);
        themeFooter.setOrientation(LinearLayout.HORIZONTAL);
        themeFooter.setGravity(Gravity.CENTER_VERTICAL);
        themeFooter.addView(text("B  Back      A  Apply", 12, Theme.muted(), true),
                new LinearLayout.LayoutParams(0,
                        ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Button close = new Button(this);
        close.setText("Back");
        stylePillButton(close, 13);
        close.setTextColor(Theme.accent());
        close.setBackground(new ColorDrawable(Color.TRANSPARENT));
        makeFocusable(close, 23f);
        close.setOnClickListener(v -> returnToSettingsGroup());
        LinearLayout.LayoutParams closeLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(40));
        themeFooter.addView(close, closeLp);
        LinearLayout.LayoutParams themeFooterLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(40));
        themeFooterLp.topMargin = dp(4);
        themeSheet.addView(themeFooter, themeFooterLp);
    }

    // ---------- About (premium sheet, morphs from the gear) ----------
    // Code131 breathing room: 850dp sheet, larger type, 64dp feature
    // cards with 16-18dp gaps, no safety box (one centered Portal
    // line). Code125: footer Save log/Close
    // removed (cut on Portal); only top-right X is focusable,
    // B/outside tap close too, no blank nav stops.

    private void buildAboutSheet() {
        aboutSheet = new LinearLayout(this);
        aboutSheet.setOrientation(LinearLayout.VERTICAL);
        aboutSheet.setPadding(dp(32), dp(18), dp(32), dp(18));
        aboutSheet.setBackground(panelGlass(26));
        aboutSheet.setElevation(dpf(18));

        // Hero: Cold Gauge logo + name, version, tagline, description.
        LinearLayout hero = new LinearLayout(this);
        hero.setOrientation(LinearLayout.HORIZONTAL);
        hero.setGravity(Gravity.CENTER_VERTICAL);
        aboutGauge = new GaugeView(this);
        hero.addView(aboutGauge, new LinearLayout.LayoutParams(dp(132), dp(132)));
        LinearLayout heroText = new LinearLayout(this);
        heroText.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams heroTextLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        heroTextLp.leftMargin = dp(28);
        SpannableString name = new SpannableString("ColdTune");
        name.setSpan(new ForegroundColorSpan(Theme.accent()), 4, 8,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        TextView nameView = text("", 38, Theme.text(), true);
        nameView.setText(name);
        nameView.setIncludeFontPadding(true);
        heroText.addView(nameView);
        TextView version = text("Version " + Updater.installedVersionName(this) + " (code " + Updater.installedVersionCode(this) + ") \u00b7 AYN Odin2 Portal", 14, Theme.accent2(), true);
        LinearLayout.LayoutParams versionLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        versionLp.topMargin = dp(2);
        heroText.addView(version, versionLp);
        TextView tagline = text("Cooler. Quieter. Longer.", 20, Theme.accent(), true);
        LinearLayout.LayoutParams taglineLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        taglineLp.topMargin = dp(10);
        heroText.addView(tagline, taglineLp);
        hero.addView(heroText, heroTextLp);
        // Top-right X: drawn icon, touch + controller (ring landing).
        aboutCloseBtn = new LinearLayout(this);
        aboutCloseBtn.setOrientation(LinearLayout.HORIZONTAL);
        aboutCloseBtn.setGravity(Gravity.CENTER);
        aboutCloseBtn.setContentDescription("Close");
        aboutCloseBtn.setBackground(glass(22, Theme.withAlpha(Theme.cardLine(), 120), 1f,
                Theme.withAlpha(Theme.card(), 170),
                Theme.withAlpha(Theme.bgBottom(), 150)));
        aboutCloseBtn.addView(new Icons.IconView(this, Icons.CLOSE, Theme.text()),
                new LinearLayout.LayoutParams(dp(24), dp(24)));
        makeFocusable(aboutCloseBtn, 22f);
        aboutCloseBtn.setOnClickListener(v -> returnToSettingsGroup());
        LinearLayout.LayoutParams aboutCloseLp = new LinearLayout.LayoutParams(dp(48), dp(48));
        aboutCloseLp.leftMargin = dp(16);
        aboutCloseLp.gravity = Gravity.TOP;
        hero.addView(aboutCloseBtn, aboutCloseLp);
        aboutSheet.addView(hero, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(132)));

        // Feature grid: 2 columns x 3 rows, drawn icons, no emoji.
        // Titles only (Kenjiro code123: no descriptions).
        String[] features = {
                "Cold modes + Auto", "Quick panel",
                "Fan + LED sticks", "FPS HUD",
                "Clear RAM + Cache Guard", "Themes \u00b7 No root"};
        int[] featureIcons = {Icons.TARGET, Icons.PANEL, Icons.FAN,
                Icons.HUD, Icons.BROOM, Icons.SUN};
        for (int r = 0; r < 3; r++) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            for (int c = 0; c < 2; c++) {
                int i = r * 2 + c;
                LinearLayout card = new LinearLayout(this);
                card.setOrientation(LinearLayout.HORIZONTAL);
                card.setGravity(Gravity.CENTER_VERTICAL);
                card.setPadding(dp(18), dp(12), dp(18), dp(12));
                card.setBackground(glass(18, Theme.withAlpha(Theme.cardLine(), 70), 1f,
                        Theme.withAlpha(Theme.card(), 120),
                        Theme.withAlpha(Theme.bgBottom(), 100)));
                card.addView(new Icons.IconView(this, featureIcons[i],
                                i % 2 == 0 ? Theme.accent() : Theme.accent2()),
                        new LinearLayout.LayoutParams(dp(30), dp(30)));
                LinearLayout labels = new LinearLayout(this);
                labels.setOrientation(LinearLayout.VERTICAL);
                LinearLayout.LayoutParams labelsLp = new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                labelsLp.leftMargin = dp(14);
                labels.addView(text(features[i], 18, Theme.text(), true));
                card.addView(labels, labelsLp);
                LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
                if (c > 0) cardLp.leftMargin = dp(16);
                row.addView(card, cardLp);
            }
            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(64));
            rowLp.topMargin = dp(r == 0 ? 18 : 16);
            aboutSheet.addView(row, rowLp);
        }

        // Code131: no safety box / empty space. One centered line
        // replaces the old Confirmed-on box; freed height goes to
        // larger type and gaps above and below.
        TextView portalLine = text(
                "Made for AYN Odin2 Portal only \u00b7 Not affiliated with AYN",
                14, Theme.muted(), true);
        portalLine.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams portalLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        portalLp.topMargin = dp(18);
        aboutSheet.addView(portalLine, portalLp);

        // Footer: credit only (code125; Save log stays Settings > App).
        LinearLayout footer = new LinearLayout(this);
        footer.setOrientation(LinearLayout.HORIZONTAL);
        footer.setGravity(Gravity.CENTER);
        // Code130: explicit lines + wrap-content footer. The old
        // fixed 32dp footer clipped the credit on Portal; never
        // ellipsize or cap this text to a fixed height again.
        footer.setOrientation(LinearLayout.VERTICAL);
        TextView credit = text("Created by Kenny-PR", 14, Theme.text(), true);
        credit.setGravity(Gravity.CENTER);
        credit.setEllipsize(null);
        footer.addView(credit, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView npuCredit = text(
                "NPU modules by The412Banner / O3P Tools + yantalibal-null (GPL-2.0)",
                12, Theme.muted(), false);
        npuCredit.setGravity(Gravity.CENTER);
        npuCredit.setEllipsize(null);
        LinearLayout.LayoutParams npuCreditLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        npuCreditLp.topMargin = dp(4);
        footer.addView(npuCredit, npuCreditLp);
        LinearLayout.LayoutParams footerLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT);
        footerLp.topMargin = dp(14);
        aboutSheet.addView(footer, footerLp);
    }

    private void animateGear(float toRotation) {
        if (reducedMotion) { gearBtn.setRotation(toRotation); return; }
        ValueAnimator a = anim(620);
        a.setFloatValues(gearBtn.getRotation(), toRotation);
        a.addUpdateListener(x -> gearBtn.setRotation((float) x.getAnimatedValue()));
        a.start();
    }

    private void animateBarsIn() {
        for (int i = 0; i < barRows.length; i++) {
            BarRow row = barRows[i];
            float target = row.bar.fillFrac;
            if (reducedMotion) { row.bar.invalidate(); continue; }
            row.bar.fillFrac = 0f;
            row.bar.invalidate();
            ValueAnimator a = anim(820);
            a.setStartDelay(140L + i * 70L);
            a.setFloatValues(0f, target);
            a.addUpdateListener(x -> {
                row.bar.fillFrac = (float) x.getAnimatedValue();
                row.bar.invalidate();
            });
            if (row.fillAnim != null) row.fillAnim.cancel();
            row.fillAnim = a;
            a.start();
        }
    }

    // ---------- state / selection ----------

    private void selectMode(int mode, boolean animate) {
        boolean changed = mode != selectedMode;
        selectedMode = mode;
        refreshRows(animate && changed);
        refreshActiveLine();
        refreshApplyButton();
        if (!setupVisible && !sheetOpen && !sheetAnimating
                && !sheetSwitchPending && !entranceAnimating
                && modeRows[mode] != null) {
            selectedMainView = modeRows[mode];
            if (!modeRows[mode].hasFocus()) modeRows[mode].requestFocus();
        }
    }

    /** Active mode is shown by check + row only; no text repeat. */
    private void refreshActiveLine() { }

    private String customSubText() {
        long[] caps = TuneEngine.customCaps(this);
        return String.format(java.util.Locale.US,
                "Your limits %.2f GHz · %d MHz",
                caps[caps.length - 1] / 1_000_000.0,
                TuneEngine.customGpu(this) / 1_000_000);
    }

    private void refreshRows(boolean animatePop) {
        if (customSubView != null) customSubView.setText(customSubText());
        for (int i = 0; i < 6; i++) {
            LinearLayout row = modeRows[i];
            if (row == null) continue;
            boolean isSelected = i == selectedMode;
            boolean isActive = i == activeMode;
            row.setBackground(glass(16,
                    isSelected ? Color.argb(0, 255, 255, 255)
                            : Color.argb(56, 255, 255, 255),
                    isSelected ? 0f : 1f,
                    isSelected ? Color.argb(10, 255, 255, 255) : Color.argb(34, 255, 255, 255),
                    isSelected ? Color.argb(6, 255, 255, 255) : Color.argb(18, 255, 255, 255)));
            Icons.IconView check = checkViews[i];
            boolean showCheck = isActive; // pill = selected, check = active
            check.setVisibility(showCheck ? View.VISIBLE : View.INVISIBLE);
            if (modeIconViews[i] != null) {
                modeIconViews[i].setTint(isSelected ? Theme.accent()
                        : isActive ? Theme.accent2() : Theme.muted());
            }
            float targetScale = 1f; // pill glide carries selection
            if (animatePop && isSelected && !reducedMotion) {
                check.setCheckDraw(true);
                if (modeIconViews[i] != null) {
                    Icons.IconView modeIcon = modeIconViews[i];
                    modeIcon.setScaleX(0.75f);
                    modeIcon.setScaleY(0.75f);
                    modeIcon.animate().scaleX(1f).scaleY(1f).setDuration(380)
                            .setInterpolator(POP).start();
                }
                ValueAnimator rs = anim(420);
                rs.setFloatValues(row.getScaleX(), targetScale);
                rs.addUpdateListener(x -> {
                    float t = (float) x.getAnimatedValue();
                    row.setScaleX(t);
                    row.setScaleY(t);
                });
                rs.start();
            } else {
                row.setScaleX(targetScale);
                row.setScaleY(targetScale);
                check.setScaleX(1f);
                check.setScaleY(1f);
            }
        }
        moveMainPill(animatePop);
    }

    /** Main pill glides to the selected row like the panel pill. */
    private void moveMainPill(boolean animate) {
        if (mainModePill == null || mainModeCol == null
                || modeRows[selectedMode] == null) return;
        final View target = modeRows[selectedMode];
        target.post(() -> {
            if (mainModePill == null || target.getWidth() <= 0) return;
            // Grid cell position inside mainModeCol: row line top
            // plus card left within its line.
            View line = (View) target.getParent();
            float toX = target.getLeft();
            float toY = (line != null ? line.getTop() : 0)
                    + target.getTop();
            float toH = target.getHeight();
            float toW = target.getWidth();
            if (!animate && mainPillAnim != null
                    && mainPillAnim.isRunning()
                    && prevPillMode == selectedMode) return;
            if (mainPillAnim != null) mainPillAnim.cancel();
            FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams)
                    mainModePill.getLayoutParams();
            boolean first = prevPillMode == -2
                    || mainModePill.getAlpha() == 0f;
            prevPillMode = selectedMode;
            if (first || !animate || reducedMotion) {
                lp.leftMargin = Math.round(toX);
                lp.topMargin = Math.round(toY);
                lp.width = Math.round(toW);
                lp.height = Math.round(toH);
                mainModePill.setLayoutParams(lp);
                mainModePill.setAlpha(1f);
                return;
            }
            final float fromX = lp.leftMargin;
            final float fromY = lp.topMargin;
            final float fromW = lp.width > 0 ? lp.width : toW;
            final float fromH = lp.height > 0 ? lp.height : toH;
            mainPillAnim = anim(420);
            mainPillAnim.setFloatValues(0f, 1f);
            mainPillAnim.addUpdateListener(x -> {
                float t = (float) x.getAnimatedValue();
                float stretch = (float) Math.sin(t * Math.PI) * dpf(6);
                FrameLayout.LayoutParams p = (FrameLayout.LayoutParams)
                        mainModePill.getLayoutParams();
                p.leftMargin = Math.round(fromX + (toX - fromX) * t);
                p.topMargin = Math.round(
                        fromY + (toY - fromY) * t - stretch / 2f);
                p.width = Math.round(fromW + (toW - fromW) * t);
                p.height = Math.round(
                        fromH + (toH - fromH) * t + stretch);
                mainModePill.setLayoutParams(p);
                mainModePill.setAlpha(1f);
            });
            mainPillAnim.addListener(new AnimatorListenerAdapter() {
                @Override public void onAnimationEnd(Animator a) {
                    FrameLayout.LayoutParams p = (FrameLayout.LayoutParams)
                            mainModePill.getLayoutParams();
                    View ln = (View) target.getParent();
                    p.leftMargin = target.getLeft();
                    p.topMargin = (ln != null ? ln.getTop() : 0)
                            + target.getTop();
                    p.width = target.getWidth();
                    p.height = target.getHeight();
                    mainModePill.setLayoutParams(p);
                }
            });
            mainPillAnim.start();
        });
    }

    private void refreshDetection(boolean announce) {
        if (ModeController.consumeCustomRestartNotice(this)) {
            setStatus(ModeController.CUSTOM_RESTART_NOTICE
                    + " Press Custom to reapply it.", Theme.amber());
            logAction(ModeController.CUSTOM_RESTART_NOTICE);
        }
        TuneEngine.State s = TuneEngine.loadState(this);
        TuneEngine.Detection d = TuneEngine.detect(this, s);
        int newActive;
        switch (d.kind) {
            case MODE: newActive = d.mode; break;
            case STOCK: newActive = TuneEngine.MODE_STOCK; break;
            default: newActive = -1; break;
        }
        int desired = ModeController.desiredMode(this);
        if (desired >= 0 && newActive != desired && !busy
                && !TuneEngine.APPLY_IN_PROGRESS.get()) {
            // Desired mode wins: caps Stock/unknown/different after
            // a kill must reapply the mode the user set, never sit
            // on Checking + "limits do not match".
            ModeController.ensureDesiredMode(this, "app open/detection");
            newActive = desired;
        }
        boolean changed = newActive != activeMode;
        int prevActive = activeMode;
        activeMode = newActive;
        boolean applying = TuneEngine.APPLY_IN_PROGRESS.get();
        if (applying && (d.kind == TuneEngine.Detected.UNKNOWN
                || d.kind == TuneEngine.Detected.UNREGISTERED)) {
            // Boot/tile apply in progress: intermediate caps are not a
            // lockout. Poll again (ticker) until it settles.
            setStatus("Applying your mode… verifying limits.", Theme.muted());
        } else if (d.rebootCleared) {
            AutoFps.setEnabled(this, false);
            AutoFps.stop();
            setStatus(ModeController.english(d.detail), Theme.amber());
            ColdTuneService.refresh(this);
        } else if ((d.kind == TuneEngine.Detected.UNREGISTERED
                || d.kind == TuneEngine.Detected.UNKNOWN)
                && desired >= 0) {
            setStatus(ModeController.restoringDesiredMode >= 0
                    || ModeController.lastRestoreError.isEmpty()
                    ? "Restoring " + ModeController.modeName(desired)
                            + "… verifying limits."
                    : ModeController.lastRestoreError,
                    ModeController.lastRestoreError.isEmpty()
                            ? Theme.muted() : Theme.danger());
        } else if (d.kind == TuneEngine.Detected.UNREGISTERED
                || d.kind == TuneEngine.Detected.UNKNOWN) {
            setStatus(ModeController.english(d.detail), Theme.amber());
        } else if (announce || (changed && prevActive < 0 && activeMode >= 0)
                || (wasApplying && !applying && activeMode >= 0)) {
            // Also clears a stale unknown/applying status once caps settle.
            // Settled: check + row already show the active mode;
            // do not repeat it in words (Kenjiro photo code94).
            setStatus("", Theme.accent());
        }
        if (applying != wasApplying) refreshApplyButton();
        wasApplying = applying;
        if (ModeController.isManualMode(activeMode)) {
            try { ColdTuneService.start(this, activeMode); }
            catch (Exception ignored) { }
        } else if (activeMode == TuneEngine.MODE_AUTO
                && AutoFps.isEnabled(this) && !AutoFps.running) {
            try { ColdTuneService.startAuto(this); }
            catch (Exception ignored) { }
        }
        if (changed) ModeController.requestTileUpdate(this);
        if (changed || announce) {
            if (activeMode >= 0) selectedMode = activeMode == TuneEngine.MODE_STOCK
                    ? TuneEngine.MODE_EQUILIBRADO : activeMode;
            refreshRows(false);
            refreshActiveLine();
            refreshApplyButton();
        }
    }

    private void refreshApplyButton() {
        if (applyBtn == null) return;
        boolean sameAsActive = selectedMode == activeMode;
        applyBtn.setText(selectedMode == TuneEngine.MODE_STOCK
                ? "Restore Stock" : "Apply " + ModeController.modeName(selectedMode));
        applyBtn.setEnabled(!busy && !sameAsActive
                && TuneEngine.tuningSupported()
                && !TuneEngine.APPLY_IN_PROGRESS.get());
        if (!TuneEngine.tuningSupported()) {
            applyBtn.setText("Tuning disabled on this chip");
        }
        applyBtn.setBackground(glass(28, Color.argb(90, 255, 255, 255), 1f,
                applyBtn.isEnabled() ? Theme.accent() : Theme.blend(Theme.card(), Theme.muted(), 0.35f),
                applyBtn.isEnabled() ? Theme.accent2() : Theme.blend(Theme.bgBottom(), Theme.muted(), 0.30f)));
        applyBtn.setTextColor(applyBtn.isEnabled() ? Theme.onAccent() : Theme.muted());
    }

    private void setStatus(String msg, int color) {
        statusLine.setText(msg);
        statusLine.setTextColor(color);
    }

    private void logAction(String line) {
        synchronized (actionLog) {
            actionLog.append(LogFmt.lines(line));
            TuneEngine.saveActionLog(this, actionLog.toString());
        }
    }

    // ---------- apply / restore ----------

    private void applySelectedDirect() {
        // Kenjiro (2026-12-28): Apply applies directly, no confirmation screen.
        if (busy || selectedMode == activeMode) return;
        if (selectedMode == TuneEngine.MODE_STOCK) {
            doRestore();
        } else if (selectedMode == TuneEngine.MODE_AUTO) {
            ColdTuneService.startAuto(this);
            setStatus("Auto on: target " + AutoFps.target(this)
                    + " FPS, finding the coldest step…", Theme.accent());
            logAction("Auto FPS started from main screen, target "
                    + AutoFps.target(this) + " FPS.");
            handler.postDelayed(() -> refreshDetection(true), 2600);
        } else {
            doApply(selectedMode);
        }
    }

    private void setBusy(boolean b) {
        busy = b;
        refreshApplyButton();
        if (b) {
            applyBtn.setEnabled(false);
            applyBtn.setText("Applying…");
            applyBtn.sweep();
        }
    }

    private void finishApplyUi(boolean success, String message, int color) {
        busy = false;
        setStatus(message, color);
        if (success) {
            if (activeMode >= 0 && checkViews[activeMode] != null) {
                checkViews[activeMode].setVisibility(View.VISIBLE);
                checkViews[activeMode].setCheckDraw(!reducedMotion);
            }
            applyBtn.setText("Active");
            applyBtn.setBackground(glass(28, Color.argb(90, 255, 255, 255), 1f,
                    Theme.accent(), Theme.accent2()));
            applyBtn.setTextColor(Theme.onAccent());
            handler.postDelayed(this::refreshApplyButton, 2000);
        } else {
            refreshApplyButton();
        }
    }

    private void doApply(final int mode) {
        // Optimistic: show the chosen mode active immediately; verified
        // confirmation (or failure revert via refreshDetection) follows.
        activeMode = mode;
        refreshRows(true);
        refreshActiveLine();
        setBusy(true);
        setStatus("Applying " + ModeController.modeName(mode)
                + "… verifying the limits land exactly.", Theme.muted());
        new Thread(() -> {
            TuneEngine.Result r = ModeController.applyVerified(this, mode, this::logAction);
            handler.post(() -> {
                String msg = ModeController.english(r.message);
                int color = r.success ? Theme.accent() : Theme.danger();
                if (r.success) {
                    boolean notifOk = true;
                    try { ColdTuneService.start(this, mode); }
                    catch (Exception e) { notifOk = false; }
                    if (!notifOk) {
                        msg += " Note: the persistent notification could not be shown; "
                                + "the mode is applied and you can restore Stock from here.";
                        color = Theme.amber();
                    } else if (Build.VERSION.SDK_INT >= 33
                            && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                                    != PackageManager.PERMISSION_GRANTED) {
                        msg += " Note: without notification permission you may not see "
                                + "the persistent notice; the mode is applied.";
                        color = Theme.amber();
                    }
                }
                finishApplyUi(r.success, msg, color);
                refreshDetection(false);
                updateChips();
                updateBars(false);
            });
        }, "coldtune-apply").start();
    }

    private void doRestore() {
        activeMode = TuneEngine.MODE_STOCK;
        refreshRows(true);
        refreshActiveLine();
        setBusy(true);
        setStatus("Restoring Stock… verifying original values and permissions.", Theme.muted());
        new Thread(() -> {
            TuneEngine.Result r = ModeController.applyVerified(
                    this, TuneEngine.MODE_STOCK, this::logAction);
            handler.post(() -> {
                if (r.success) ColdTuneService.refresh(this);
                finishApplyUi(r.success, ModeController.english(r.message), r.success ? Theme.accent() : Theme.danger());
                refreshDetection(false);
                updateChips();
                updateBars(false);
            });
        }, "coldtune-restore-ui").start();
    }

    private void copyReport() {
        String persisted = TuneEngine.loadActionLog(this);
        String local = actionLog.toString();
        String merged = persisted.isEmpty() || persisted.contains(local.trim())
                ? persisted : persisted + local;
        if (merged.isEmpty()) merged = local;
        String report = ModeController.english(
                TuneEngine.buildReport(this, merged + "\n==== PANEL NAV ====\n" + QuickPanelService.panelNavSummary() + "\n==== FPS ====\n" + FpsMeter.sessionSummary() + "\n" + FpsMeter.diagSummary()))
                + NpuEnable.reportSection(this) + inputSection();
        ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        boolean copied = false;
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("ColdTune report", report));
            copied = true;
        }
        String filename = "coldtune-" + new SimpleDateFormat(
                "yyyyMMdd-HHmmss", Locale.US).format(new Date()) + ".log";
        String saved = saveReportLog(report, filename);
        boolean shared = shareLogFile(report, filename);
        if (!shared) {
            String msg;
            if (saved != null) {
                msg = "Saved " + saved + (copied ? " and copied." : ".");
            } else {
                msg = copied
                        ? "Report copied. Log file could not be saved."
                        : "Log file could not be saved.";
            }
            Toast.makeText(this, msg, Toast.LENGTH_LONG).show();
        } else if (saved != null) {
            Toast.makeText(this, "Saved " + saved,
                    Toast.LENGTH_LONG).show();
        }
        logAction("Save log file: file=" + filename + " saved="
                + (saved == null ? "failed" : saved)
                + " shared=" + shared + " copied=" + copied);
    }

    /**
     * Primary flow: write the .log into cache/shared_logs and open
     * the Android share sheet with the file attached through
     * LogFileProvider (content URI, read grant), so it can be sent
     * to chat/Discord as a file instead of pasted text. Clipboard
     * copy in copyReport stays as secondary fallback only.
     */
    private boolean shareLogFile(String report, String filename) {
        try {
            File dir = LogFileProvider.sharedDir(this);
            if (!dir.exists() && !dir.mkdirs()) return false;
            File[] old = dir.listFiles();
            if (old != null) {
                for (File f : old) {
                    if (!f.getName().equals(filename)) f.delete();
                }
            }
            File file = new File(dir, filename);
            try (FileOutputStream out = new FileOutputStream(file)) {
                out.write(report.getBytes(StandardCharsets.UTF_8));
            }
            Uri uri = LogFileProvider.uriFor(filename);
            Intent send = new Intent(Intent.ACTION_SEND);
            send.setType("text/plain");
            send.putExtra(Intent.EXTRA_STREAM, uri);
            send.putExtra(Intent.EXTRA_SUBJECT, filename);
            send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(Intent.createChooser(send, "Share ColdTune log"));
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * Save the report as a timestamped .log file. Primary location
     * is public Downloads/ColdTune via MediaStore (Android 13, no
     * storage permission needed for our own files). Fallback is the
     * app external files Download/ColdTune folder. Returns the
     * display location, or null if both fail. No share sheet.
     */
    private String saveReportLog(String report, String filename) {
        byte[] bytes = report.getBytes(StandardCharsets.UTF_8);
        Uri uri = null;
        try {
            ContentValues values = new ContentValues();
            values.put(MediaStore.MediaColumns.DISPLAY_NAME, filename);
            values.put(MediaStore.MediaColumns.MIME_TYPE, "text/plain");
            values.put(MediaStore.MediaColumns.RELATIVE_PATH,
                    Environment.DIRECTORY_DOWNLOADS + "/ColdTune");
            values.put(MediaStore.MediaColumns.IS_PENDING, 1);
            uri = getContentResolver().insert(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
            if (uri != null) {
                try (OutputStream out =
                             getContentResolver().openOutputStream(uri)) {
                    if (out == null) throw new IllegalStateException(
                            "no output stream");
                    out.write(bytes);
                }
                ContentValues done = new ContentValues();
                done.put(MediaStore.MediaColumns.IS_PENDING, 0);
                getContentResolver().update(uri, done, null, null);
                return "Downloads/ColdTune/" + filename;
            }
        } catch (Exception e) {
            if (uri != null) {
                try { getContentResolver().delete(uri, null, null); }
                catch (Exception ignored) { }
            }
        }
        try {
            File dir = getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
            if (dir == null) dir = getExternalFilesDir(null);
            if (dir == null) return null;
            File folder = new File(dir, "ColdTune");
            if (!folder.exists() && !folder.mkdirs()) return null;
            File file = new File(folder, filename);
            try (FileOutputStream out = new FileOutputStream(file)) {
                out.write(bytes);
            }
            return file.getAbsolutePath();
        } catch (Exception e) {
            return null;
        }
    }

    // ---------- live chips + bars ----------

    private void updateBars(boolean snap) {
        // Snapshot includes privileged PServer readback: after a reboot
        // cpufreq nodes are 0660 and direct reads fail (lockout report).
        TuneEngine.Snapshot sn = TuneEngine.readSnapshot(this);
        long[][] vals = sn.vals;
        for (BarRow row : barRows) {
            if (row.policyIndex < TuneEngine.policyCount()) {
                int i = row.policyIndex;
                long stockMax = TuneEngine.maxOfList(sn.avail[i]);
                if (sn.cpuMax[i] > stockMax) stockMax = sn.cpuMax[i];
                long cur = vals[i][2];
                long cap = vals[i][1];
                if (cur < 0 || stockMax <= 0) {
                    row.bar.fillFrac = 0f;
                    row.bar.capFrac = 1f;
                    row.value.setText("unreadable");
                } else {
                    setBarFill(row, (float) cur / stockMax, cap > 0 ? (float) cap / stockMax : 1f, snap);
                    row.value.setText(String.format(Locale.US, "%.2f / %.2f GHz",
                            cur / 1_000_000.0, cap / 1_000_000.0));
                }
            } else if (row.policyIndex == 3) {
                long stockMax = TuneEngine.maxOfList(sn.gpuAvail);
                long clk = vals[3][0];
                long cap = vals[3][1];
                if (clk < 0 || cap < 0 || stockMax <= 0) {
                    row.bar.fillFrac = 0f;
                    row.bar.capFrac = 1f;
                    row.value.setText("unreadable");
                } else {
                    setBarFill(row, (float) clk / stockMax, (float) cap / stockMax, snap);
                    row.value.setText(String.format(Locale.US, "%d / %d MHz",
                            clk / 1_000_000, cap / 1_000_000));
                }
            }
            row.bar.invalidate();
        }
    }

    /** Smooth fill AND white limit tick (tick glides when caps change). */
    private void setBarFill(BarRow row, float target, float capTarget, boolean snap) {
        if (snap || reducedMotion) {
            row.bar.fillFrac = target;
            row.bar.capFrac = capTarget;
            return;
        }
        if (row.fillAnim != null && row.fillAnim.isRunning()) return; // cascade owns it
        float from = row.bar.fillFrac;
        float capFrom = row.bar.capFrac;
        if (Math.abs(target - from) < 0.001f && Math.abs(capTarget - capFrom) < 0.001f) {
            row.bar.fillFrac = target;
            row.bar.capFrac = capTarget;
            return;
        }
        ValueAnimator a = anim(460);
        a.setFloatValues(0f, 1f);
        a.addUpdateListener(x -> {
            float t = (float) x.getAnimatedValue();
            row.bar.fillFrac = from + (target - from) * t;
            row.bar.capFrac = capFrom + (capTarget - capFrom) * t;
            row.bar.invalidate();
        });
        row.fillAnim = a;
        a.start();
    }

    private void updateChips() {
        Thermal.Reading temp = Thermal.read(this);
        Intent batt = null;
        try {
            batt = registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        } catch (Exception ignored) { }
        if (temp != null) {
            if (mainTempArc != null) {
                mainTempArc.setTemp(temp.celsius, !reducedMotion,
                        Theme.accent(), Theme.muted());
                mainTempArc.setArcText(Theme.text(),
                        temp.battery ? "BATTERY °C" : "CPU °C");
            }
            displayedTempMain = (float) temp.celsius;
        } else {
            displayedTempMain = -1f;
            if (mainTempArc != null) {
                mainTempArc.setTemp(-1, false,
                        Theme.accent(), Theme.muted());
                mainTempArc.setArcText(Theme.text(), "CPU °C");
            }
        }

        int pct = TuneEngine.batteryPercent(this);
        boolean charging = false;
        if (batt != null) {
            int status = batt.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
            charging = status == BatteryManager.BATTERY_STATUS_CHARGING
                    || status == BatteryManager.BATTERY_STATUS_FULL;
        }
        if (batteryTitle != null)
            batteryTitle.setText(pct >= 0 ? pct + "% battery" : "— battery");
        if (batterySub != null)
            batterySub.setText(charging ? "Charging" : "");
        int ram = RamClear.ramPercent();
        if (ramText != null)
            ramText.setText(ram >= 0 ? "RAM " + ram + "%" : "RAM —%");
        if (ramBar != null) {
            ramBar.fillFrac = ram >= 0 ? ram / 100f : 0f;
            ramBar.capFrac = 1f;
            ramBar.invalidate();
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
        if (wattsText != null) wattsText.setText(watts);
    }

    // ---------- setup flow (approved mockups, 2026-12-28) ----------

    private FrameLayout setupOverlay;
    private final LinearLayout[] setupSteps = new LinearLayout[3];
    private final View[] setupDots = new View[3];
    private int setupStep = 1;
    private boolean setupVisible;
    private boolean setupReplay;
    private GaugeView setupGauge;
    private ReadyCheckView setupReadyCheck;
    private final LinearLayout[] permRows = new LinearLayout[4];
    private final CheckCircleView[] permChecks = new CheckCircleView[4];
    private final boolean[] permState = new boolean[4];
    // Animations test (code88): one permission decision per screen.
    private int permIndex;
    private final boolean[] permPrevState = new boolean[4];
    private final View[] permDots = new View[4];
    private TextView permPreview;
    private TextView permCounter;
    private TextView continueLabel;
    private LinearLayout continueBtn;
    private LinearLayout getStartedBtn;
    private LinearLayout startPlayingBtn;
    private LinearLayout setupBackBtn;

    private final Runnable setupPoll = new Runnable() {
        @Override public void run() {
            if (!setupVisible || !foreground) return;
            if (setupStep == 2) refreshSetupPermissions(true);
            handler.postDelayed(this, 1000);
        }
    };

    /** Cold Gauge logo: arc center, needle pivot and hub are one point. */
    class GaugeView extends View {
        float needleAngle = -135f; // degrees, pointing into the cold zone
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        GaugeView(Context c) { super(c); }
        @Override protected void onDraw(Canvas canvas) {
            float cx = getWidth() / 2f, cy = getHeight() / 2f;
            float r = Math.min(getWidth(), getHeight()) / 2f;
            // Dark disc with a thin rim, like the mockup.
            p.setStyle(Paint.Style.FILL);
            p.setShader(null);
            p.setColor(Theme.withAlpha(Theme.bgBottom(), 190));
            canvas.drawCircle(cx, cy, r - dpf(2), p);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(dpf(1.2f));
            p.setColor(Theme.withAlpha(Theme.muted(), 90));
            canvas.drawCircle(cx, cy, r - dpf(2), p);
            // Gauge arc: center (cx,cy), radius 0.68r, from lower-left
            // (135 deg) clockwise over the top to lower-right (45 deg).
            float arcR = r * 0.68f;
            RectF arc = new RectF(cx - arcR, cy - arcR, cx + arcR, cy + arcR);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeWidth(r * 0.13f);
            p.setColor(Theme.cardLine());
            canvas.drawArc(arc, 135f, 270f, false, p);
            // Cold zone: lower-left up to the needle rest angle (-135 deg),
            // cyan at the bottom into aurora green at the top.
            p.setShader(new LinearGradient(cx, cy + arcR, cx - arcR * 0.7f,
                    cy - arcR * 0.7f, Theme.accent2(), Theme.accent(), Shader.TileMode.CLAMP));
            canvas.drawArc(arc, 135f, 90f, false, p);
            p.setShader(null);
            // Needle: starts exactly at the hub center.
            double a = Math.toRadians(needleAngle);
            p.setColor(Theme.text());
            p.setStrokeWidth(r * 0.055f);
            canvas.drawLine(cx, cy,
                    cx + (float) Math.cos(a) * arcR * 0.92f,
                    cy + (float) Math.sin(a) * arcR * 0.92f, p);
            // Hub: green ring with dark center, same point as the pivot.
            p.setStyle(Paint.Style.FILL);
            p.setColor(Theme.accent());
            canvas.drawCircle(cx, cy, r * 0.105f, p);
            p.setColor(Theme.bgBottom());
            canvas.drawCircle(cx, cy, r * 0.05f, p);
        }
        void sweep() {
            if (reducedMotion) { needleAngle = -135f; invalidate(); return; }
            ValueAnimator a = anim(1100);
            a.setStartDelay(150);
            a.setFloatValues(40f, -135f);
            a.addUpdateListener(x -> {
                needleAngle = (float) x.getAnimatedValue();
                invalidate();
            });
            a.start();
        }
    }

    /** Permission check circle: empty ring, or green fill + dark check. */
    class CheckCircleView extends View {
        boolean granted;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        CheckCircleView(Context c) { super(c); }
        @Override protected void onDraw(Canvas canvas) {
            float cx = getWidth() / 2f, cy = getHeight() / 2f;
            float r = Math.min(getWidth(), getHeight()) / 2f - dpf(2);
            if (granted) {
                p.setStyle(Paint.Style.FILL);
                p.setShader(new LinearGradient(cx - r, cy - r, cx + r, cy + r,
                        Theme.accent(), Theme.accent2(), Shader.TileMode.CLAMP));
                canvas.drawCircle(cx, cy, r, p);
                p.setShader(null);
                Icons.draw(canvas, Icons.CHECK, cx, cy, r * 1.15f,
                        Theme.onAccent(), getResources().getDisplayMetrics().density);
            } else {
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(dpf(2.2f));
                p.setColor(Theme.cardLine());
                canvas.drawCircle(cx, cy, r, p);
            }
        }
        void setGranted(boolean g, boolean pop) {
            boolean changed = g != granted;
            granted = g;
            invalidate();
            if (changed && g && pop && !reducedMotion) {
                setScaleX(0.4f); setScaleY(0.4f);
                ValueAnimator a = anim(420);
                a.setInterpolator(POP);
                a.setFloatValues(0.4f, 1f);
                a.addUpdateListener(x -> {
                    float t = (float) x.getAnimatedValue();
                    setScaleX(t); setScaleY(t);
                });
                a.start();
            }
        }
    }

    /** Big gradient check for the Ready step. */
    class ReadyCheckView extends View {
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        ReadyCheckView(Context c) { super(c); }
        @Override protected void onDraw(Canvas canvas) {
            float cx = getWidth() / 2f, cy = getHeight() / 2f;
            float r = Math.min(getWidth(), getHeight()) / 2f;
            p.setStyle(Paint.Style.FILL);
            p.setShader(new LinearGradient(cx - r, cy - r, cx + r, cy + r,
                    Theme.accent(), Theme.accent2(), Shader.TileMode.CLAMP));
            canvas.drawCircle(cx, cy, r, p);
            p.setShader(null);
            Icons.draw(canvas, Icons.CHECK, cx, cy, r * 1.05f,
                    Theme.onAccent(), getResources().getDisplayMetrics().density);
        }
    }

    private TextView multiText(String s, float size, int color, boolean bold,
                               int maxLines) {
        TextView t = text(s, size, color, bold);
        t.setSingleLine(false);
        t.setIncludeFontPadding(true);
        t.setMaxLines(maxLines);
        t.setLineSpacing(0f, 1.18f);
        return t;
    }

    private LinearLayout setupPill(String label, boolean primary, int iconType,
                                   boolean iconFirst) {
        LinearLayout b = new LinearLayout(this);
        b.setOrientation(LinearLayout.HORIZONTAL);
        b.setGravity(Gravity.CENTER);
        b.setPadding(dp(22), 0, dp(22), 0);
        if (primary) {
            GradientDrawable g = new GradientDrawable(
                    GradientDrawable.Orientation.LEFT_RIGHT, new int[]{Theme.accent(), Theme.accent2()});
            g.setCornerRadius(dpf(99));
            b.setBackground(g);
        } else {
            b.setBackground(glass(99, Theme.withAlpha(Theme.muted(), 120), 1f,
                    Color.TRANSPARENT, Color.TRANSPARENT));
        }
        int fg = primary ? Theme.onAccent() : Theme.muted();
        Icons.IconView icon = iconType >= 0
                ? new Icons.IconView(this, iconType, fg) : null;
        TextView labelView = text(label, 16, fg, true);
        if (icon != null && iconFirst) {
            b.addView(icon, new LinearLayout.LayoutParams(dp(20), dp(20)));
            LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            llp.leftMargin = dp(6);
            b.addView(labelView, llp);
        } else {
            b.addView(labelView);
            if (icon != null) {
                LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(dp(20), dp(20));
                ilp.leftMargin = dp(6);
                b.addView(icon, ilp);
            }
        }
        makeFocusable(b, 99f);
        b.setFocusableInTouchMode(true);
        return b;
    }

    private void buildSetupOverlay() {
        setupOverlay = new FrameLayout(this);
        setupOverlay.setClipChildren(true);
        setupOverlay.setClipToPadding(true);
        setupOverlay.setBackgroundColor(Theme.bgBottom());
        setupOverlay.setClickable(true);
        setupOverlay.setFocusable(false);
        setupOverlay.addView(new BgView(this), new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // Header: ColdTune Setup + progress pills, like the mockups.
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(54), dp(26), dp(54), 0);
        SpannableString logoText = new SpannableString("ColdTune");
        logoText.setSpan(new ForegroundColorSpan(Theme.accent()), 4, 8,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        TextView logo = text("", 19, Theme.text(), true);
        logo.setText(logoText);
        logo.setIncludeFontPadding(true);
        logo.setEllipsize(null);
        header.addView(logo, new LinearLayout.LayoutParams(dp(112),
                ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView setupWord = text("  Setup", 15, Theme.muted(), false);
        header.addView(setupWord, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        for (int i = 0; i < 3; i++) {
            View dot = new View(this);
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(dp(38), dp(8));
            if (i > 0) dlp.leftMargin = dp(10);
            header.addView(dot, dlp);
            setupDots[i] = dot;
        }
        setupOverlay.addView(header, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(64)));

        FrameLayout steps = new FrameLayout(this);
        steps.setClipChildren(false);
        steps.setClipToPadding(false);
        FrameLayout.LayoutParams stepsLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        stepsLp.topMargin = dp(64);
        setupOverlay.addView(steps, stepsLp);

        setupSteps[0] = buildSetupWelcome();
        setupSteps[1] = buildSetupPermissions();
        setupSteps[2] = buildSetupReady();
        for (LinearLayout step : setupSteps) {
            step.setVisibility(View.INVISIBLE);
            steps.addView(step, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }
        setupOverlay.setVisibility(View.GONE);
    }

    private LinearLayout buildSetupWelcome() {
        LinearLayout step = new LinearLayout(this);
        step.setOrientation(LinearLayout.HORIZONTAL);
        step.setGravity(Gravity.CENTER_VERTICAL);
        step.setPadding(dp(54), 0, dp(54), dp(26));
        step.setClipChildren(false);
        step.setClipToPadding(false);

        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);
        left.setGravity(Gravity.CENTER_HORIZONTAL);
        setupGauge = new GaugeView(this);
        left.addView(setupGauge, new LinearLayout.LayoutParams(dp(296), dp(296)));
        step.addView(left, new LinearLayout.LayoutParams(dp(330),
                ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout right = new LinearLayout(this);
        right.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams rightLp = new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        rightLp.leftMargin = dp(44);
        SpannableString headline = new SpannableString("Cooler. Quieter.\nLonger.");
        headline.setSpan(new ForegroundColorSpan(Theme.accent()), 17, 24,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        TextView headlineView = multiText("", 42, Theme.text(), true, 2);
        headlineView.setText(headline);
        headlineView.setLineSpacing(0f, 1.05f);
        right.addView(headlineView);
        TextView desc = multiText("ColdTune lowers your Portal's CPU and GPU limits so "
                + "games run cooler and the battery lasts longer. No root, no "
                + "overclock, and Stock is always one tap away.",
                15.5f, Theme.muted(), false, 3);
        LinearLayout.LayoutParams descLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        descLp.topMargin = dp(14);
        right.addView(desc, descLp);

        LinearLayout cards = new LinearLayout(this);
        cards.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams cardsLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(124));
        cardsLp.topMargin = dp(18);
        String[][] cardData = {
                {"Cold modes", "Cold, Balanced,\nPerformance, Stock"},
                {"Quick panel", "M1/M2 or L3+R3\ninside your game"},
                {"Safe by design", "Only lowers limits,\nverified readback"}};
        int[] cardIcons = {Icons.SNOW, Icons.PANEL, Icons.SHIELD};
        int[] cardColors = {Theme.accent(), Theme.accent2(), Theme.accent()};
        for (int i = 0; i < 3; i++) {
            LinearLayout card = new LinearLayout(this);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setPadding(dp(16), dp(11), dp(16), dp(11));
            card.setBackground(glass(18, Theme.withAlpha(Theme.cardLine(), 70), 1f,
                    Theme.withAlpha(Theme.card(), 120), Theme.withAlpha(Theme.bgBottom(), 100)));
            card.addView(new Icons.IconView(this, cardIcons[i], cardColors[i]),
                    new LinearLayout.LayoutParams(dp(26), dp(26)));
            TextView cardTitle = text(cardData[i][0], 16, Theme.text(), true);
            LinearLayout.LayoutParams ctlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            ctlp.topMargin = dp(5);
            card.addView(cardTitle, ctlp);
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.MATCH_PARENT, 1f);
            if (i > 0) clp.leftMargin = dp(12);
            cards.addView(card, clp);
        }
        right.addView(cards, cardsLp);

        getStartedBtn = setupPill("Get started", true, Icons.CHEVRON, false);
        getStartedBtn.setOnClickListener(v -> goSetupStep(2));
        LinearLayout.LayoutParams btnLp = new LinearLayout.LayoutParams(dp(226), dp(54));
        btnLp.topMargin = dp(20);
        right.addView(getStartedBtn, btnLp);
        step.addView(right, rightLp);
        return step;
    }

    private LinearLayout buildSetupPermissions() {
        LinearLayout outer = new LinearLayout(this);
        outer.setOrientation(LinearLayout.VERTICAL);
        outer.setGravity(Gravity.CENTER);
        outer.setPadding(0, 0, 0, dp(22));
        outer.setClipChildren(false);
        outer.setClipToPadding(false);
        LinearLayout step = new LinearLayout(this);
        step.setOrientation(LinearLayout.VERTICAL);
        outer.addView(step, new LinearLayout.LayoutParams(dp(648),
                ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView title = text("Permissions", 27, Theme.text(), true);
        title.setGravity(Gravity.CENTER);
        step.addView(title);
        TextView sub = text("One at a time. ColdTune checks it live.",
                13.5f, Theme.muted(), false);
        sub.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        subLp.topMargin = dp(5);
        subLp.bottomMargin = dp(10);
        step.addView(sub, subLp);
        LinearLayout dots = new LinearLayout(this);
        dots.setOrientation(LinearLayout.HORIZONTAL);
        dots.setGravity(Gravity.CENTER);
        for (int i = 0; i < 4; i++) {
            View dot = new View(this);
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(dp(34), dp(7));
            if (i > 0) dlp.leftMargin = dp(8);
            dots.addView(dot, dlp);
            permDots[i] = dot;
        }
        LinearLayout.LayoutParams dotsLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(14));
        dotsLp.bottomMargin = dp(8);
        step.addView(dots, dotsLp);

        String[][] rows = {
                {"Display over other apps", "Shows the quick panel over your game"},
                {"Accessibility · Quick Panel",
                        "Listens only for panel buttons. Never reads your screen"},
                {"Modify system settings", "Brightness slider in the panel"},
                {"Notifications", "Shows the active mode with Restore Stock"}};
        int[] rowIcons = {Icons.LAYERS, Icons.ACCESS, Icons.SUN, Icons.BELL};
        int[] rowColors = {Theme.accent2(), Theme.accent(), Theme.accent2(), Theme.accent()};
        for (int i = 0; i < 4; i++) {
            final int index = i;
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(20), dp(10), dp(20), dp(10));
            makeFocusable(row, 18f);
            row.setFocusableInTouchMode(true);
            row.setOnClickListener(v -> openSetupPermission(index));
            row.addView(new Icons.IconView(this, rowIcons[i], rowColors[i]),
                    new LinearLayout.LayoutParams(dp(36), dp(36)));
            LinearLayout labels = new LinearLayout(this);
            labels.setOrientation(LinearLayout.VERTICAL);
            LinearLayout.LayoutParams labelsLp = new LinearLayout.LayoutParams(0,
                    ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            labelsLp.leftMargin = dp(16);
            labels.addView(text(rows[i][0], 17, Theme.text(), true));
            row.addView(labels, labelsLp);
            permChecks[i] = new CheckCircleView(this);
            row.addView(permChecks[i], new LinearLayout.LayoutParams(dp(36), dp(36)));
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(72));
            if (i > 0) rlp.topMargin = dp(8);
            step.addView(row, rlp);
            permRows[i] = row;
        }

        permPreview = text("", 13.5f, Theme.muted(), false);
        permPreview.setGravity(Gravity.CENTER);
        permPreview.setPadding(dp(18), dp(10), dp(18), dp(10));
        permPreview.setBackground(glass(18,
                Theme.withAlpha(Theme.accent(), 80), 1f,
                Theme.withAlpha(Theme.card(), 110),
                Theme.withAlpha(Theme.bgBottom(), 90)));
        LinearLayout.LayoutParams previewLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(58));
        previewLp.topMargin = dp(10);
        step.addView(permPreview, previewLp);

        LinearLayout footer = new LinearLayout(this);
        footer.setOrientation(LinearLayout.HORIZONTAL);
        footer.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams footerLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(46));
        footerLp.topMargin = dp(12);
        setupBackBtn = setupPill("Back", false, Icons.BACK, true);
        setupBackBtn.setOnClickListener(v -> {
            if (permIndex > 0) showPermIndex(permIndex - 1);
            else goSetupStep(1);
        });
        footer.addView(setupBackBtn, new LinearLayout.LayoutParams(dp(148), dp(46)));
        permCounter = text("0 of 4 ready", 14, Theme.muted(), true);
        permCounter.setGravity(Gravity.CENTER);
        footer.addView(permCounter, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        continueBtn = setupPill("Continue", true, Icons.CHEVRON, false);
        continueLabel = (TextView) continueBtn.getChildAt(0);
        continueBtn.setOnClickListener(v -> {
            if (permIndex < 3) { showPermIndex(permIndex + 1); return; }
            if (QuickPanel.ready(this)) goSetupStep(3);
            else {
                Toast.makeText(this, "Display over other apps and Accessibility "
                        + "are needed for the quick panel. The other two are optional.",
                        Toast.LENGTH_LONG).show();
                showPermIndex(!permState[0] ? 0 : 1);
            }
        });
        footer.addView(continueBtn, new LinearLayout.LayoutParams(dp(196), dp(46)));
        step.addView(footer, footerLp);
        return outer;
    }

    private LinearLayout buildSetupReady() {
        LinearLayout step = new LinearLayout(this);
        step.setOrientation(LinearLayout.VERTICAL);
        step.setGravity(Gravity.CENTER);
        step.setPadding(dp(54), 0, dp(54), dp(30));
        setupReadyCheck = new ReadyCheckView(this);
        step.addView(setupReadyCheck, new LinearLayout.LayoutParams(dp(118), dp(118)));
        TextView title = text("You're ready", 38, Theme.text(), true);
        title.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams titleLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        titleLp.topMargin = dp(22);
        step.addView(title, titleLp);
        TextView desc = multiText("Press M1/M2 or both sticks L3+R3 in any game.\n"
                + "A floating button is optional in Settings.",
                15.5f, Theme.muted(), false, 2);
        desc.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams descLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        descLp.topMargin = dp(12);
        step.addView(desc, descLp);
        startPlayingBtn = setupPill("Start playing", true, -1, false);
        startPlayingBtn.setOnClickListener(v -> finishSetup());
        LinearLayout.LayoutParams btnLp = new LinearLayout.LayoutParams(dp(238), dp(54));
        btnLp.topMargin = dp(24);
        step.addView(startPlayingBtn, btnLp);
        return step;
    }

    private void updateSetupDots() {
        int[] lit = {Theme.accent(), Theme.blend(Theme.accent(), Theme.accent2(), 0.5f), Theme.accent2()};
        for (int i = 0; i < 3; i++) {
            GradientDrawable d = new GradientDrawable();
            d.setCornerRadius(dpf(99));
            d.setColor(i < setupStep ? lit[i] : Theme.cardLine());
            setupDots[i].setBackground(d);
        }
    }

    private void cascadeSetupStep(LinearLayout step) {
        // Cascade the step's direct sections; prepared before it is shown
        // by goSetupStep/showSetup so there is no flash or layout jump.
        for (int i = 0; i < step.getChildCount(); i++) {
            View v = step.getChildAt(i);
            if (reducedMotion) { v.setAlpha(1f); v.setTranslationY(0f); continue; }
            v.setAlpha(0f);
            v.setTranslationY(dpf(14));
            ValueAnimator a = anim(480);
            a.setStartDelay(i * 65L);
            a.setFloatValues(0f, 1f);
            a.addUpdateListener(x -> {
                float t = (float) x.getAnimatedValue();
                v.setAlpha(t);
                v.setTranslationY(dpf(14) * (1f - t));
            });
            a.start();
        }
    }

    /** Default control for the current setup step. */
    private View setupDefaultFocus() {
        if (setupStep == 1) return getStartedBtn;
        if (setupStep == 3) return startPlayingBtn;
        return permRows[Math.max(0, Math.min(3, permIndex))];
    }

    /**
     * Focus a setup control after layout. requestFocus() during onCreate
     * (window not attached yet) or in the same frame the overlay becomes
     * visible can silently fail, leaving the setup touch-only.
     */
    private void focusSetupControl(View target) {
        if (target == null) return;
        selectedSetupView = target;
        final int selGen = ++setupSelectionGen;
        final int transGen = setupTransitionGen;
        target.post(() -> {
            if (!setupVisible || selGen != setupSelectionGen
                    || transGen != setupTransitionGen
                    || selectedSetupView != target) return;
            target.requestFocus();
            if (!setupRingHeld && setupRing != null) {
                Object tag = target.getTag();
                setupRing.moveTo(target,
                        tag instanceof Float ? (Float) tag : 14f);
            }
        });
    }

    /** Setup ring held during overlay/cascade; snap to current
     *  selection only when the matching transition settles. */
    private void scheduleSetupRingLanding(int transGen, long delayMs) {
        handler.postDelayed(() -> {
            if (!setupVisible || transGen != setupTransitionGen) return;
            setupRingHeld = false;
            View target = selectedSetupView != null
                    ? selectedSetupView : setupDefaultFocus();
            if (target != null && setupRing != null) {
                selectedSetupView = target;
                Object tag = target.getTag();
                setupRing.moveTo(target,
                        tag instanceof Float ? (Float) tag : 14f);
            }
            recordInput("type=sheet-transition phase=setup-end gen="
                    + transGen + " step=" + setupStep
                    + " target=" + viewLabel(target)
                    + " ring=" + (setupRing != null
                            ? setupRing.describe() : "none"));
        }, delayMs);
    }

    private boolean isSetupControl(View v) {
        if (v == null || !isInSetup(v)) return false;
        if (v == getStartedBtn || v == startPlayingBtn
                || v == setupBackBtn || v == continueBtn) return true;
        for (LinearLayout row : permRows) if (v == row) return true;
        return false;
    }

    /**
     * Explicit setup gamepad handling. Setup controls are clickable
     * LinearLayouts: Android turns DPAD_CENTER/ENTER into a click on
     * them, but NOT BUTTON_A (the Portal's A button), and with the main
     * layer GONE geometric focus search has nothing reliable to start
     * from. So A/center activates the focused setup control and the
     * D-pad walks an explicit chain per step.
     */
    private boolean handleSetupKey(int code) {
        View f = selectedSetupView;
        if (!isSetupControl(f)) f = getCurrentFocus();
        if (!isSetupControl(f)) f = setupDefaultFocus();
        switch (code) {
            case KeyEvent.KEYCODE_BUTTON_A:
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
                if (f != null) {
                    recordInput("type=activate page=" + inputPageLabel()
                            + " selected=" + viewLabel(selectedSetupView)
                            + " activated=" + viewLabel(f)
                            + " androidFocus=" + viewLabel(getCurrentFocus())
                            + " focusMismatch="
                            + (getCurrentFocus() != selectedSetupView)
                            + " mismatch=" + (f != selectedSetupView));
                    selectedSetupView = f;
                    if (getCurrentFocus() != f) f.requestFocus();
                    f.performClick();
                }
                return true;
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_DOWN:
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_DPAD_RIGHT:
                focusSetupControl(setupNeighbor(f, code));
                return true;
            default:
                return false;
        }
    }

    private View setupNeighbor(View f, int code) {
        boolean down = code == KeyEvent.KEYCODE_DPAD_DOWN;
        boolean up = code == KeyEvent.KEYCODE_DPAD_UP;
        boolean right = code == KeyEvent.KEYCODE_DPAD_RIGHT;
        if (setupStep != 2) return setupDefaultFocus(); // one control
        // One permission on screen: row <-> Back/Next footer only.
        if (f == permRows[permIndex]) {
            if (down || right) return continueBtn;
            if (up) return setupBackBtn;
            return setupBackBtn;
        }
        if (f == setupBackBtn) {
            if (right || down) return continueBtn;
            if (up) return permRows[permIndex];
            return setupBackBtn;
        }
        if (code == KeyEvent.KEYCODE_DPAD_LEFT) return setupBackBtn;
        if (up) return permRows[permIndex];
        return continueBtn;
    }

    /** Show exactly one permission decision; ring lands on its row. */
    private void showPermIndex(int index) {
        permIndex = Math.max(0, Math.min(3, index));
        refreshSetupPermissions(false);
        if (setupVisible && setupStep == 2) {
            if (!reducedMotion) {
                // Ring held while the permission row rises; landing
                // below shows it only in controller mode (moveTo gate).
                setupRingHeld = true;
                if (setupRing != null) setupRing.hold();
                final int transGen = setupTransitionGen;
                handler.postDelayed(() -> {
                    if (!setupVisible || setupStep != 2
                            || transGen != setupTransitionGen) return;
                    setupRingHeld = false;
                    View target = selectedSetupView != null
                            ? selectedSetupView : permRows[permIndex];
                    if (target != null && setupRing != null) {
                        Object tag = target.getTag();
                        setupRing.moveTo(target,
                                tag instanceof Float ? (Float) tag : 14f);
                    }
                }, 340);
            }
            focusSetupControl(permRows[permIndex]);
            if (!reducedMotion && permRows[permIndex] != null) {
                View row = permRows[permIndex];
                row.setAlpha(0f); row.setTranslationY(dpf(12));
                row.animate().alpha(1f).translationY(0f)
                        .setDuration(320).setInterpolator(EASE).start();
            }
        }
    }

    private void showSetup(boolean replay) {
        // Every ring held invisible through overlay fade + cascade;
        // setup ring then snaps onto Get started, no float/glide.
        final int transGen = ++setupTransitionGen;
        sheetTransitionGen++;
        settingsPageGen++;
        setupRingHeld = !reducedMotion;
        if (focusRing != null) focusRing.hold();
        if (sheetRing != null) sheetRing.hold();
        if (setupRing != null) setupRing.hold();
        recordInput("type=sheet-transition phase=setup-start gen="
                + transGen + " ring=hidden alpha=0 visibility=gone");
        // Main layer fully gone under setup: no main ring, no main
        // scrollbar, no main D-pad/stick focus bleeding through.
        blockMainInput(true);
        if (mainContent != null) mainContent.setVisibility(View.GONE);
        if (settingsSheet != null) settingsSheet.setVisibility(View.INVISIBLE);
        if (themeSheet != null) themeSheet.setVisibility(View.INVISIBLE);
        if (aboutSheet != null) aboutSheet.setVisibility(View.INVISIBLE);
            if (updateSheet != null) updateSheet.setVisibility(View.INVISIBLE);
            if (shieldSheet != null) shieldSheet.setVisibility(View.INVISIBLE);
        if (settingsScrim != null) settingsScrim.setVisibility(View.GONE);
        sheetOpen = false;
        sheetAnimating = false;
        sheetSwitchPending = false;
        activeSheet = null;
        disableScrollBars(root);
        setupReplay = replay;
        setupVisible = true;
        setupStep = 1;
        for (int i = 0; i < 3; i++) {
            setupSteps[i].setVisibility(i == 0 ? View.VISIBLE : View.INVISIBLE);
            setupSteps[i].setAlpha(1f);
            setupSteps[i].setTranslationY(0f);
        }
        updateSetupDots();
        refreshSetupPermissions(false);
        setupOverlay.setAlpha(reducedMotion ? 1f : 0f);
        setupOverlay.setVisibility(View.VISIBLE);
        if (!reducedMotion) {
            ValueAnimator a = anim(380);
            a.setFloatValues(0f, 1f);
            a.addUpdateListener(x -> setupOverlay.setAlpha((float) x.getAnimatedValue()));
            a.start();
            cascadeSetupStep(setupSteps[0]);
        }
        setupGauge.sweep();
        focusSetupControl(getStartedBtn);
        scheduleSetupRingLanding(transGen, reducedMotion ? 0 : 750);
    }

    private void goSetupStep(int step) {
        if (step == setupStep || step < 1 || step > 3) return;
        final int transGen = ++setupTransitionGen;
        setupRingHeld = !reducedMotion;
        if (setupRing != null) setupRing.hold();
        recordInput("type=sheet-transition phase=setup-step-start gen="
                + transGen + " to=" + step
                + " ring=hidden alpha=0 visibility=gone");
        final LinearLayout from = setupSteps[setupStep - 1];
        final LinearLayout to = setupSteps[step - 1];
        setupStep = step;
        updateSetupDots();
        // Prepare incoming state BEFORE it becomes visible (no flash,
        // no content-below-then-rise hiccup): both steps share the same
        // fixed bounds in the stack, nothing resizes.
        to.setAlpha(reducedMotion ? 1f : 0f);
        to.setTranslationY(reducedMotion ? 0f : dpf(12));
        to.setVisibility(View.VISIBLE);
        if (reducedMotion) {
            from.setVisibility(View.INVISIBLE);
            to.setAlpha(1f);
            to.setTranslationY(0f);
        } else {
            ValueAnimator out = anim(220);
            out.setFloatValues(1f, 0f);
            out.addUpdateListener(x -> from.setAlpha((float) x.getAnimatedValue()));
            out.addListener(new AnimatorListenerAdapter() {
                @Override public void onAnimationEnd(Animator animation) {
                    from.setVisibility(View.INVISIBLE);
                    from.setAlpha(1f);
                }
            });
            out.start();
            ValueAnimator in = anim(380);
            in.setFloatValues(0f, 1f);
            in.addUpdateListener(x -> {
                float t = (float) x.getAnimatedValue();
                to.setAlpha(t);
                to.setTranslationY(dpf(12) * (1f - t));
            });
            in.start();
            // Permissions step is one centered column; cascade its rows.
            if (step == 2 && to.getChildCount() > 0
                    && to.getChildAt(0) instanceof LinearLayout) {
                cascadeSetupStep((LinearLayout) to.getChildAt(0));
            } else {
                cascadeSetupStep(to);
            }
        }
        if (step == 1) {
            setupGauge.sweep();
            focusSetupControl(getStartedBtn);
        } else if (step == 2) {
            refreshSetupPermissions(true);
            handler.removeCallbacks(setupPoll);
            handler.postDelayed(setupPoll, 1000);
            int focus = 0;
            while (focus < 4 && permState[focus]) focus++;
            permIndex = focus < 4 ? focus : 3;
            refreshSetupPermissions(false);
            focusSetupControl(permRows[permIndex]);
        } else {
            if (!reducedMotion) {
                setupReadyCheck.setScaleX(0.5f);
                setupReadyCheck.setScaleY(0.5f);
                ValueAnimator pop = anim(520);
                pop.setInterpolator(POP);
                pop.setFloatValues(0.5f, 1f);
                pop.addUpdateListener(x -> {
                    float t = (float) x.getAnimatedValue();
                    setupReadyCheck.setScaleX(t);
                    setupReadyCheck.setScaleY(t);
                });
                pop.start();
            }
            focusSetupControl(startPlayingBtn);
        }
        scheduleSetupRingLanding(transGen, reducedMotion ? 0 : 750);
    }

    private boolean[] currentSetupPermissions() {
        boolean notif = Build.VERSION.SDK_INT < 33
                || checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                        == PackageManager.PERMISSION_GRANTED;
        return new boolean[]{
                QuickPanel.hasOverlay(this),
                QuickPanel.hasAccessibility(this),
                QuickPanel.hasWriteSettings(this),
                notif};
    }

    private static final String[] PERM_UNLOCKS = {
            "Unlocks: the M1/M2 quick panel over your game.",
            "Unlocks: M1/M2 and L3+R3 panel buttons.",
            "Unlocks: the brightness slider in the panel. Optional.",
            "Unlocks: active mode notification with Restore Stock. Optional."};

    private void refreshSetupPermissions(boolean animate) {
        if (permCounter == null) return;
        boolean[] now = currentSetupPermissions();
        int ready = 0;
        for (int i = 0; i < 4; i++) {
            if (now[i]) ready++;
            if (permRows[i] != null)
                permRows[i].setVisibility(i == permIndex
                        ? View.VISIBLE : View.GONE);
            permRows[i].setBackground(now[i]
                    ? glass(18, Theme.withAlpha(Theme.accent(), 110), 1f,
                            Theme.withAlpha(Theme.blend(Theme.card(), Theme.accent(), 0.35f), 70), Theme.withAlpha(Theme.blend(Theme.bgBottom(), Theme.accent2(), 0.30f), 55))
                    : glass(18, Theme.withAlpha(Theme.cardLine(), 70), 1f,
                            Theme.withAlpha(Theme.card(), 120), Theme.withAlpha(Theme.bgBottom(), 100)));
            permChecks[i].setGranted(now[i], animate);
            permState[i] = now[i];
        }
        for (int i = 0; i < 4; i++) {
            if (permDots[i] == null) continue;
            GradientDrawable d = new GradientDrawable();
            d.setCornerRadius(dpf(99));
            d.setColor(now[i] ? Theme.accent()
                    : i == permIndex ? Theme.accent2() : Theme.cardLine());
            permDots[i].setBackground(d);
        }
        if (permPreview != null)
            permPreview.setText(PERM_UNLOCKS[permIndex]
                    + (now[permIndex] ? "  Ready." : ""));
        permCounter.setText("Permission " + (permIndex + 1) + " of 4 · "
                + ready + " ready");
        boolean core = now[0] && now[1];
        continueBtn.setAlpha(permIndex < 3 || core ? 1f : 0.35f);
        continueLabel.setText(permIndex < 3
                ? (now[permIndex] ? "Next" : "Skip for now")
                : core && ready < 4 ? "Continue anyway" : "Continue");
        // Live check just passed for the shown permission: morph to
        // check (CheckCircleView), then move to the next decision.
        boolean justGranted = animate && setupVisible && setupStep == 2
                && now[permIndex] && !permPrevState[permIndex]
                && permIndex < 3;
        System.arraycopy(now, 0, permPrevState, 0, 4);
        if (justGranted) {
            final int grantedIndex = permIndex;
            handler.postDelayed(() -> {
                if (setupVisible && setupStep == 2
                        && permIndex == grantedIndex)
                    showPermIndex(grantedIndex + 1);
            }, reducedMotion ? 0 : 700);
        }
    }

    private void openSetupPermission(int index) {
        try {
            switch (index) {
                case 0:
                    openOverlaySettings();
                    break;
                case 1:
                    openAccessibilitySettings();
                    break;
                case 2:
                    startActivity(new Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS,
                            Uri.parse("package:" + getPackageName())));
                    break;
                default:
                    if (Build.VERSION.SDK_INT >= 33
                            && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                                    != PackageManager.PERMISSION_GRANTED) {
                        requestPermissions(new String[]{
                                Manifest.permission.POST_NOTIFICATIONS}, 8);
                    } else {
                        Intent i = new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS);
                        i.putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName());
                        startActivity(i);
                    }
                    break;
            }
        } catch (Exception e) {
            Toast.makeText(this, "Open Android Settings > Apps > ColdTune "
                    + "to grant this permission.", Toast.LENGTH_LONG).show();
        }
    }

    @Override public void onRequestPermissionsResult(int requestCode,
            String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (setupVisible) refreshSetupPermissions(true);
    }

    private void finishSetup() {
        final int transGen = ++setupTransitionGen;
        setupRingHeld = true;
        if (setupRing != null) setupRing.hold();
        if (focusRing != null) focusRing.hold();
        recordInput("type=sheet-transition phase=setup-finish-start gen="
                + transGen + " ring=hidden alpha=0 visibility=gone");
        getSharedPreferences("coldtune_ui", MODE_PRIVATE).edit()
                .putBoolean("setupDone", true).apply();
        if (QuickPanel.ready(this)) {
            QuickPanel.setEnabled(this, true);
            try { ColdTuneService.refresh(this); } catch (Exception ignored) { }
        }
        handler.removeCallbacks(setupPoll);
        setupVisible = false;
        refreshQuickPanelRows();
        Runnable done = () -> {
            if (transGen != setupTransitionGen) return;
            setupOverlay.setVisibility(View.GONE);
            setupOverlay.setAlpha(1f);
            setupRingHeld = false;
            if (setupRing != null) setupRing.hold();
            if (sheetRing != null) sheetRing.hold();
            if (mainContent != null) mainContent.setVisibility(View.VISIBLE);
            blockMainInput(false);
            // Main ring snaps onto the selected mode row, no float.
            if (focusRing != null) focusRing.hold();
            selectedMainView = modeRows[selectedMode];
            modeRows[selectedMode].requestFocus();
            Object tag = modeRows[selectedMode].getTag();
            if (focusRing != null) focusRing.moveTo(
                    modeRows[selectedMode],
                    tag instanceof Float ? (Float) tag : 14f);
            recordInput("type=sheet-transition phase=setup-finish-end gen="
                    + transGen + " target="
                    + viewLabel(modeRows[selectedMode])
                    + " ring=" + (focusRing != null
                            ? focusRing.describe() : "none"));
        };
        if (reducedMotion) {
            done.run();
        } else {
            ValueAnimator a = anim(340);
            a.setFloatValues(1f, 0f);
            a.addUpdateListener(x -> setupOverlay.setAlpha((float) x.getAnimatedValue()));
            a.addListener(new AnimatorListenerAdapter() {
                @Override public void onAnimationEnd(Animator animation) { done.run(); }
            });
            a.start();
        }
    }

}
