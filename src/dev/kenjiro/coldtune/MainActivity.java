package dev.kenjiro.coldtune;

import android.Manifest;
import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.StatusBarManager;
import android.content.ClipData;
import android.content.ComponentName;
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
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.ForegroundColorSpan;
import android.util.TypedValue;
import android.view.FocusFinder;
import android.view.Gravity;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.PathInterpolator;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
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
            "Finds the coldest step for your FPS target"};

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
    private final LinearLayout[] modeRows = new LinearLayout[5];
    private final Icons.IconView[] checkViews = new Icons.IconView[5];
    private final Icons.IconView[] modeIconViews = new Icons.IconView[5];
    private TextView autoSubView;
    private TextView autoTargetValue;
    private ShineButton applyBtn;
    private LinearLayout settingsSheet;  // gear settings panel
    private LinearLayout themeSheet;     // theme picker sheet
    private LinearLayout aboutSheet;     // premium About sheet
    private LinearLayout updateSheet;    // built-in updater sheet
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
    private Button aboutCloseBtn;
    private final LinearLayout[] themeCards = new LinearLayout[5];
    private TextView matchLedToggleValue;
    private View settingsScrim;          // tap outside the sheet to close
    private LinearLayout activeSheet;    // settings panel while open
    private View sheetOpener;            // morph origin / focus return
    private Button settingsCloseBtn;
    private TextView animToggleValue;
    private TextView wattsToggleValue;
    private TextView bootToggleValue;
    private TextView guardToggleValue;
    private TextView guardRowSubtitle;
    private TextView fpsHudToggleValue;
    private TextView quickToggleValue;
    private TextView quickRowSubtitle;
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
    private int lastStickDirection;
    private long lastStickMoveMs;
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
            if (tickCount % 4 == 0 && sheetOpen) refreshCacheGuardRow();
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
                    || p == updateSheet) return true;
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

    private void realignActiveRing() {
        if (sheetAnimating) return;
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

    /** Route a D-pad direction inside the active sheet only. */
    private void moveSheetFocus(int direction) {
        if (activeSheet == null) return;
        View current = getCurrentFocus();
        if (!isInActiveSheet(current)) {
            View def = sheetDefaultFocus();
            if (def != null) def.requestFocus();
            return;
        }
        View next = FocusFinder.getInstance()
                .findNextFocus(activeSheet, current, direction);
        if (next != null && isInActiveSheet(next)) next.requestFocus();
        // Edge of sheet: stay put, never escape to the main layer.
    }

    /** No Android default focus rectangle, ever: our gliding ring is the focus. */
    private void makeFocusable(View v, float cornerRadiusDp) {
        v.setFocusable(true);
        v.setClickable(true);
        v.setDefaultFocusHighlightEnabled(false);
        v.setStateListAnimator(null);
        v.setTag(cornerRadiusDp);
        v.setOnFocusChangeListener((view, hasFocus) -> {
            if (!hasFocus) return;
            // Each layer drives only its own ring: setup controls the
            // setup ring, sheet controls the sheet ring, main controls
            // the main ring. The main ring must never move under (or
            // over) setup or any sheet (Kenjiro's Portal photos), and
            // main D-pad focus is ignored while a sheet is open.
            if (isInSetup(view)) {
                if (setupVisible && setupRing != null) {
                    setupRing.moveTo(view, cornerRadiusDp);
                }
            } else if (isInSheet(view)) {
                if ((sheetOpen || sheetAnimating) && sheetRing != null) {
                    sheetRing.moveTo(view, cornerRadiusDp);
                }
            } else if (!setupVisible && !sheetOpen && !sheetAnimating
                    && focusRing != null) {
                focusRing.moveTo(view, cornerRadiusDp);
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
        private final Paint glow = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);

        FocusRingView(Context c) {
            super(c);
            setClickable(false);
            setFocusable(false);
            glow.setStyle(Paint.Style.STROKE);
            glow.setColor(Theme.withAlpha(Theme.accent(), 90));
            stroke.setStyle(Paint.Style.STROKE);
            stroke.setColor(Theme.accent());
        }

        /** Forget previous bounds: next moveTo snaps, never glides across screens. */
        void reset() {
            if (moveAnim != null) moveAnim.cancel();
            moveAnim = null;
            target = null;
            hasRect = false;
            setVisibility(View.INVISIBLE);
        }

        void moveTo(View view, float cornerRadiusDp) {
            target = view;
            view.post(() -> {
                if (target != view || !view.isShown()) return;
                if (view.getWidth() <= 0 || view.getHeight() <= 0) {
                    // Not laid out yet: retry next frame instead of
                    // latching onto wrong (stretched) bounds.
                    view.post(() -> { if (target == view) moveTo(view, cornerRadiusDp); });
                    return;
                }
                RectF dest = boundsInRoot(view);
                float destRadius = dpf(cornerRadiusDp);
                float inset = dpf(1.5f);
                dest.inset(-inset, -inset);
                destRadius += inset;
                if (!hasRect || reducedMotion) {
                    if (moveAnim != null) moveAnim.cancel();
                    rect.set(dest);
                    radius = destRadius;
                    hasRect = true;
                    setVisibility(View.VISIBLE);
                    invalidate();
                    return;
                }
                if (moveAnim != null) moveAnim.cancel(); // retarget from current rect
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
                    @Override public void onAnimationEnd(Animator animation) { snapTo(view); }
                    @Override public void onAnimationCancel(Animator animation) { snapTo(view); }
                });
                setVisibility(View.VISIBLE);
                moveAnim.start();
            });
        }

        private void snapTo(View view) {
            if (target != view || !view.isShown()
                    || view.getWidth() <= 0 || view.getHeight() <= 0) return;
            RectF dest = boundsInRoot(view);
            float inset = dpf(1.5f);
            dest.inset(-inset, -inset);
            rect.set(dest);
            Object tag = view.getTag();
            radius = dpf(tag instanceof Float ? (Float) tag : 16f) + inset;
            hasRect = true;
            invalidate();
        }

        /** Snap back onto the current target after layout changes (no glide). */
        void realign() {
            // Only the topmost layer's ring may (re)appear: a main-ring
            // realign while a sheet/setup is open was the bleed in
            // Kenjiro's photo (ring pill on the sheet's right edge).
            if (this != activeRing()) return;
            if (target == null || !target.isShown() || sheetAnimating) return;
            RectF dest = boundsInRoot(target);
            float inset = dpf(1.5f);
            dest.inset(-inset, -inset);
            rect.set(dest);
            Object tag = target.getTag();
            radius = dpf(tag instanceof Float ? (Float) tag : 16f) + inset;
            hasRect = true;
            setVisibility(View.VISIBLE);
            invalidate();
        }

        void hide() {
            // Forget the target too: a retained target let a later
            // realign() resurrect this ring over another layer.
            if (moveAnim != null) moveAnim.cancel();
            moveAnim = null;
            target = null;
            hasRect = false;
            setVisibility(View.INVISIBLE);
        }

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
            if (!hasRect) return;
            glow.setStrokeWidth(dpf(7f));
            canvas.drawRoundRect(rect, radius, radius, glow);
            stroke.setStrokeWidth(dpf(2.4f));
            canvas.drawRoundRect(rect, radius, radius, stroke);
        }
    }

    // ---------- live bar ----------

    static class BarView extends View {
        float fillFrac = 0f;
        float capFrac = 1f;
        int colorStart = Theme.accent();
        int colorEnd = Theme.accent2();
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
            fill.setShader(new LinearGradient(0, 0, Math.max(fw, 1f), 0,
                    colorStart, colorEnd, Shader.TileMode.CLAMP));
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
        content.setOrientation(LinearLayout.HORIZONTAL);
        content.setPadding(dp(26), dp(18), dp(26), dp(16));
        content.setClipChildren(false);
        content.setClipToPadding(false);
        root.addView(content, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        content.addView(buildLeftColumn(), new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.MATCH_PARENT, 1.15f));
        LinearLayout.LayoutParams rightLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        rightLp.leftMargin = dp(26);
        content.addView(buildRightColumn(), rightLp);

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
        FrameLayout.LayoutParams settingsLp = new FrameLayout.LayoutParams(dp(470),
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.START);
        settingsLp.topMargin = dp(14);
        settingsLp.leftMargin = dp(18);
        settingsSheet.setVisibility(View.INVISIBLE);
        root.addView(settingsSheet, settingsLp);

        buildThemeSheet();
        FrameLayout.LayoutParams themeLp = new FrameLayout.LayoutParams(dp(470),
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.START);
        themeLp.topMargin = dp(14);
        themeLp.leftMargin = dp(18);
        themeSheet.setVisibility(View.INVISIBLE);
        root.addView(themeSheet, themeLp);

        buildAboutSheet();
        FrameLayout.LayoutParams aboutLp = new FrameLayout.LayoutParams(dp(740),
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        aboutLp.topMargin = dp(14);
        aboutSheet.setVisibility(View.INVISIBLE);
        root.addView(aboutSheet, aboutLp);

        buildUpdateSheet();
        FrameLayout.LayoutParams updateLp = new FrameLayout.LayoutParams(dp(640),
                ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        updateLp.topMargin = dp(14);
        updateSheet.setVisibility(View.INVISIBLE);
        root.addView(updateSheet, updateLp);

        buildSetupOverlay();
        root.addView(setupOverlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // One ring layer per UI layer, stacked main < sheet < setup.
        // Only the topmost layer's ring may draw (activeRing()).
        focusRing = new FocusRingView(this);
        focusRing.setVisibility(View.INVISIBLE);
        root.addView(focusRing, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        sheetRing = new FocusRingView(this);
        sheetRing.setVisibility(View.INVISIBLE);
        root.addView(sheetRing, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        setupRing = new FocusRingView(this);
        setupRing.setVisibility(View.INVISIBLE);
        root.addView(setupRing, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        root.getViewTreeObserver().addOnGlobalLayoutListener(this::realignActiveRing);

        disableScrollBars(root);
        setContentView(root);
        refreshDetection(true);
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
            if (uiPrefs.getBoolean("reopenThemePicker", false)) {
                uiPrefs.edit().remove("reopenThemePicker").apply();
                handler.postDelayed(() -> openPanel(themeSheet, gearBtn), 350);
            }
        }
    }

    private LinearLayout buildLeftColumn() {
        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        TextView logo = text("ColdTune", 21, Theme.text(), true);
        top.addView(logo, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        FrameLayout gear = new FrameLayout(this);
        gear.setContentDescription("Settings");
        gear.setBackground(glass(24, Theme.withAlpha(Theme.accent(), 90), 1f,
                Color.argb(46, 255, 255, 255), Color.argb(20, 255, 255, 255)));
        Icons.IconView gearIcon = new Icons.IconView(this, Icons.GEAR, Theme.text());
        FrameLayout.LayoutParams gearIconLp = new FrameLayout.LayoutParams(dp(26), dp(26));
        gearIconLp.gravity = Gravity.CENTER;
        gear.addView(gearIcon, gearIconLp);
        makeFocusable(gear, 24f);
        gear.setOnClickListener(v -> togglePanel(settingsSheet, gearBtn));
        gearBtn = gear;
        top.addView(gear, new LinearLayout.LayoutParams(dp(46), dp(46)));
        left.addView(top, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48)));

        feedCard = buildFeedCard();
        LinearLayout.LayoutParams feedLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        feedLp.topMargin = dp(12);
        left.addView(feedCard, feedLp);

        LinearLayout chipRow = new LinearLayout(this);
        chipRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams chipRowLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        chipRowLp.topMargin = dp(12);
        chipRowLp.bottomMargin = dp(8);
        for (int i = 0; i < 3; i++) {
            chips[i] = text("—", 14, Theme.text(), true);
            chips[i].setBackground(glass(99, Color.argb(72, 255, 255, 255), 1f,
                    Color.argb(46, 255, 255, 255), Color.argb(20, 255, 255, 255)));
            chips[i].setPadding(dp(14), dp(8), dp(14), dp(8));
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (i > 0) clp.leftMargin = dp(8);
            chipRow.addView(chips[i], clp);
        }
        left.addView(chipRow, chipRowLp);
        chips[1].setVisibility(showWattsPref ? View.VISIBLE : View.GONE);

        left.addView(text("No root · Only lowers limits", 12, Theme.muted(), false),
                new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(18)));
        return left;
    }

    private LinearLayout buildRightColumn() {
        LinearLayout right = new LinearLayout(this);
        right.setOrientation(LinearLayout.VERTICAL);
        right.setGravity(Gravity.CENTER_VERTICAL);
        // Horizontal inset so the selected row's scale + glow + focus ring
        // fit inside the column instead of clipping on both sides.
        right.setPadding(dp(10), 0, dp(10), 0);
        right.setClipChildren(false);
        right.setClipToPadding(false);

        // Mode named once, small, above the rows (no hero repetition).
        activeLine = text("ACTIVE MODE · Balanced", 13,
                Theme.accent2(), true);
        activeLine.setLetterSpacing(0.10f);
        right.addView(activeLine, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(24)));

        statusLine = text("", 13, Theme.accent(), true);
        statusLine.setSingleLine(false);
        statusLine.setMaxLines(2);
        LinearLayout.LayoutParams statusLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(34));
        statusLp.bottomMargin = dp(6);
        right.addView(statusLine, statusLp);

        int[] order = {0, 1, 2, TuneEngine.MODE_AUTO, TuneEngine.MODE_STOCK};
        for (int i = 0; i < order.length; i++) {
            LinearLayout row = buildModeRow(order[i]);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(54));
            if (i > 0) lp.topMargin = dp(8);
            right.addView(row, lp);
        }
        applyBtn = new ShineButton(this);
        stylePillButton(applyBtn, 16);
        makeFocusable(applyBtn, 28f);
        applyBtn.setOnClickListener(v -> applySelectedDirect());
        LinearLayout.LayoutParams applyLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(50));
        applyLp.topMargin = dp(10);
        right.addView(applyBtn, applyLp);
        return right;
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
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(16), dp(10), dp(16), dp(10));
        makeFocusable(row, 32f); // pill row
        row.setOnClickListener(v -> selectMode(mode, true));

        FrameLayout iconBox = new FrameLayout(this);
        iconBox.setBackground(glass(22, 0, 0,
                Color.argb(40, 255, 255, 255), Color.argb(26, 255, 255, 255)));
        Icons.IconView icon = new Icons.IconView(this,
                Icons.MODE_ICON_TYPES[mode], Theme.muted());
        FrameLayout.LayoutParams iconLp = new FrameLayout.LayoutParams(dp(28), dp(28));
        iconLp.gravity = Gravity.CENTER;
        iconBox.addView(icon, iconLp);
        modeIconViews[mode] = icon;
        row.addView(iconBox, new LinearLayout.LayoutParams(dp(44), dp(44)));

        LinearLayout labels = new LinearLayout(this);
        labels.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams labelsLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        labelsLp.leftMargin = dp(14);
        labels.addView(text(ModeController.modeName(mode), 18, Theme.text(), true));
        TextView sub = text(mode == TuneEngine.MODE_AUTO
                ? "Target " + AutoFps.target(this)
                        + " FPS · long-press changes target"
                : MODE_SUBS[mode], 12, Theme.muted(), false);
        if (mode == TuneEngine.MODE_AUTO) {
            autoSubView = sub;
            row.setOnLongClickListener(v -> {
                int t = AutoFps.cycleTarget(this);
                refreshAutoTexts();
                Toast.makeText(this, "Auto target: " + t + " FPS",
                        Toast.LENGTH_SHORT).show();
                return true;
            });
        }
        labels.addView(sub);
        row.addView(labels, labelsLp);

        Icons.IconView check = new Icons.IconView(this, Icons.CHECK, Theme.accent());
        check.setVisibility(View.INVISIBLE);
        row.addView(check, new LinearLayout.LayoutParams(dp(26), dp(26)));
        checkViews[mode] = check;
        modeRows[mode] = row;
        return row;
    }

    /** Permanent left live feed: title + 4 bars, no panel, no buttons. */
    private LinearLayout buildFeedCard() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setPadding(dp(20), dp(16), dp(20), dp(16));
        card.setBackground(glass(26, Theme.withAlpha(Theme.accent(), 90), 1f,
                Theme.withAlpha(Theme.card(), 215), Theme.withAlpha(Theme.bgBottom(), 200)));

        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        titleRow.addView(text("Live speeds", 16, Theme.text(), true),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        LinearLayout liveRow = new LinearLayout(this);
        liveRow.setOrientation(LinearLayout.HORIZONTAL);
        liveRow.setGravity(Gravity.CENTER_VERTICAL);
        liveRow.addView(new Icons.IconView(this, Icons.DOT, Theme.accent()),
                new LinearLayout.LayoutParams(dp(10), dp(10)));
        TextView liveText = text(" LIVE", 12, Theme.accent(), true);
        liveRow.addView(liveText);
        titleRow.addView(liveRow);
        card.addView(titleRow);

        String[] clusters = TuneEngine.clusterNames();
        String[] barLabels = new String[]{"", "", "", "GPU"};
        for (int i = 0; i < Math.min(3, clusters.length); i++) barLabels[i] = clusters[i];
        for (int i = 0; i < 4; i++) {
            BarRow row = new BarRow();
            row.policyIndex = i;
            LinearLayout line = new LinearLayout(this);
            line.setOrientation(LinearLayout.HORIZONTAL);
            line.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams lineLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(40));
            lineLp.topMargin = dp(6);
            line.addView(text(barLabels[i], 13, Theme.muted(), true),
                    new LinearLayout.LayoutParams(dp(104), ViewGroup.LayoutParams.WRAP_CONTENT));
            row.bar = new BarView(this);
            // Aurora: every bar (GPU too) runs green -> cyan.
            LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams(0, dp(12), 1f);
            barLp.leftMargin = dp(10);
            barLp.rightMargin = dp(10);
            line.addView(row.bar, barLp);
            row.value = text("…", 13, Theme.text(), true);
            row.value.setGravity(Gravity.END);
            line.addView(row.value, new LinearLayout.LayoutParams(dp(126),
                    ViewGroup.LayoutParams.WRAP_CONTENT));
            row.line = line;
            if (i < 3 && i >= TuneEngine.policyCount()) line.setVisibility(View.GONE);
            card.addView(line, lineLp);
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
        foreground = true;
        // ColdTune is in front now: a game left behind is no longer
        // the current foreground, so Clear RAM may close it.
        QuickPanelService.noteCurrentTop(getPackageName());
        // App resume is a revival path: if LMK killed the survival
        // service while playing, restart it now that we are front.
        if (ColdTuneService.panelSurvival(this)
                || CacheGuard.isEnabled(this)) {
            try { ColdTuneService.refresh(this); } catch (Exception ignored) { }
        }
        refreshQuickPanelRows(); // permission status after system settings
        refreshUpdateRows();
        maybeAutoCheckUpdates();
        refreshCacheGuardRow(); // drop stats after playing
        refreshFpsHudRow(); // HUD may have been toggled in panel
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
                focusSetupControl(setupDefaultFocus());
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
        foreground = false;
        handler.removeCallbacks(ticker);
        handler.removeCallbacks(setupPoll);
        for (ValueAnimator a : new ArrayList<>(running)) a.cancel();
        if (sheetOpen || sheetAnimating) {
            sheetOpen = false;
            sheetAnimating = false;
            sheetSwitchPending = false;
            activeSheet = null;
            if (settingsSheet != null) settingsSheet.setVisibility(View.INVISIBLE);
            if (themeSheet != null) themeSheet.setVisibility(View.INVISIBLE);
            if (aboutSheet != null) aboutSheet.setVisibility(View.INVISIBLE);
            if (updateSheet != null) updateSheet.setVisibility(View.INVISIBLE);
            settingsScrim.setVisibility(View.GONE);
            gearBtn.setRotation(0f);
            if (sheetRing != null) sheetRing.reset();
            if (focusRing != null) focusRing.reset();
            blockMainInput(false);
        }
        super.onPause();
    }

    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        int code = event.getKeyCode();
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
                    if (setupStep > 1) goSetupStep(setupStep - 1);
                    else if (setupReplay) finishSetup();
                    else finish();
                }
                return true;
            }
            if (dpad) return handleSetupKey(code);
            if (activate) return first && handleSetupKey(code) || true;
            return gamepadButton;
        }
        if (sheetOpen || sheetAnimating) {
            if (!down) return dpad || activate || gamepadButton
                    || code == KeyEvent.KEYCODE_BACK;
            if (code == KeyEvent.KEYCODE_BUTTON_B
                    || code == KeyEvent.KEYCODE_BACK) {
                if (first) closePanel();
                return true;
            }
            if (sheetAnimating) return dpad || activate || gamepadButton;
            if (dpad) {
                moveSheetFocus(code == KeyEvent.KEYCODE_DPAD_UP ? View.FOCUS_UP
                        : code == KeyEvent.KEYCODE_DPAD_DOWN ? View.FOCUS_DOWN
                        : code == KeyEvent.KEYCODE_DPAD_LEFT ? View.FOCUS_LEFT
                        : View.FOCUS_RIGHT);
                return true;
            }
            if (activate) {
                if (first) {
                    View f = getCurrentFocus();
                    if (!isInActiveSheet(f)) {
                        f = sheetDefaultFocus();
                        if (f != null) f.requestFocus();
                    }
                    if (f != null && f.isClickable()) f.performClick();
                }
                return true;
            }
            return gamepadButton;
        }

        if (down && first) {
            if (code == KeyEvent.KEYCODE_BUTTON_B
                    || code == KeyEvent.KEYCODE_BACK) {
                finish();
                return true;
            }
            if (code == KeyEvent.KEYCODE_BUTTON_A) {
                View f = getCurrentFocus();
                if (f == applyBtn && !busy) {
                    applySelectedDirect();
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
        boolean joystick = (event.getSource() & InputDevice.SOURCE_JOYSTICK)
                == InputDevice.SOURCE_JOYSTICK;
        if (joystick && (setupVisible || sheetOpen || sheetAnimating)) {
            float x = event.getAxisValue(MotionEvent.AXIS_HAT_X)
                    + event.getAxisValue(MotionEvent.AXIS_X);
            float y = event.getAxisValue(MotionEvent.AXIS_HAT_Y)
                    + event.getAxisValue(MotionEvent.AXIS_Y);
            int direction = 0;
            if (Math.abs(x) > 0.55f && Math.abs(x) >= Math.abs(y)) {
                direction = x > 0 ? View.FOCUS_RIGHT : View.FOCUS_LEFT;
            } else if (Math.abs(y) > 0.55f) {
                direction = y > 0 ? View.FOCUS_DOWN : View.FOCUS_UP;
            }
            if (direction == 0) {
                lastStickDirection = 0;
                return true;
            }
            long now = event.getEventTime();
            if (direction == lastStickDirection && now - lastStickMoveMs < 200) {
                return true; // held stick: steady repeat, not a blur
            }
            lastStickDirection = direction;
            lastStickMoveMs = now;
            if (setupVisible) {
                handleSetupKey(direction == View.FOCUS_UP ? KeyEvent.KEYCODE_DPAD_UP
                        : direction == View.FOCUS_DOWN ? KeyEvent.KEYCODE_DPAD_DOWN
                        : direction == View.FOCUS_LEFT ? KeyEvent.KEYCODE_DPAD_LEFT
                        : KeyEvent.KEYCODE_DPAD_RIGHT);
            } else if (!sheetAnimating) {
                moveSheetFocus(direction);
            }
            return true;
        }
        return super.dispatchGenericMotionEvent(event);
    }

    // ---------- entrance ----------

    private void runEntrance() {
        if (entranceDone || reducedMotion) { entranceDone = true; return; }
        entranceDone = true;
        List<View> views = new ArrayList<>();
        views.add(feedCard);
        views.add(activeLine);
        for (LinearLayout r : modeRows) views.add(r);
        views.add(applyBtn);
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
    }

    // ---------- panel: Settings morphs from the gear (only panel) ----------

    private void togglePanel(LinearLayout panel, View opener) {
        if (sheetAnimating) return;
        if (sheetOpen && activeSheet == panel) closePanel();
        else if (sheetOpen) {
            // Sheet-to-sheet switch: main stays blocked/frozen in the
            // gap, its ring never reappears between sheets.
            sheetSwitchPending = true;
            closePanel();
            handler.postDelayed(() -> openPanel(panel, opener), 540);
        }
        else openPanel(panel, opener);
    }

    private void openPanel(final LinearLayout panel, final View opener) {
        refreshQuickPanelRows();
        sheetOpen = true;
        sheetAnimating = true;
        sheetSwitchPending = false;
        activeSheet = panel;
        sheetOpener = opener;
        // Freeze/hide the main layer: ring forgotten, D-pad/stick
        // focus blocked, sheet ring snaps fresh onto its first control.
        blockMainInput(true);
        if (focusRing != null) focusRing.reset();
        if (sheetRing != null) sheetRing.reset();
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
            animatePanel(panel, startScale, 1f, 0f, 1f, 620, () -> {
                panel.setLayerType(View.LAYER_TYPE_NONE, null);
                sheetAnimating = false;
                if (panel == themeSheet) {
                    themeCards[Theme.index()].requestFocus();
                } else if (panel == updateSheet) {
                    refreshUpdateSheet();
                    if (updateActionBtn != null) updateActionBtn.requestFocus();
                } else if (panel == aboutSheet) {
                    if (aboutGauge != null) aboutGauge.sweep();
                    if (aboutCloseBtn != null) aboutCloseBtn.requestFocus();
                } else if (settingsCloseBtn != null) {
                    settingsCloseBtn.requestFocus();
                }
            });
            if (opener == gearBtn) animateGear(180f);
            staggerRows(panel);
        });
    }

    private void closePanel() {
        if (!sheetOpen && !sheetAnimating) return;
        final LinearLayout panel = activeSheet != null ? activeSheet : settingsSheet;
        final View opener = sheetOpener != null ? sheetOpener : gearBtn;
        sheetOpen = false;
        sheetAnimating = true;
        if (sheetRing != null) sheetRing.reset();
        if (focusRing != null) focusRing.reset();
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
            panel.setAlpha(0f);
            panel.setVisibility(View.INVISIBLE);
            panel.setLayerType(View.LAYER_TYPE_NONE, null);
            panel.setScaleX(1f);
            panel.setScaleY(1f);
            panel.setAlpha(1f);
            sheetAnimating = false;
            activeSheet = null;
            if (!sheetSwitchPending) {
                // Fully closed: unfreeze main and snap its ring back
                // coupled onto the selected mode row.
                blockMainInput(false);
                if (focusRing != null) focusRing.reset();
                modeRows[selectedMode].requestFocus();
            }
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
        for (int i = 0; i < panel.getChildCount(); i++) {
            View v = panel.getChildAt(i);
            if (reducedMotion) { v.setAlpha(1f); v.setTranslationY(0f); continue; }
            ValueAnimator a = anim(460);
            a.setStartDelay(90L + i * 60L);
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
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(14), dp(7), dp(14), dp(7));
        row.setBackground(glass(25, Color.argb(48, 255, 255, 255), 1f,
                Color.argb(34, 255, 255, 255), Color.argb(18, 255, 255, 255)));
        makeFocusable(row, 25f);
        row.setOnClickListener(v -> onTap.run());
        LinearLayout labels = new LinearLayout(this);
        labels.setOrientation(LinearLayout.VERTICAL);
        labels.addView(text(title, 15, Theme.text(), true));
        labels.addView(text(subtitle, 12, Theme.muted(), false));
        row.addView(labels, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (valueView != null) row.addView(valueView);
        // 50dp rows: 5 settings rows + texts + close fit the 516dp canvas.
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(50));
        lp.topMargin = dp(6);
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

    private void refreshTogglePills() {
        TextView a = togglePill(animationsPref);
        animToggleValue.setText(a.getText());
        animToggleValue.setTextColor(a.getCurrentTextColor());
        animToggleValue.setBackground(a.getBackground());
        TextView w = togglePill(showWattsPref);
        wattsToggleValue.setText(w.getText());
        wattsToggleValue.setTextColor(w.getCurrentTextColor());
        wattsToggleValue.setBackground(w.getBackground());
        if (bootToggleValue != null) {
            TextView b = togglePill(bootReapplyPref);
            bootToggleValue.setText(b.getText());
            bootToggleValue.setTextColor(b.getCurrentTextColor());
            bootToggleValue.setBackground(b.getBackground());
        }
        refreshQuickPanelRows();
        refreshCacheGuardRow();
        refreshFpsHudRow();
    }

    /** Cache Guard toggle pill + live drop stats in the subtitle. */
    private void refreshCacheGuardRow() {
        if (guardToggleValue == null) return;
        TextView g = togglePill(CacheGuard.isEnabled(this));
        guardToggleValue.setText(g.getText());
        guardToggleValue.setTextColor(g.getCurrentTextColor());
        guardToggleValue.setBackground(g.getBackground());
        if (guardRowSubtitle != null) {
            guardRowSubtitle.setText(CacheGuard.subtitle());
        }
    }

    private void toggleCacheGuard() {
        boolean on = !CacheGuard.isEnabled(this);
        CacheGuard.setEnabled(this, on);
        try { ColdTuneService.refresh(this); } catch (Exception ignored) { }
        refreshCacheGuardRow();
        Toast.makeText(this, on
                ? "Cache Guard on. It frees clean file cache before "
                        + "games run out of memory."
                : "Cache Guard off.",
                Toast.LENGTH_LONG).show();
    }

    private void refreshFpsHudRow() {
        if (fpsHudToggleValue == null) return;
        TextView g = togglePill(FpsMeter.hudEnabled(this));
        fpsHudToggleValue.setText(g.getText());
        fpsHudToggleValue.setTextColor(g.getCurrentTextColor());
        fpsHudToggleValue.setBackground(g.getBackground());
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
        TextView q = togglePill(on);
        quickToggleValue.setText(q.getText());
        quickToggleValue.setTextColor(q.getCurrentTextColor());
        quickToggleValue.setBackground(q.getBackground());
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
    }

    private void toggleQuickPanel() {
        if (QuickPanel.isEnabled(this) && QuickPanel.ready(this)) {
            QuickPanel.setEnabled(this, false);
            QuickPanelService.closeIfOpen();
            try { ColdTuneService.refresh(this); } catch (Exception ignored) { }
            refreshQuickPanelRows();
            Toast.makeText(this, "Quick panel off. M1 and M2 are back "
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
                    + "\u201CColdTune Quick Panel\u201D to hear M1 and M2.",
                    Toast.LENGTH_LONG).show();
            openAccessibilitySettings();
            return;
        }
        QuickPanel.setEnabled(this, true);
        try { ColdTuneService.refresh(this); } catch (Exception ignored) { }
        refreshQuickPanelRows();
        Toast.makeText(this, "Quick panel ready: M1 or M2 opens and closes it, "
                + "including inside games.", Toast.LENGTH_LONG).show();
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
        refreshActiveLine();
    }

    private void buildSettingsSheet() {
        settingsSheet = new LinearLayout(this);
        settingsSheet.setOrientation(LinearLayout.VERTICAL);
        settingsSheet.setPadding(dp(20), dp(16), dp(20), dp(16));
        settingsSheet.setBackground(panelGlass(26));
        settingsSheet.setElevation(dpf(18));

        LinearLayout settingsTitle = new LinearLayout(this);
        settingsTitle.setOrientation(LinearLayout.HORIZONTAL);
        settingsTitle.setGravity(Gravity.CENTER_VERTICAL);
        settingsTitle.addView(new Icons.IconView(this, Icons.GEAR, Theme.accent()),
                new LinearLayout.LayoutParams(dp(24), dp(24)));
        TextView settingsTitleText = text("  Settings", 17, Theme.text(), true);
        settingsTitle.addView(settingsTitleText);
        settingsSheet.addView(settingsTitle);

        // Rows scroll inside the sheet; Close is pinned BELOW the scroll
        // area, always visible. Budget on the 516dp canvas: top margin
        // 14 + padding 32 + title 24 + scroll 330 + gap 6 + Close 42
        // = 448dp, so Close can never fall off the bottom.
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setHorizontalScrollBarEnabled(false);
        scroll.setScrollbarFadingEnabled(true);
        // Belt and braces: even if a bar is ever re-enabled, its thumb
        // and track draw fully transparent (thin line seen on Portal).
        android.graphics.drawable.ColorDrawable clear =
                new android.graphics.drawable.ColorDrawable(Color.TRANSPARENT);
        scroll.setVerticalScrollbarThumbDrawable(clear);
        scroll.setVerticalScrollbarTrackDrawable(clear);
        scroll.setHorizontalScrollbarThumbDrawable(clear);
        scroll.setHorizontalScrollbarTrackDrawable(clear);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(content, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams scrollLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(330));
        settingsSheet.addView(scroll, scrollLp);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        scroll.getViewTreeObserver().addOnScrollChangedListener(() -> {
            if (!sheetAnimating && sheetRing != null) sheetRing.realign();
        });

        TextView themeValue = text(Theme.NAMES[Theme.index()]
                + (Theme.matchLed() ? " · LED" : ""), 13, Theme.accent(), true);
        content.addView(settingsRow("Theme",
                "Colors for the app and panel", themeValue,
                () -> togglePanel(themeSheet, gearBtn)));

        animToggleValue = togglePill(animationsPref);
        content.addView(settingsRow("Animations",
                "Smooth interface motion", animToggleValue, () -> {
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
                }));

        wattsToggleValue = togglePill(showWattsPref);
        content.addView(settingsRow("Show power use",
                "Watts chip on the main screen", wattsToggleValue, () -> {
                    showWattsPref = !showWattsPref;
                    getSharedPreferences("coldtune_ui", MODE_PRIVATE).edit()
                            .putBoolean("showWatts", showWattsPref).apply();
                    chips[1].setVisibility(showWattsPref ? View.VISIBLE : View.GONE);
                    refreshTogglePills();
                }));

        bootToggleValue = togglePill(bootReapplyPref);
        content.addView(settingsRow("Reapply on boot",
                "Your last mode comes back after restart", bootToggleValue, () -> {
                    bootReapplyPref = !bootReapplyPref;
                    ModeController.setBootReapply(this, bootReapplyPref);
                    // If a mode is active right now, make it the boot target
                    // even if it was applied before this toggle existed.
                    if (bootReapplyPref && activeMode >= 0 && activeMode < 3) {
                        ModeController.recordVerifiedMode(this, activeMode);
                    }
                    refreshTogglePills();
                    Toast.makeText(this, bootReapplyPref
                            ? "After restart, your last mode will come back on its own."
                            : "After restart, the console will stay on Stock.",
                            Toast.LENGTH_SHORT).show();
                }));

        quickToggleValue = togglePill(QuickPanel.isEnabled(this)
                && QuickPanel.ready(this));
        LinearLayout quickRow = settingsRow("Quick Panel M1/M2",
                QuickPanel.statusText(this), quickToggleValue,
                this::toggleQuickPanel);
        quickRowSubtitle = (TextView) ((LinearLayout) quickRow.getChildAt(0))
                .getChildAt(1);
        content.addView(quickRow);

        overlayRowValue = new Icons.IconView(this, Icons.CHEVRON, Theme.muted());
        overlayRowValue.setLayoutParams(new LinearLayout.LayoutParams(dp(24), dp(24)));
        content.addView(settingsRow("Permission: over games",
                "Show the panel on top of the game", overlayRowValue,
                this::openOverlaySettings));

        accessRowValue = new Icons.IconView(this, Icons.CHEVRON, Theme.muted());
        accessRowValue.setLayoutParams(new LinearLayout.LayoutParams(dp(24), dp(24)));
        content.addView(settingsRow("Permission: accessibility",
                "Hear only M1 and M2, nothing else", accessRowValue,
                this::openAccessibilitySettings));

        Icons.IconView ramIcon = new Icons.IconView(this, Icons.BROOM,
                Theme.accent());
        ramIcon.setLayoutParams(new LinearLayout.LayoutParams(dp(24), dp(24)));
        LinearLayout ramRow = settingsRow("Clear RAM",
                "Close background apps, keep the game in front",
                ramIcon, this::clearRamFromSettings);
        content.addView(ramRow);

        guardToggleValue = togglePill(CacheGuard.isEnabled(this));
        LinearLayout guardRow = settingsRow("Cache Guard",
                CacheGuard.subtitle(), guardToggleValue,
                this::toggleCacheGuard);
        guardRowSubtitle = (TextView) ((LinearLayout) guardRow.getChildAt(0))
                .getChildAt(1);
        content.addView(guardRow);

        fpsHudToggleValue = togglePill(FpsMeter.hudEnabled(this));
        content.addView(settingsRow("FPS HUD",
                "FPS, Auto step, RAM and temperature over games", fpsHudToggleValue,
                this::toggleFpsHud));

        autoTargetValue = text(AutoFps.target(this) + " FPS", 13,
                Theme.accent(), true);
        content.addView(settingsRow("Auto FPS target",
                "Frame rate Auto tries to hold, as cold as possible",
                autoTargetValue, () -> {
                    int t = AutoFps.cycleTarget(this);
                    refreshAutoTexts();
                    Toast.makeText(this, "Auto target: " + t + " FPS",
                            Toast.LENGTH_SHORT).show();
                }));

        content.addView(settingsRow("Add quick tile",
                "Change modes from Quick Settings", chevronIcon(),
                this::requestAddTile));

        content.addView(settingsRow("Copy report",
                "Diagnostics and log to share", chevronIcon(),
                this::copyReport));

        content.addView(settingsRow("Run setup again",
                "Welcome and permissions walkthrough", chevronIcon(), () -> {
                    sheetOpen = false;
                    sheetAnimating = false;
                    sheetSwitchPending = false;
                    activeSheet = null;
                    settingsSheet.setVisibility(View.INVISIBLE);
                    themeSheet.setVisibility(View.INVISIBLE);
                    aboutSheet.setVisibility(View.INVISIBLE);
                    updateSheet.setVisibility(View.INVISIBLE);
                    settingsScrim.setVisibility(View.GONE);
                    gearBtn.setRotation(0f);
                    if (sheetRing != null) sheetRing.reset();
                    if (focusRing != null) focusRing.reset();
                    showSetup(true);
                }));

        TextView seguridad = text("Safety\nOnly lowers limits, never overclocking or "
                + "voltages. Do not use another tuner at the same time.",
                12, Theme.muted(), false);
        seguridad.setSingleLine(false);
        seguridad.setMaxLines(3);
        LinearLayout.LayoutParams segLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        segLp.topMargin = dp(10);
        content.addView(seguridad, segLp);

        Icons.IconView updateIcon = new Icons.IconView(this, Icons.DOWNLOAD,
                Theme.accent());
        updateIcon.setLayoutParams(new LinearLayout.LayoutParams(dp(24), dp(24)));
        LinearLayout updateRow = settingsRow("Check for updates",
                updateRowSubtitleText(), updateIcon,
                () -> togglePanel(updateSheet, gearBtn));
        updateRowSubtitle = (TextView) ((LinearLayout) updateRow.getChildAt(0))
                .getChildAt(1);
        content.addView(updateRow);

        autoCheckToggleValue = togglePill(Updater.autoCheck(this));
        content.addView(settingsRow("Auto check for updates",
                "Once a day, from GitHub releases", autoCheckToggleValue, () -> {
                    boolean on = !Updater.autoCheck(this);
                    Updater.setAutoCheck(this, on);
                    refreshUpdateRows();
                    Toast.makeText(this, on
                            ? "ColdTune will check for updates once a day."
                            : "Automatic update checks off.",
                            Toast.LENGTH_SHORT).show();
                }));

        channelValue = text(Updater.channelName(this), 13, Theme.accent(), true);
        content.addView(settingsRow("Update channel",
                "Stable, or Beta for pre-releases", channelValue, () -> {
                    boolean beta = !Updater.betaChannel(this);
                    Updater.setBetaChannel(this, beta);
                    pendingRelease = null;
                    refreshUpdateRows();
                    Toast.makeText(this, "Update channel: "
                            + Updater.channelName(this), Toast.LENGTH_SHORT).show();
                }));

        content.addView(settingsRow("About ColdTune",
                "Version 1.0.2-desired-mode-fix-test · Created by Kenny-PR", chevronIcon(),
                () -> togglePanel(aboutSheet, gearBtn)));

        settingsCloseBtn = new Button(this);
        settingsCloseBtn.setText("Close");
        stylePillButton(settingsCloseBtn, 13);
        settingsCloseBtn.setTextColor(Theme.accent());
        settingsCloseBtn.setBackground(new ColorDrawable(Color.TRANSPARENT));
        makeFocusable(settingsCloseBtn, 23f);
        settingsCloseBtn.setOnClickListener(v -> closePanel());
        LinearLayout.LayoutParams closeLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(42));
        closeLp.topMargin = dp(6);
        closeLp.gravity = Gravity.END;
        settingsSheet.addView(settingsCloseBtn, closeLp);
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
            TextView t = togglePill(Updater.autoCheck(this));
            autoCheckToggleValue.setText(t.getText());
            autoCheckToggleValue.setTextColor(t.getCurrentTextColor());
            autoCheckToggleValue.setBackground(t.getBackground());
        }
        if (channelValue != null) {
            channelValue.setText(Updater.channelName(this));
        }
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

        ScrollView notesScroll = new ScrollView(this);
        notesScroll.setVerticalScrollBarEnabled(false);
        notesScroll.setHorizontalScrollBarEnabled(false);
        notesScroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        updateNotesText = multiText("", 12.5f, Theme.muted(), false, 60);
        updateNotesText.setSingleLine(false);
        notesScroll.addView(updateNotesText, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams notesLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(190));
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
        updateCloseBtn.setOnClickListener(v -> closePanel());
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
        getSharedPreferences("coldtune_ui", MODE_PRIVATE).edit()
                .putInt("theme", Theme.clampIndex(idx))
                .putBoolean("reopenThemePicker", true).apply();
        Theme.load(this);
        recreate();
        overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out);
    }

    private void toggleMatchLed() {
        getSharedPreferences("coldtune_ui", MODE_PRIVATE).edit()
                .putBoolean("themeMatchLed", !Theme.matchLed())
                .putBoolean("reopenThemePicker", true).apply();
        Theme.load(this);
        recreate();
        overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out);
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

    private void buildThemeSheet() {
        themeSheet = new LinearLayout(this);
        themeSheet.setOrientation(LinearLayout.VERTICAL);
        themeSheet.setPadding(dp(20), dp(16), dp(20), dp(16));
        themeSheet.setBackground(panelGlass(26));
        themeSheet.setElevation(dpf(18));

        LinearLayout title = new LinearLayout(this);
        title.setOrientation(LinearLayout.HORIZONTAL);
        title.setGravity(Gravity.CENTER_VERTICAL);
        title.addView(new Icons.IconView(this, Icons.SUN, Theme.accent()),
                new LinearLayout.LayoutParams(dp(24), dp(24)));
        title.addView(text("  Theme", 17, Theme.text(), true));
        themeSheet.addView(title);

        for (int i = 0; i < Theme.NAMES.length; i++) {
            final int idx = i;
            int[] pal = Theme.palette(i);
            boolean selected = i == Theme.index();
            LinearLayout card = new LinearLayout(this);
            card.setOrientation(LinearLayout.HORIZONTAL);
            card.setGravity(Gravity.CENTER_VERTICAL);
            card.setPadding(dp(12), dp(8), dp(12), dp(8));
            card.setBackground(glass(20,
                    selected ? pal[4] : Theme.withAlpha(Theme.cardLine(), 120),
                    selected ? 1.8f : 1f, pal[2], pal[1]));
            makeFocusable(card, 20f);
            card.setOnClickListener(v -> applyThemeChoice(idx));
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
            card.addView(preview, new LinearLayout.LayoutParams(dp(72), dp(42)));
            LinearLayout labels = new LinearLayout(this);
            labels.setOrientation(LinearLayout.VERTICAL);
            LinearLayout.LayoutParams labelsLp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            labelsLp.leftMargin = dp(14);
            labels.addView(text(Theme.NAMES[i], 16, pal[6], true));
            labels.addView(text(Theme.SUBS[i], 12, pal[7], false));
            card.addView(labels, labelsLp);
            if (selected) {
                card.addView(new Icons.IconView(this, Icons.CHECK, pal[4]),
                        new LinearLayout.LayoutParams(dp(26), dp(26)));
            }
            LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(58));
            cardLp.topMargin = dp(7);
            themeSheet.addView(card, cardLp);
            themeCards[i] = card;
        }

        matchLedToggleValue = togglePill(Theme.matchLed());
        themeSheet.addView(settingsRow("Match LED color",
                "App accent follows your stick LED", matchLedToggleValue,
                this::toggleMatchLed));

        Button close = new Button(this);
        close.setText("Close");
        stylePillButton(close, 13);
        close.setTextColor(Theme.accent());
        close.setBackground(new ColorDrawable(Color.TRANSPARENT));
        makeFocusable(close, 23f);
        close.setOnClickListener(v -> closePanel());
        LinearLayout.LayoutParams closeLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(42));
        closeLp.topMargin = dp(6);
        closeLp.gravity = Gravity.END;
        themeSheet.addView(close, closeLp);
    }

    // ---------- About (premium sheet, morphs from the gear) ----------

    private void buildAboutSheet() {
        aboutSheet = new LinearLayout(this);
        aboutSheet.setOrientation(LinearLayout.VERTICAL);
        aboutSheet.setPadding(dp(22), dp(14), dp(22), dp(14));
        aboutSheet.setBackground(panelGlass(26));
        aboutSheet.setElevation(dpf(18));

        // Hero: Cold Gauge logo + name, version, tagline, description.
        LinearLayout hero = new LinearLayout(this);
        hero.setOrientation(LinearLayout.HORIZONTAL);
        hero.setGravity(Gravity.CENTER_VERTICAL);
        aboutGauge = new GaugeView(this);
        hero.addView(aboutGauge, new LinearLayout.LayoutParams(dp(148), dp(148)));
        LinearLayout heroText = new LinearLayout(this);
        heroText.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams heroTextLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        heroTextLp.leftMargin = dp(24);
        SpannableString name = new SpannableString("ColdTune");
        name.setSpan(new ForegroundColorSpan(Theme.accent()), 4, 8,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        TextView nameView = text("", 34, Theme.text(), true);
        nameView.setText(name);
        nameView.setIncludeFontPadding(true);
        heroText.addView(nameView);
        TextView version = text("Version 1.0.2-desired-mode-fix-test · Portal 2 / Odin 3 Portal beta", 13, Theme.accent2(), true);
        LinearLayout.LayoutParams versionLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        versionLp.topMargin = dp(2);
        heroText.addView(version, versionLp);
        TextView tagline = text("Cooler. Quieter. Longer.", 18, Theme.accent(), true);
        LinearLayout.LayoutParams taglineLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        taglineLp.topMargin = dp(8);
        heroText.addView(tagline, taglineLp);
        TextView desc = multiText("The Portal doesn't have a quick menu like the Thor — "
                + "so ColdTune adds one on M1/M2, with modes, fan, LED and more "
                + "inside your game.",
                14, Theme.muted(), false, 3);
        LinearLayout.LayoutParams descLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        descLp.topMargin = dp(6);
        heroText.addView(desc, descLp);
        hero.addView(heroText, heroTextLp);
        aboutSheet.addView(hero, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(148)));

        // Feature grid: 2 columns x 3 rows, drawn icons, no emoji.
        String[][] features = {
                {"Cold modes + Auto", "Cold to Performance · Auto 30/60/120"},
                {"M1 / M2 quick panel", "Modes and controls inside your game"},
                {"Fan + LED sticks", "Quiet to Sport, full RGB colors"},
                {"FPS HUD", "Live FPS, target, temp and RAM"},
                {"Clear RAM + Cache Guard", "Free memory before games run out"},
                {"Themes · No root", "Five looks, verified readback"}};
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
                card.setPadding(dp(14), dp(8), dp(14), dp(8));
                card.setBackground(glass(18, Theme.withAlpha(Theme.cardLine(), 70), 1f,
                        Theme.withAlpha(Theme.card(), 120),
                        Theme.withAlpha(Theme.bgBottom(), 100)));
                card.addView(new Icons.IconView(this, featureIcons[i],
                                i % 2 == 0 ? Theme.accent() : Theme.accent2()),
                        new LinearLayout.LayoutParams(dp(26), dp(26)));
                LinearLayout labels = new LinearLayout(this);
                labels.setOrientation(LinearLayout.VERTICAL);
                LinearLayout.LayoutParams labelsLp = new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                labelsLp.leftMargin = dp(12);
                labels.addView(text(features[i][0], 15, Theme.text(), true));
                labels.addView(text(features[i][1], 12, Theme.muted(), false));
                card.addView(labels, labelsLp);
                LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
                if (c > 0) cardLp.leftMargin = dp(10);
                row.addView(card, cardLp);
            }
            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(50));
            rowLp.topMargin = dp(r == 0 ? 12 : 8);
            aboutSheet.addView(row, rowLp);
        }

        // Safety note.
        LinearLayout safety = new LinearLayout(this);
        safety.setOrientation(LinearLayout.HORIZONTAL);
        safety.setGravity(Gravity.CENTER_VERTICAL);
        safety.setPadding(dp(14), dp(8), dp(14), dp(8));
        safety.setBackground(glass(18, Theme.withAlpha(Theme.accent(), 70), 1f,
                Theme.withAlpha(Theme.accent(), 26), Theme.withAlpha(Theme.accent2(), 18)));
        safety.addView(new Icons.IconView(this, Icons.SHIELD, Theme.accent()),
                new LinearLayout.LayoutParams(dp(26), dp(26)));
        TextView safetyText = multiText("Beta: Odin 3 Portal (CQ8725S) support is experimental "
                + "and unconfirmed on real hardware. Manual modes only lower limits; "
                + "Auto never goes above stock. Not affiliated with AYN.", 12.5f, Theme.muted(), false, 2);
        LinearLayout.LayoutParams safetyTextLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        safetyTextLp.leftMargin = dp(12);
        safety.addView(safetyText, safetyTextLp);
        LinearLayout.LayoutParams safetyLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(48));
        safetyLp.topMargin = dp(10);
        aboutSheet.addView(safety, safetyLp);

        // Footer: credit left, Copy report + Close pinned right.
        LinearLayout footer = new LinearLayout(this);
        footer.setOrientation(LinearLayout.HORIZONTAL);
        footer.setGravity(Gravity.CENTER_VERTICAL);
        footer.addView(text("Created by Kenny-PR", 14, Theme.text(), true),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Button copy = new Button(this);
        copy.setText("Copy report");
        stylePillButton(copy, 13);
        copy.setTextColor(Theme.accent());
        copy.setBackground(glass(21, Theme.withAlpha(Theme.accent(), 90), 1f,
                Color.argb(34, 255, 255, 255), Color.argb(18, 255, 255, 255)));
        makeFocusable(copy, 21f);
        copy.setOnClickListener(v -> copyReport());
        footer.addView(copy, new LinearLayout.LayoutParams(dp(150), dp(42)));
        aboutCloseBtn = new Button(this);
        aboutCloseBtn.setText("Close");
        stylePillButton(aboutCloseBtn, 13);
        aboutCloseBtn.setTextColor(Theme.onAccent());
        GradientDrawable closeBg = new GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                new int[]{Theme.accent(), Theme.accent2()});
        closeBg.setCornerRadius(dpf(21));
        aboutCloseBtn.setBackground(closeBg);
        makeFocusable(aboutCloseBtn, 21f);
        aboutCloseBtn.setOnClickListener(v -> closePanel());
        LinearLayout.LayoutParams aboutCloseLp = new LinearLayout.LayoutParams(dp(120), dp(42));
        aboutCloseLp.leftMargin = dp(10);
        footer.addView(aboutCloseBtn, aboutCloseLp);
        LinearLayout.LayoutParams footerLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(42));
        footerLp.topMargin = dp(10);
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
                && modeRows[mode] != null && !modeRows[mode].hasFocus()) {
            modeRows[mode].requestFocus(); // ring glides to the touched row
        }
    }

    /** Small one-line mode naming above the rows; no hero repetition. */
    private void refreshActiveLine() {
        if (activeLine == null) return;
        String label;
        if (ModeController.restoringDesiredMode >= 0) {
            label = "ACTIVE MODE · Restoring "
                    + ModeController.modeName(
                            ModeController.restoringDesiredMode) + "…";
        } else if (activeMode < 0) {
            int desired = ModeController.desiredMode(this);
            label = desired >= 0
                    ? "ACTIVE MODE · " + ModeController.modeName(desired)
                    : "ACTIVE MODE · Stock";
        } else if (activeMode == TuneEngine.MODE_AUTO
                && selectedMode == activeMode) {
            label = "ACTIVE · " + AutoFps.statusLine(this);
        } else if (selectedMode == activeMode) {
            label = "ACTIVE MODE · " + ModeController.modeName(activeMode);
        } else {
            label = "ACTIVE MODE · " + ModeController.modeName(activeMode)
                    + "  >  " + ModeController.modeName(selectedMode);
        }
        activeLine.setText(label);
    }

    private void refreshRows(boolean animatePop) {
        for (int i = 0; i < 5; i++) {
            LinearLayout row = modeRows[i];
            if (row == null) continue;
            boolean isSelected = i == selectedMode;
            boolean isActive = i == activeMode;
            row.setBackground(glass(32,
                    isSelected ? Theme.withAlpha(Theme.accent(), 230)
                            : Color.argb(56, 255, 255, 255),
                    isSelected ? 1.6f : 1f,
                    isSelected ? Theme.withAlpha(Theme.accent(), 64) : Color.argb(34, 255, 255, 255),
                    isSelected ? Theme.withAlpha(Theme.accent2(), 40) : Color.argb(18, 255, 255, 255)));
            Icons.IconView check = checkViews[i];
            boolean showCheck = isSelected || isActive;
            check.setVisibility(showCheck ? View.VISIBLE : View.INVISIBLE);
            if (modeIconViews[i] != null) {
                modeIconViews[i].setTint(isSelected ? Theme.accent()
                        : isActive ? Theme.accent2() : Theme.muted());
            }
            float targetScale = isSelected ? 1.012f : 1f;
            if (animatePop && isSelected && !reducedMotion) {
                ValueAnimator a = anim(420);
                a.setInterpolator(POP);
                a.setFloatValues(0.7f, 1f);
                a.addUpdateListener(x -> {
                    float t = (float) x.getAnimatedValue();
                    check.setScaleX(t);
                    check.setScaleY(t);
                });
                a.start();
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
    }

    private void refreshDetection(boolean announce) {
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
            setStatus(activeMode == TuneEngine.MODE_STOCK
                    ? "You are on Stock. Pick a mode and tap Apply."
                    : ModeController.modeName(activeMode) + " is active.", Theme.accent());
        }
        if (applying != wasApplying) refreshApplyButton();
        wasApplying = applying;
        if (activeMode >= 0 && activeMode < 3) {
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
            actionLog.append('[')
                    .append(new SimpleDateFormat("HH:mm:ss", Locale.US).format(new Date()))
                    .append("] ").append(line).append('\n');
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
                TuneEngine.buildReport(this, merged + "\n" + FpsMeter.sessionSummary() + "\n" + FpsMeter.diagSummary()));
        ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("ColdTune report", report));
            Toast.makeText(this, "Report copied. Paste it in the chat.", Toast.LENGTH_LONG).show();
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
            chips[0].setText(temp.text() + " " + temp.label.toLowerCase(Locale.US));
        } else {
            chips[0].setText("— °C");
        }

        int pct = TuneEngine.batteryPercent(this);
        boolean charging = false;
        if (batt != null) {
            int status = batt.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
            charging = status == BatteryManager.BATTERY_STATUS_CHARGING
                    || status == BatteryManager.BATTERY_STATUS_FULL;
        }
        chips[2].setText(pct >= 0 ? pct + "% battery" + (charging ? " · charging" : "") : "— battery");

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
        chips[1].setText(watts);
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
                {"M1 / M2 panel", "Fan, LED and\nbrightness in game"},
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
            card.addView(multiText(cardData[i][1], 12.5f, Theme.muted(), false, 2));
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
        TextView sub = text("ColdTune checks each one live. Tap a row to open its system setting.",
                13.5f, Theme.muted(), false);
        sub.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        subLp.topMargin = dp(5);
        subLp.bottomMargin = dp(10);
        step.addView(sub, subLp);

        String[][] rows = {
                {"Display over other apps", "Shows the M1/M2 quick panel over your game"},
                {"Accessibility · Quick Panel",
                        "Listens only for M1/M2 buttons. Never reads your screen"},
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
            labels.addView(text(rows[i][1], 13, Theme.muted(), false));
            row.addView(labels, labelsLp);
            permChecks[i] = new CheckCircleView(this);
            row.addView(permChecks[i], new LinearLayout.LayoutParams(dp(36), dp(36)));
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(58));
            if (i > 0) rlp.topMargin = dp(8);
            step.addView(row, rlp);
            permRows[i] = row;
        }

        LinearLayout footer = new LinearLayout(this);
        footer.setOrientation(LinearLayout.HORIZONTAL);
        footer.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams footerLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(46));
        footerLp.topMargin = dp(12);
        setupBackBtn = setupPill("Back", false, Icons.BACK, true);
        setupBackBtn.setOnClickListener(v -> goSetupStep(1));
        footer.addView(setupBackBtn, new LinearLayout.LayoutParams(dp(148), dp(46)));
        permCounter = text("0 of 4 ready", 14, Theme.muted(), true);
        permCounter.setGravity(Gravity.CENTER);
        footer.addView(permCounter, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        continueBtn = setupPill("Continue", true, Icons.CHEVRON, false);
        continueLabel = (TextView) continueBtn.getChildAt(0);
        continueBtn.setOnClickListener(v -> {
            if (QuickPanel.ready(this)) goSetupStep(3);
            else Toast.makeText(this, "Display over other apps and Accessibility "
                    + "are needed for the M1/M2 panel. The other two are optional.",
                    Toast.LENGTH_LONG).show();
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
        TextView desc = multiText("Press M1 or M2 in any game to open the panel.\n"
                + "Pick Cold for the coolest ride, Stock anytime to go back.",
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
        for (int i = 0; i < 4; i++) if (!permState[i]) return permRows[i];
        return continueBtn;
    }

    /**
     * Focus a setup control after layout. requestFocus() during onCreate
     * (window not attached yet) or in the same frame the overlay becomes
     * visible can silently fail, leaving the setup touch-only.
     */
    private void focusSetupControl(View target) {
        if (target == null) return;
        target.post(() -> {
            if (!setupVisible) return;
            target.requestFocus();
            if (setupRing != null) setupRing.realign();
        });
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
        View f = getCurrentFocus();
        if (!isSetupControl(f)) f = setupDefaultFocus();
        switch (code) {
            case KeyEvent.KEYCODE_BUTTON_A:
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
                if (f != null) {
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
        // Step 2 chain: 4 permission rows, then Back <-> Continue footer.
        for (int i = 0; i < 4; i++) {
            if (f == permRows[i]) {
                if (down) return i < 3 ? permRows[i + 1] : continueBtn;
                if (up) return i > 0 ? permRows[i - 1] : setupBackBtn;
                return right ? continueBtn : setupBackBtn;
            }
        }
        if (f == setupBackBtn) {
            if (right) return continueBtn;
            if (up) return permRows[3];
            if (down) return permRows[0];
            return setupBackBtn;
        }
        // Continue (or anything unexpected)
        if (code == KeyEvent.KEYCODE_DPAD_LEFT) return setupBackBtn;
        if (up) return permRows[3];
        if (down) return permRows[0];
        return continueBtn;
    }

    private void showSetup(boolean replay) {
        // Ring snaps onto Get started; no glide from the Settings row
        // that launched the replay (that left a stretched pill).
        if (focusRing != null) focusRing.reset();
        if (sheetRing != null) sheetRing.reset();
        if (setupRing != null) setupRing.reset();
        // Main layer fully gone under setup: no main ring, no main
        // scrollbar, no main D-pad/stick focus bleeding through.
        blockMainInput(true);
        if (mainContent != null) mainContent.setVisibility(View.GONE);
        if (settingsSheet != null) settingsSheet.setVisibility(View.INVISIBLE);
        if (themeSheet != null) themeSheet.setVisibility(View.INVISIBLE);
        if (aboutSheet != null) aboutSheet.setVisibility(View.INVISIBLE);
            if (updateSheet != null) updateSheet.setVisibility(View.INVISIBLE);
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
        // Cascade moves the column for ~700ms; re-couple the ring to
        // the button's final bounds once it settles.
        handler.postDelayed(() -> {
            if (setupVisible && setupRing != null) setupRing.realign();
        }, 750);
    }

    private void goSetupStep(int step) {
        if (step == setupStep || step < 1 || step > 3) return;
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
            focusSetupControl(focus < 4 ? permRows[focus] : continueBtn);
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
        handler.postDelayed(() -> {
            if (setupVisible && setupRing != null) setupRing.realign();
        }, 750);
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

    private void refreshSetupPermissions(boolean animate) {
        if (permCounter == null) return;
        boolean[] now = currentSetupPermissions();
        int ready = 0;
        for (int i = 0; i < 4; i++) {
            if (now[i]) ready++;
            permRows[i].setBackground(now[i]
                    ? glass(18, Theme.withAlpha(Theme.accent(), 110), 1f,
                            Theme.withAlpha(Theme.blend(Theme.card(), Theme.accent(), 0.35f), 70), Theme.withAlpha(Theme.blend(Theme.bgBottom(), Theme.accent2(), 0.30f), 55))
                    : glass(18, Theme.withAlpha(Theme.cardLine(), 70), 1f,
                            Theme.withAlpha(Theme.card(), 120), Theme.withAlpha(Theme.bgBottom(), 100)));
            permChecks[i].setGranted(now[i], animate);
            permState[i] = now[i];
        }
        permCounter.setText(ready + " of 4 ready");
        boolean core = now[0] && now[1];
        continueBtn.setAlpha(core ? 1f : 0.35f);
        continueLabel.setText(core && ready < 4 ? "Continue anyway" : "Continue");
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
            setupOverlay.setVisibility(View.GONE);
            setupOverlay.setAlpha(1f);
            if (setupRing != null) setupRing.reset();
            if (sheetRing != null) sheetRing.reset();
            if (mainContent != null) mainContent.setVisibility(View.VISIBLE);
            blockMainInput(false);
            // Main ring snaps onto the selected mode row, correctly coupled.
            if (focusRing != null) focusRing.reset();
            modeRows[selectedMode].requestFocus();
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
