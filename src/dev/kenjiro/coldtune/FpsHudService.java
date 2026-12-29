package dev.kenjiro.coldtune;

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
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.view.animation.DecelerateInterpolator;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.File;
import java.util.Locale;

/**
 * Compact corner HUD (Kenjiro 2026-12-28): FPS first, then the thing
 * he could not see before — what Auto is doing, without sentences:
 * 8 step dots with the current one lit and marked, target, small
 * RAM percent and temperature. A step change pulses the dot and shows a drawn arrow
 * with "5 to 6" for 3 seconds, then fades.
 * Detailed reasons stay in Copy report. Never intercepts touches.
 */
public class FpsHudService extends Service {
    private WindowManager wm;
    private LinearLayout hud;
    private TextView fpsView;
    private TextView targetView;
    private TextView infoView;
    private Icons.StepDotsView dotsView;
    private Icons.IconView ramIcon;
    private TextView tempView;
    private LinearLayout changeRow;
    private Icons.IconView changeIcon;
    private TextView changeView;
    private FpsMeter meter;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private volatile boolean running;
    private Thread thread;
    private long shownChangeAtMs = -1L;
    private int cachedMode = -2;
    private long cachedModeAtMs = 0L;
    private int appliedAccent = 0;
    private boolean hudAdded;
    private final Runnable addHudWhenPanelClosed = this::addHudWindow;
    /** Live instance in this process; null after an LMK kill. The
     *  fpsHud preference survives the kill, this does not — that gap
     *  is why the HUD never came back on watchdog revival until the
     *  user toggled it off/on in the panel (Kenjiro, 2026-12-28). */
    private static volatile FpsHudService instance;
    private static volatile long lastEnsureStartMs;

    public static void start(Context c) {
        try { c.startForegroundService(new Intent(c, FpsHudService.class)); }
        catch (Exception ignored) { }
    }

    /**
     * Revival path: if the user left the FPS HUD on, bring the
     * service/window back without a manual toggle. Called when
     * ColdTuneService starts (watchdog revival after an LMK kill),
     * on accessibility rebind, and when the quick panel closes.
     * Idempotent: a live instance just re-adds its window if needed
     * (addHudWindow itself defers while the panel is open and never
     * adds twice); a dead one is started at most once per 3 s so
     * repeated revival signals cannot churn startForegroundService.
     * Returns true when the HUD is on and running or starting.
     */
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
            // Background FGS start refused: the next revival signal
            // (heartbeat check, panel close, accessibility rebind)
            // retries after the throttle window.
            return false;
        }
    }

    /** True while the HUD service instance is alive in this process. */
    static boolean isRunning() { return instance != null; }
    public static void stop(Context c) {
        try { c.stopService(new Intent(c, FpsHudService.class)); }
        catch (Exception ignored) { }
    }

    @Override public IBinder onBind(Intent i) { return null; }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        // A start racing a toggle-off must not resurrect the HUD:
        // both toggles write the preference before starting/stopping.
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
                .setSmallIcon(getResources().getIdentifier("ic_status_gauge","drawable",getPackageName()))
                .setContentTitle("ColdTune · FPS HUD")
                .setContentText("FPS, Auto step, RAM and temperature over your game")
                .setContentIntent(pi).setOngoing(true)
                .setColor(Theme.accent()).build();
        try { startForeground(77, n); } catch (Exception e) { stopSelf(); return START_NOT_STICKY; }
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
        // Every start re-adds the window if it is missing (revival,
        // panel just closed); hudAdded + the panel-open deferral in
        // addHudWindow keep this duplicate-free.
        addHudWindow();
        return START_STICKY;
    }

    /**
     * Add the HUD window, waiting while the M1/M2 panel is open:
     * toggled on from the panel, the HUD would otherwise land on
     * top of the panel's own corner. It appears, animated, as
     * soon as the panel closes. Toggling off stops the service
     * and cancels the wait in onDestroy.
     */
    private void addHudWindow() {
        if (hud == null || hudAdded || !running) return;
        if (QuickPanelService.isPanelOpen()) {
            handler.removeCallbacks(addHudWhenPanelClosed);
            handler.postDelayed(addHudWhenPanelClosed, 250);
            return;
        }
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                        | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                        | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.x = dp(12); lp.y = dp(12);
        lp.windowAnimations = 0;
        // Alpha/offset BEFORE addView: setting them after showed one
        // full-alpha HUD frame right as the panel closed (flicker).
        boolean animate = QuickPanel.animationsEnabled(this);
        hud.setAlpha(animate ? 0f : 1f);
        hud.setTranslationY(animate ? -dp(6) : 0f);
        try { wm.addView(hud, lp); hudAdded = true; }
        catch (Exception e) { stopSelf(); return; }
        if (animate) {
            hud.animate().alpha(1f).translationY(0f).setDuration(320)
                    .setInterpolator(new DecelerateInterpolator()).start();
        }
    }

    private LinearLayout buildHud() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(12), dp(7), dp(12), dp(8));
        root.setMinimumWidth(dp(188));

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        Icons.IconView targetIcon = new Icons.IconView(this, Icons.TARGET, Theme.accent());
        LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(dp(20), dp(20));
        iconLp.rightMargin = dp(7);
        top.addView(targetIcon, iconLp);
        fpsView = label("— FPS", 22, Theme.accent(), true);
        top.addView(fpsView, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        targetView = label("", 12, Theme.accent2(), true);
        targetView.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        top.addView(targetView);
        root.addView(top);

        // Visual only: 8 step dots + small RAM% and temp. Manual
        // mode swaps the dots for its one-word name in the same row.
        LinearLayout infoRow = new LinearLayout(this);
        infoRow.setOrientation(LinearLayout.HORIZONTAL);
        infoRow.setGravity(Gravity.CENTER_VERTICAL);
        dotsView = new Icons.StepDotsView(this, Theme.accent(),
                Theme.accent2(), Theme.muted());
        infoRow.addView(dotsView, new LinearLayout.LayoutParams(dp(92), dp(20)));
        infoView = label("", 12, Theme.text(), true);
        infoView.setVisibility(View.GONE);
        infoRow.addView(infoView, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        ramIcon = new Icons.IconView(this, Icons.MEMORY, Theme.accent2());
        ramIcon.setContentDescription("RAM usage");
        LinearLayout.LayoutParams ramIconLp =
                new LinearLayout.LayoutParams(dp(15), dp(15));
        ramIconLp.leftMargin = dp(7);
        ramIconLp.rightMargin = dp(3);
        infoRow.addView(ramIcon, ramIconLp);
        tempView = label("", 12, Theme.muted(), false);
        tempView.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams tempLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        tempLp.leftMargin = dp(0);
        infoRow.addView(tempView, tempLp);
        LinearLayout.LayoutParams infoLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        infoLp.topMargin = dp(2);
        root.addView(infoRow, infoLp);

        changeRow = new LinearLayout(this);
        changeRow.setOrientation(LinearLayout.HORIZONTAL);
        changeRow.setGravity(Gravity.CENTER_VERTICAL);
        changeRow.setVisibility(View.GONE);
        changeIcon = new Icons.IconView(this, Icons.CHEVRON, Theme.accent());
        LinearLayout.LayoutParams changeIconLp =
                new LinearLayout.LayoutParams(dp(16), dp(16));
        changeIconLp.rightMargin = dp(4);
        changeRow.addView(changeIcon, changeIconLp);
        changeView = label("", 12, Theme.accent(), true);
        changeRow.addView(changeView);
        LinearLayout.LayoutParams changeLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        changeLp.topMargin = dp(3);
        root.addView(changeRow, changeLp);

        applyTheme(root, true);
        return root;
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

    /** Re-skin live if the user changes theme while the HUD is up. */
    private void applyTheme(LinearLayout root, boolean force) {
        Theme.load(this);
        if (!force && Theme.accent() == appliedAccent) return;
        appliedAccent = Theme.accent();
        GradientDrawable bg = new GradientDrawable();
        bg.setOrientation(GradientDrawable.Orientation.TL_BR);
        bg.setColors(new int[]{
                Theme.withAlpha(Theme.blend(Theme.bgTop(), Color.BLACK, 0.35f), 205),
                Theme.withAlpha(Theme.blend(Theme.bgBottom(), Color.BLACK, 0.25f), 205)});
        bg.setCornerRadius(dp(16));
        bg.setStroke(Math.max(1, dp(1)), Theme.withAlpha(Theme.accent(), 110));
        root.setBackground(bg);
        if (fpsView != null) fpsView.setTextColor(Theme.accent());
        if (targetView != null) targetView.setTextColor(Theme.accent2());
        if (infoView != null) infoView.setTextColor(Theme.text());
        if (ramIcon != null) ramIcon.setTint(Theme.accent2());
        if (tempView != null) tempView.setTextColor(Theme.muted());
        if (changeView != null) changeView.setTextColor(Theme.accent());
        if (changeIcon != null) changeIcon.setTint(Theme.accent());
    }

    private void loop() {
        while (running) {
            // HUD on = sampling on, same central 1 Hz stream the
            // panel reads; no touch or panel open needed to keep
            // it alive, and a dead sampler restarts here.
            FpsMeter.ensureSampling("hud");
            FpsMeter.Snapshot s = meter != null ? meter.sample() : null;
            boolean auto = AutoFps.isEnabled(this) || AutoFps.running;
            int mode = auto ? TuneEngine.MODE_AUTO : manualMode();
            String fps = "— FPS";
            String target = "";
            if (s != null && s.displayFps > 0) {
                // Display validity only; Auto uses autoValid.
                fps = String.format(Locale.US, "%.0f FPS", s.displayFps);
                if (!auto) target = String.format(Locale.US, "%.1f ms", s.main.avgMs);
            }
            if (auto) target = "Target " + AutoFps.target(this);

            String info = auto ? "" : (mode >= 0
                    ? ModeController.modeName(mode) : "Stock");
            double temp = cpuTemp();
            int ramPct = RamClear.ramPercent();
            String tempText;
            if (ramPct >= 0 && temp > 0) {
                tempText = String.format(Locale.US, "%d%% · %.0f°C",
                        ramPct, temp);
            } else if (ramPct >= 0) {
                tempText = ramPct + "%";
            } else {
                tempText = temp > 0
                        ? String.format(Locale.US, "%.0f°C", temp) : "";
            }
            int stepNow = AutoFps.step;

            long changeAt = AutoFps.lastChangeAtMs;
            boolean showChange = auto && changeAt > 0
                    && System.currentTimeMillis() - changeAt < 3000L;
            String changeText = "";
            int direction = AutoFps.lastChangeDirection;
            if (showChange) {
                changeText = (AutoFps.lastChangeFromStep + 1)
                        + " to " + (AutoFps.lastChangeToStep + 1);
            }
            String fFps = fps, fTarget = target, fInfo = info;
            String fChange = changeText;
            boolean fAuto = auto;
            handler.post(() -> render(fFps, fTarget, fInfo, fAuto, stepNow,
                    tempText, showChange, changeAt, direction, fChange));
            try { Thread.sleep(500); } catch (InterruptedException e) { return; }
        }
    }

    private void render(String fps, String target, String info,
                        boolean auto, int step, String tempText,
                        boolean showChange, long changeAt, int direction,
                        String changeText) {
        if (hud == null) return;
        applyTheme(hud, false);
        fpsView.setText(fps);
        targetView.setText(target);
        dotsView.setVisibility(auto ? View.VISIBLE : View.GONE);
        if (auto) dotsView.setStep(step, Theme.accent(), Theme.accent2(),
                Theme.muted());
        infoView.setVisibility(auto ? View.GONE : View.VISIBLE);
        infoView.setText(info);
        tempView.setText(tempText);
        if (showChange) {
            changeView.setText(changeText);
            if (direction > 0) {
                changeIcon.setIcon(Icons.CHEVRON, Theme.accent());
                changeIcon.setRotation(-90f); // chevron points up: more power
            } else if (direction < 0) {
                changeIcon.setIcon(Icons.CHEVRON, Theme.accent2());
                changeIcon.setRotation(90f); // chevron points down: colder
            } else {
                changeIcon.setIcon(Icons.DOT, Theme.muted());
                changeIcon.setRotation(0f);
            }
            if (changeRow.getVisibility() != View.VISIBLE
                    || changeAt != shownChangeAtMs) {
                shownChangeAtMs = changeAt;
                changeRow.setVisibility(View.VISIBLE);
                if (QuickPanel.animationsEnabled(this)) {
                    changeRow.setAlpha(0f);
                    changeRow.setTranslationY(dp(5));
                    changeRow.animate().alpha(1f).translationY(0f)
                            .setDuration(260)
                            .setInterpolator(new DecelerateInterpolator())
                            .start();
                    dotsView.pulse();
                } else {
                    changeRow.setAlpha(1f);
                    changeRow.setTranslationY(0f);
                }
            }
        } else if (changeRow.getVisibility() == View.VISIBLE) {
            if (QuickPanel.animationsEnabled(this)) {
                changeRow.animate().alpha(0f).translationY(-dp(3))
                        .setDuration(240)
                        .withEndAction(() -> {
                            changeRow.setVisibility(View.GONE);
                            changeRow.setAlpha(1f);
                            changeRow.setTranslationY(0f);
                        }).start();
            } else {
                changeRow.setVisibility(View.GONE);
            }
        }
    }

    /** Manual mode by readback, cached: detection can be privileged. */
    private int manualMode() {
        long now = System.currentTimeMillis();
        if (cachedMode != -2 && now - cachedModeAtMs < 5000L) return cachedMode;
        try { cachedMode = ModeController.currentRealMode(this); }
        catch (Exception e) { cachedMode = -1; }
        cachedModeAtMs = now;
        return cachedMode;
    }

    private double cpuTemp() {
        return Thermal.cpuCelsius(this);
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
