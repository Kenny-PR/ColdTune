package dev.kenjiro.coldtune;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.View;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.LinearInterpolator;

/**
 * Premium drawn icons for ColdTune (Kenjiro 2026-12-28): every icon in
 * the app and the quick panel is a Canvas vector path in one consistent
 * minimal line style — 2dp stroke, rounded caps/joins, aurora tint —
 * instead of emoji or text glyphs. One helper draws all of them so the
 * stroke weight and proportions match everywhere, including the sun /
 * speaker inside the pill sliders.
 */
final class Icons {

    static final int SNOW = 0;      // Cold
    static final int SCALES = 1;    // Balanced
    static final int BOLT = 2;      // Performance
    static final int CHIP = 3;      // Stock
    static final int FAN = 4;
    static final int LED = 5;
    static final int CAMERA = 6;
    static final int GRID = 7;      // Open app
    static final int GEAR = 8;
    static final int CHECK = 9;
    static final int BATTERY = 10;
    static final int CLOCK = 11;
    static final int BACK = 12;
    static final int CHEVRON = 13;
    static final int CLOSE = 14;
    static final int SUN = 15;
    static final int SPEAKER = 16;
    static final int DOT = 17;
    static final int THERMO = 18;
    static final int GAUGE = 19;    // power / watts
    static final int LAYERS = 20;   // overlay permission
    static final int ACCESS = 21;   // accessibility permission
    static final int BELL = 22;     // notifications permission
    static final int SHIELD = 23;   // safe by design
    static final int PANEL = 24;    // M1/M2 quick panel
    static final int BROOM = 25;    // Clear RAM
    static final int TARGET = 26;   // Auto FPS
    static final int MEMORY = 27;   // RAM usage
    static final int HUD = 28;      // FPS HUD overlay
    static final int DOWNLOAD = 29; // built-in updater
    static final int STICKS = 30;   // L3+R3 panel trigger
    static final int FLOATING = 31; // floating panel button
    static final int SLIDERS = 32;  // Custom tune

    /** Mode index -> icon type. */
    static final int[] MODE_ICON_TYPES = {SNOW, SCALES, BOLT, CHIP, TARGET, SLIDERS};

    private Icons() { }

    /**
     * Draw one icon centered at (cx, cy) inside a square of {@code size}
     * px. Coordinates are authored in a -1..1 unit box and scaled, so
     * every icon shares the same optical size and stroke weight.
     */
    static void draw(Canvas canvas, int type, float cx, float cy,
                     float size, int color, float density) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(color);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(Math.max(1.6f * density, size * 0.085f));
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeJoin(Paint.Join.ROUND);
        float u = size / 2f; // unit scale: -1..1 -> -u..u
        Path path = new Path();
        switch (type) {
            case SNOW: {
                for (int i = 0; i < 6; i++) {
                    double a = Math.PI / 3 * i - Math.PI / 2;
                    float dx = (float) Math.cos(a), dy = (float) Math.sin(a);
                    line(path, cx, cy, u, 0, 0, dx * 0.92f, dy * 0.92f);
                    // Two branch ticks near the tip of each spoke.
                    float bx = dx * 0.58f, by = dy * 0.58f;
                    for (int s = -1; s <= 1; s += 2) {
                        double ba = a + s * Math.PI * 0.78;
                        line(path, cx, cy, u, bx, by,
                                bx + (float) Math.cos(ba) * 0.34f,
                                by + (float) Math.sin(ba) * 0.34f);
                    }
                }
                canvas.drawPath(path, p);
                p.setStyle(Paint.Style.FILL);
                canvas.drawCircle(cx, cy, u * 0.13f, p);
                break;
            }
            case SCALES: {
                line(path, cx, cy, u, 0, -0.78f, 0, 0.62f);          // post
                line(path, cx, cy, u, -0.82f, -0.58f, 0.82f, -0.58f); // beam
                line(path, cx, cy, u, -0.34f, 0.82f, 0.34f, 0.82f);   // base
                line(path, cx, cy, u, 0, 0.62f, 0, 0.82f);
                for (int s = -1; s <= 1; s += 2) {
                    float px = s * 0.68f;
                    line(path, cx, cy, u, px, -0.58f, px - 0.26f, 0.08f);
                    line(path, cx, cy, u, px, -0.58f, px + 0.26f, 0.08f);
                    // Pan: shallow arc under the strings.
                    RectF pan = new RectF(cx + (px - 0.34f) * u, cy - 0.10f * u,
                            cx + (px + 0.34f) * u, cy + 0.34f * u);
                    path.arcTo(pan, 15f, 150f);
                }
                canvas.drawPath(path, p);
                p.setStyle(Paint.Style.FILL);
                canvas.drawCircle(cx, cy - 0.78f * u, u * 0.11f, p);
                break;
            }
            case BOLT: {
                path.moveTo(cx + 0.18f * u, cy - 0.95f * u);
                path.lineTo(cx - 0.52f * u, cy + 0.18f * u);
                path.lineTo(cx - 0.02f * u, cy + 0.18f * u);
                path.lineTo(cx - 0.18f * u, cy + 0.95f * u);
                path.lineTo(cx + 0.52f * u, cy - 0.18f * u);
                path.lineTo(cx + 0.02f * u, cy - 0.18f * u);
                path.close();
                p.setStyle(Paint.Style.FILL);
                canvas.drawPath(path, p);
                break;
            }
            case CHIP: {
                RectF body = new RectF(cx - 0.52f * u, cy - 0.52f * u,
                        cx + 0.52f * u, cy + 0.52f * u);
                canvas.drawRoundRect(body, u * 0.16f, u * 0.16f, p);
                RectF core = new RectF(cx - 0.22f * u, cy - 0.22f * u,
                        cx + 0.22f * u, cy + 0.22f * u);
                canvas.drawRoundRect(core, u * 0.08f, u * 0.08f, p);
                for (int i = -1; i <= 1; i++) {
                    float o = i * 0.34f;
                    line(path, cx, cy, u, o, -0.52f, o, -0.86f);
                    line(path, cx, cy, u, o, 0.52f, o, 0.86f);
                    line(path, cx, cy, u, -0.52f, o, -0.86f, o);
                    line(path, cx, cy, u, 0.52f, o, 0.86f, o);
                }
                canvas.drawPath(path, p);
                break;
            }
            case FAN: {
                // Three curved blades around a hub.
                for (int i = 0; i < 3; i++) {
                    double a = Math.PI * 2 / 3 * i - Math.PI / 2;
                    float dx = (float) Math.cos(a), dy = (float) Math.sin(a);
                    float px = -dy, py = dx; // perpendicular
                    Path blade = new Path();
                    blade.moveTo(cx + dx * 0.16f * u, cy + dy * 0.16f * u);
                    blade.quadTo(cx + (dx * 0.55f + px * 0.52f) * u,
                            cy + (dy * 0.55f + py * 0.52f) * u,
                            cx + dx * 0.92f * u, cy + dy * 0.92f * u);
                    blade.quadTo(cx + (dx * 0.62f - px * 0.30f) * u,
                            cy + (dy * 0.62f - py * 0.30f) * u,
                            cx + dx * 0.16f * u, cy + dy * 0.16f * u);
                    canvas.drawPath(blade, p);
                }
                p.setStyle(Paint.Style.FILL);
                canvas.drawCircle(cx, cy, u * 0.15f, p);
                break;
            }
            case LED: {
                // Analog stick: base ring, thumb cap, glow dots.
                canvas.drawCircle(cx, cy + 0.18f * u, u * 0.52f, p);
                canvas.drawCircle(cx, cy - 0.18f * u, u * 0.34f, p);
                line(path, cx, cy, u, 0, 0.16f, 0, 0.34f);
                canvas.drawPath(path, p);
                p.setStyle(Paint.Style.FILL);
                canvas.drawCircle(cx, cy - 0.18f * u, u * 0.10f, p);
                for (int i = 0; i < 4; i++) {
                    double a = Math.PI / 2 * i + Math.PI / 4;
                    canvas.drawCircle(cx + (float) Math.cos(a) * 0.88f * u,
                            cy + (float) Math.sin(a) * 0.88f * u, u * 0.07f, p);
                }
                break;
            }
            case CAMERA: {
                RectF body = new RectF(cx - 0.88f * u, cy - 0.52f * u,
                        cx + 0.88f * u, cy + 0.68f * u);
                canvas.drawRoundRect(body, u * 0.20f, u * 0.20f, p);
                path.moveTo(cx - 0.34f * u, cy - 0.52f * u);
                path.lineTo(cx - 0.20f * u, cy - 0.80f * u);
                path.lineTo(cx + 0.20f * u, cy - 0.80f * u);
                path.lineTo(cx + 0.34f * u, cy - 0.52f * u);
                canvas.drawPath(path, p);
                canvas.drawCircle(cx, cy + 0.08f * u, u * 0.34f, p);
                p.setStyle(Paint.Style.FILL);
                canvas.drawCircle(cx, cy + 0.08f * u, u * 0.12f, p);
                canvas.drawCircle(cx + 0.62f * u, cy - 0.28f * u, u * 0.07f, p);
                break;
            }
            case GRID: {
                for (int r = 0; r < 2; r++) {
                    for (int c = 0; c < 2; c++) {
                        float x = cx + (c == 0 ? -0.86f : 0.14f) * u;
                        float y = cy + (r == 0 ? -0.86f : 0.14f) * u;
                        RectF cell = new RectF(x, y, x + 0.72f * u, y + 0.72f * u);
                        canvas.drawRoundRect(cell, u * 0.18f, u * 0.18f, p);
                    }
                }
                break;
            }
            case GEAR: {
                for (int i = 0; i < 8; i++) {
                    double a = Math.PI / 4 * i;
                    float dx = (float) Math.cos(a), dy = (float) Math.sin(a);
                    line(path, cx, cy, u, dx * 0.58f, dy * 0.58f,
                            dx * 0.92f, dy * 0.92f);
                }
                p.setStrokeWidth(Math.max(2.6f * density, size * 0.13f));
                canvas.drawPath(path, p);
                p.setStrokeWidth(Math.max(1.6f * density, size * 0.085f));
                canvas.drawCircle(cx, cy, u * 0.56f, p);
                canvas.drawCircle(cx, cy, u * 0.20f, p);
                break;
            }
            case CHECK: {
                path.moveTo(cx - 0.72f * u, cy + 0.02f * u);
                path.lineTo(cx - 0.22f * u, cy + 0.52f * u);
                path.lineTo(cx + 0.74f * u, cy - 0.52f * u);
                p.setStrokeWidth(Math.max(2.2f * density, size * 0.11f));
                canvas.drawPath(path, p);
                break;
            }
            case BATTERY: {
                RectF body = new RectF(cx - 0.92f * u, cy - 0.44f * u,
                        cx + 0.68f * u, cy + 0.44f * u);
                canvas.drawRoundRect(body, u * 0.16f, u * 0.16f, p);
                line(path, cx, cy, u, 0.86f, -0.20f, 0.86f, 0.20f);
                canvas.drawPath(path, p);
                p.setStyle(Paint.Style.FILL);
                RectF level = new RectF(cx - 0.76f * u, cy - 0.28f * u,
                        cx + 0.18f * u, cy + 0.28f * u);
                canvas.drawRoundRect(level, u * 0.08f, u * 0.08f, p);
                break;
            }
            case CLOCK: {
                canvas.drawCircle(cx, cy, u * 0.86f, p);
                line(path, cx, cy, u, 0, 0, 0, -0.52f);
                line(path, cx, cy, u, 0, 0, 0.38f, 0.22f);
                canvas.drawPath(path, p);
                p.setStyle(Paint.Style.FILL);
                canvas.drawCircle(cx, cy, u * 0.08f, p);
                break;
            }
            case BACK: {
                path.moveTo(cx + 0.34f * u, cy - 0.72f * u);
                path.lineTo(cx - 0.40f * u, cy);
                path.lineTo(cx + 0.34f * u, cy + 0.72f * u);
                canvas.drawPath(path, p);
                break;
            }
            case CHEVRON: {
                path.moveTo(cx - 0.34f * u, cy - 0.72f * u);
                path.lineTo(cx + 0.40f * u, cy);
                path.lineTo(cx - 0.34f * u, cy + 0.72f * u);
                canvas.drawPath(path, p);
                break;
            }
            case CLOSE: {
                line(path, cx, cy, u, -0.58f, -0.58f, 0.58f, 0.58f);
                line(path, cx, cy, u, 0.58f, -0.58f, -0.58f, 0.58f);
                canvas.drawPath(path, p);
                break;
            }
            case SUN: {
                canvas.drawCircle(cx, cy, u * 0.42f, p);
                for (int i = 0; i < 8; i++) {
                    double a = Math.PI / 4 * i;
                    float dx = (float) Math.cos(a), dy = (float) Math.sin(a);
                    line(path, cx, cy, u, dx * 0.62f, dy * 0.62f,
                            dx * 0.92f, dy * 0.92f);
                }
                canvas.drawPath(path, p);
                break;
            }
            case SPEAKER: {
                path.moveTo(cx - 0.82f * u, cy - 0.28f * u);
                path.lineTo(cx - 0.42f * u, cy - 0.28f * u);
                path.lineTo(cx + 0.10f * u, cy - 0.78f * u);
                path.lineTo(cx + 0.10f * u, cy + 0.78f * u);
                path.lineTo(cx - 0.42f * u, cy + 0.28f * u);
                path.lineTo(cx - 0.82f * u, cy + 0.28f * u);
                path.close();
                p.setStyle(Paint.Style.FILL);
                canvas.drawPath(path, p);
                p.setStyle(Paint.Style.STROKE);
                RectF wave1 = new RectF(cx - 0.05f * u, cy - 0.42f * u,
                        cx + 0.62f * u, cy + 0.42f * u);
                path.reset();
                // forceMoveTo: without it arcTo draws a straight
                // connector from the end of wave1 to the start of
                // wave2 — the weird diagonal line across the waves.
                path.arcTo(wave1, -55f, 110f, true);
                RectF wave2 = new RectF(cx + 0.02f * u, cy - 0.72f * u,
                        cx + 0.98f * u, cy + 0.72f * u);
                path.arcTo(wave2, -55f, 110f, true);
                canvas.drawPath(path, p);
                break;
            }
            case DOT: {
                p.setStyle(Paint.Style.FILL);
                canvas.drawCircle(cx, cy, u * 0.42f, p);
                break;
            }
            case THERMO: {
                RectF tube = new RectF(cx - 0.20f * u, cy - 0.88f * u,
                        cx + 0.20f * u, cy + 0.42f * u);
                canvas.drawRoundRect(tube, u * 0.20f, u * 0.20f, p);
                canvas.drawCircle(cx, cy + 0.52f * u, u * 0.40f, p);
                p.setStyle(Paint.Style.FILL);
                canvas.drawCircle(cx, cy + 0.52f * u, u * 0.18f, p);
                RectF mercury = new RectF(cx - 0.07f * u, cy - 0.30f * u,
                        cx + 0.07f * u, cy + 0.44f * u);
                canvas.drawRoundRect(mercury, u * 0.07f, u * 0.07f, p);
                break;
            }
            case GAUGE: {
                RectF arc = new RectF(cx - 0.84f * u, cy - 0.84f * u,
                        cx + 0.84f * u, cy + 0.84f * u);
                path.arcTo(arc, 135f, 270f);
                canvas.drawPath(path, p);
                path.reset();
                line(path, cx, cy, u, 0, 0, 0.46f, -0.46f);
                canvas.drawPath(path, p);
                p.setStyle(Paint.Style.FILL);
                canvas.drawCircle(cx, cy, u * 0.11f, p);
                break;
            }

            case LAYERS: {
                RectF back = new RectF(cx - 0.82f * u, cy - 0.30f * u,
                        cx + 0.30f * u, cy + 0.82f * u);
                canvas.drawRoundRect(back, u * 0.18f, u * 0.18f, p);
                RectF front = new RectF(cx - 0.30f * u, cy - 0.82f * u,
                        cx + 0.82f * u, cy + 0.30f * u);
                canvas.drawRoundRect(front, u * 0.18f, u * 0.18f, p);
                break;
            }
            case ACCESS: {
                canvas.drawCircle(cx, cy, u * 0.90f, p);
                p.setStyle(Paint.Style.FILL);
                canvas.drawCircle(cx, cy - 0.48f * u, u * 0.14f, p);
                p.setStyle(Paint.Style.STROKE);
                line(path, cx, cy, u, -0.52f, -0.18f, 0.52f, -0.18f);
                line(path, cx, cy, u, 0, -0.18f, 0, 0.28f);
                line(path, cx, cy, u, 0, 0.28f, -0.38f, 0.72f);
                line(path, cx, cy, u, 0, 0.28f, 0.38f, 0.72f);
                canvas.drawPath(path, p);
                break;
            }
            case BELL: {
                path.moveTo(cx - 0.62f * u, cy + 0.48f * u);
                path.lineTo(cx - 0.62f * u, cy - 0.08f * u);
                path.arcTo(new RectF(cx - 0.62f * u, cy - 0.86f * u,
                        cx + 0.62f * u, cy + 0.38f * u), 180f, 180f);
                path.lineTo(cx + 0.62f * u, cy + 0.48f * u);
                line(path, cx, cy, u, -0.82f, 0.48f, 0.82f, 0.48f);
                canvas.drawPath(path, p);
                p.setStyle(Paint.Style.FILL);
                canvas.drawCircle(cx, cy + 0.78f * u, u * 0.11f, p);
                break;
            }
            case SHIELD: {
                path.moveTo(cx, cy - 0.92f * u);
                path.lineTo(cx + 0.72f * u, cy - 0.58f * u);
                path.lineTo(cx + 0.72f * u, cy + 0.08f * u);
                path.quadTo(cx + 0.72f * u, cy + 0.66f * u, cx, cy + 0.94f * u);
                path.quadTo(cx - 0.72f * u, cy + 0.66f * u,
                        cx - 0.72f * u, cy + 0.08f * u);
                path.lineTo(cx - 0.72f * u, cy - 0.58f * u);
                path.close();
                canvas.drawPath(path, p);
                path.reset();
                path.moveTo(cx - 0.36f * u, cy + 0.02f * u);
                path.lineTo(cx - 0.10f * u, cy + 0.30f * u);
                path.lineTo(cx + 0.42f * u, cy - 0.30f * u);
                canvas.drawPath(path, p);
                break;
            }
            case PANEL: {
                RectF body = new RectF(cx - 0.90f * u, cy - 0.58f * u,
                        cx + 0.90f * u, cy + 0.58f * u);
                canvas.drawRoundRect(body, u * 0.30f, u * 0.30f, p);
                p.setStyle(Paint.Style.FILL);
                for (int i = -1; i <= 1; i++) {
                    canvas.drawCircle(cx + i * 0.42f * u, cy, u * 0.10f, p);
                }
                break;
            }
            case BROOM: {
                // Broom: diagonal handle, head band, fanned bristles.
                line(path, cx, cy, u, 0.62f, -0.92f, -0.02f, -0.02f);
                line(path, cx, cy, u, -0.30f, -0.30f, 0.30f, 0.30f);
                line(path, cx, cy, u, -0.02f, -0.02f, -0.78f, 0.62f);
                line(path, cx, cy, u, 0.06f, 0.10f, -0.48f, 0.86f);
                line(path, cx, cy, u, 0.16f, 0.22f, -0.12f, 0.94f);
                line(path, cx, cy, u, 0.28f, 0.34f, 0.28f, 0.94f);
                canvas.drawPath(path, p);
                break;
            }
            case TARGET: {
                // Concentric target rings + center dot.
                canvas.drawCircle(cx, cy, u * 0.88f, p);
                canvas.drawCircle(cx, cy, u * 0.52f, p);
                Paint dot = new Paint(Paint.ANTI_ALIAS_FLAG);
                dot.setColor(color);
                dot.setStyle(Paint.Style.FILL);
                canvas.drawCircle(cx, cy, u * 0.16f, dot);
                break;
            }
            case MEMORY: {
                // RAM stick: long board, three chips, contact pins.
                RectF board = new RectF(cx - u * 0.92f, cy - u * 0.52f,
                        cx + u * 0.92f, cy + u * 0.42f);
                canvas.drawRoundRect(board, u * 0.14f, u * 0.14f, p);
                for (int i = -1; i <= 1; i++) {
                    float chipCx = cx + i * u * 0.52f;
                    RectF chip = new RectF(chipCx - u * 0.17f,
                            cy - u * 0.28f, chipCx + u * 0.17f,
                            cy + u * 0.16f);
                    canvas.drawRoundRect(chip, u * 0.06f, u * 0.06f, p);
                }
                for (int i = 0; i < 6; i++) {
                    float pinX = cx + (-0.72f + i * 0.29f) * u;
                    line(path, cx, cy, u,
                            (pinX - cx) / u, 0.42f,
                            (pinX - cx) / u, 0.78f);
                }
                canvas.drawPath(path, p);
                break;
            }
            case HUD: {
                // Corner overlay card with a frame-pacing pulse.
                RectF card = new RectF(cx - 0.92f * u, cy - 0.62f * u,
                        cx + 0.92f * u, cy + 0.62f * u);
                canvas.drawRoundRect(card, u * 0.22f, u * 0.22f, p);
                path.moveTo(cx - 0.62f * u, cy + 0.18f * u);
                path.lineTo(cx - 0.30f * u, cy + 0.18f * u);
                path.lineTo(cx - 0.12f * u, cy - 0.34f * u);
                path.lineTo(cx + 0.10f * u, cy + 0.34f * u);
                path.lineTo(cx + 0.28f * u, cy + 0.02f * u);
                path.lineTo(cx + 0.62f * u, cy + 0.02f * u);
                canvas.drawPath(path, p);
                p.setStyle(Paint.Style.FILL);
                canvas.drawCircle(cx + 0.62f * u, cy - 0.34f * u,
                        u * 0.09f, p);
                break;
            }
            case DOWNLOAD: {
                // Arrow dropping into a tray.
                path.moveTo(cx, cy - 0.85f * u);
                path.lineTo(cx, cy + 0.28f * u);
                path.moveTo(cx - 0.38f * u, cy - 0.08f * u);
                path.lineTo(cx, cy + 0.32f * u);
                path.lineTo(cx + 0.38f * u, cy - 0.08f * u);
                path.moveTo(cx - 0.82f * u, cy + 0.42f * u);
                path.lineTo(cx - 0.82f * u, cy + 0.82f * u);
                path.lineTo(cx + 0.82f * u, cy + 0.82f * u);
                path.lineTo(cx + 0.82f * u, cy + 0.42f * u);
                canvas.drawPath(path, p);
                break;
            }
            case STICKS: {
                // Two stick caps side by side, pressed together.
                for (int side = -1; side <= 1; side += 2) {
                    float sx = cx + side * 0.46f * u;
                    canvas.drawCircle(sx, cy + 0.22f * u, u * 0.40f, p);
                    canvas.drawCircle(sx, cy - 0.20f * u, u * 0.27f, p);
                    line(path, cx, cy, u, side * 0.46f, -0.02f,
                            side * 0.46f, 0.14f);
                    p.setStyle(Paint.Style.FILL);
                    canvas.drawCircle(sx, cy - 0.20f * u, u * 0.08f, p);
                    p.setStyle(Paint.Style.STROKE);
                }
                canvas.drawPath(path, p);
                break;
            }
            case FLOATING: {
                // Small glass circle floating over a screen corner.
                RectF screen = new RectF(cx - 0.92f * u, cy - 0.62f * u,
                        cx + 0.92f * u, cy + 0.62f * u);
                canvas.drawRoundRect(screen, u * 0.20f, u * 0.20f, p);
                canvas.drawCircle(cx + 0.48f * u, cy + 0.18f * u, u * 0.30f, p);
                p.setStyle(Paint.Style.FILL);
                canvas.drawCircle(cx + 0.48f * u, cy + 0.18f * u, u * 0.10f, p);
                break;
            }
            case SLIDERS: {
                // Three tune sliders with knobs at different spots.
                float[] ys = {-0.55f, 0f, 0.55f};
                float[] kx = {-0.25f, 0.35f, -0.45f};
                for (int i = 0; i < 3; i++) {
                    canvas.drawLine(cx - 0.85f * u, cy + ys[i] * u,
                            cx + 0.85f * u, cy + ys[i] * u, p);
                    p.setStyle(Paint.Style.FILL);
                    canvas.drawCircle(cx + kx[i] * u, cy + ys[i] * u,
                            u * 0.17f, p);
                    p.setStyle(Paint.Style.STROKE);
                }
                break;
            }
            default:
                break;
        }
    }

    private static void line(Path path, float cx, float cy, float u,
                             float x1, float y1, float x2, float y2) {
        path.moveTo(cx + x1 * u, cy + y1 * u);
        path.lineTo(cx + x2 * u, cy + y2 * u);
    }

    /** A View that draws one premium icon; tint and type are settable. */
    static final class IconView extends View {
        private int type;
        private int color;
        private ValueAnimator spinAnim;
        private long spinDurationMs = 2400;
        // Animations2 (code97): toggle morph fill 0..1 and
        // apply-check draw progress 0..1.
        private float morph;
        private float morphTarget = -1f;
        private ValueAnimator morphAnim;
        private float checkProgress = 1f;
        private ValueAnimator checkAnim;

        IconView(Context context, int type, int color) {
            super(context);
            this.type = type;
            this.color = color;
            setFocusable(false);
            setClickable(false);
        }

        void setIcon(int type, int color) {
            this.type = type;
            this.color = color;
            invalidate();
        }

        void setTint(int color) {
            this.color = color;
            invalidate();
        }

        /** Toggle morph: icon fills in as its pill slides. */
        void setMorph(boolean on, boolean animate) {
            float target = on ? 1f : 0f;
            if (animate && morphTarget == target
                    && morphAnim != null && morphAnim.isRunning()) return;
            morphTarget = target;
            if (morphAnim != null) { morphAnim.cancel(); morphAnim = null; }
            if (!animate || morph == target) {
                morph = target; invalidate(); return;
            }
            final float from = morph;
            morphAnim = ValueAnimator.ofFloat(0f, 1f);
            morphAnim.setDuration(380);
            morphAnim.setInterpolator(new DecelerateInterpolator());
            morphAnim.addUpdateListener(a -> {
                morph = from + (target - from) * (float) a.getAnimatedValue();
                invalidate();
            });
            morphAnim.start();
        }

        /** Check draws itself stroke by stroke (verified apply). */
        void setCheckDraw(boolean animate) {
            if (checkAnim != null) { checkAnim.cancel(); checkAnim = null; }
            if (!animate) { checkProgress = 1f; invalidate(); return; }
            checkProgress = 0f; invalidate();
            checkAnim = ValueAnimator.ofFloat(0f, 1f);
            checkAnim.setDuration(520);
            checkAnim.setInterpolator(new DecelerateInterpolator());
            checkAnim.addUpdateListener(a -> {
                checkProgress = (float) a.getAnimatedValue();
                invalidate();
            });
            checkAnim.start();
        }

        /** Fan spin at a speed; caller stops it on submenu exit. */
        void setSpinning(boolean spinning, long durationMs) {
            if (spinning && spinAnim != null && spinAnim.isRunning()
                    && spinDurationMs == durationMs) return;
            spinDurationMs = durationMs;
            if (spinning && spinAnim != null && spinAnim.isRunning()) {
                // Speed changed mid-spin (code98): the old code fell
                // through to setSpinning(true), which returns early
                // while running, so the new speed never took effect
                // until the submenu was left and re-entered. Restart
                // from the current rotation at the new duration.
                spinAnim.cancel();
                spinAnim = null;
            }
            setSpinning(spinning);
        }

        /** Slow fan spin, only while its submenu is open. */
        void setSpinning(boolean spinning) {
            if (spinning) {
                if (spinAnim != null && spinAnim.isRunning()) return;
                spinAnim = ValueAnimator.ofFloat(getRotation(), getRotation() + 360f);
                spinAnim.setDuration(spinDurationMs);
                spinAnim.setInterpolator(new LinearInterpolator());
                spinAnim.setRepeatCount(ValueAnimator.INFINITE);
                spinAnim.addUpdateListener(a -> setRotation((float) a.getAnimatedValue()));
                spinAnim.start();
            } else {
                if (spinAnim != null) spinAnim.cancel();
                setRotation(0f);
            }
        }

        @Override protected void onDetachedFromWindow() {
            if (spinAnim != null) spinAnim.cancel();
            if (morphAnim != null) morphAnim.cancel();
            if (checkAnim != null) checkAnim.cancel();
            super.onDetachedFromWindow();
        }

        @Override protected void onDraw(Canvas canvas) {
            float size = Math.min(getWidth(), getHeight()) * 0.92f;
            if (size <= 0) return;
            float density = getResources().getDisplayMetrics().density;
            float cx = getWidth() / 2f, cy = getHeight() / 2f;
            if (morph > 0.01f) {
                // Filled glow disc + filled silhouette under the
                // line icon: shield/eye/cache read ON at a glance,
                // text pill still carries the state too.
                Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
                fill.setStyle(Paint.Style.FILL);
                fill.setColor(Color.argb(Math.round(64 * morph),
                        Color.red(color), Color.green(color), Color.blue(color)));
                canvas.drawCircle(cx, cy, size * 0.50f, fill);
                fill.setColor(Color.argb(Math.round(150 * morph),
                        Color.red(color), Color.green(color), Color.blue(color)));
                float u = size / 2f;
                Path sil = new Path();
                if (type == SHIELD) {
                    sil.moveTo(cx, cy - 0.92f * u);
                    sil.lineTo(cx + 0.72f * u, cy - 0.58f * u);
                    sil.lineTo(cx + 0.72f * u, cy + 0.08f * u);
                    sil.quadTo(cx + 0.72f * u, cy + 0.66f * u, cx, cy + 0.94f * u);
                    sil.quadTo(cx - 0.72f * u, cy + 0.66f * u,
                            cx - 0.72f * u, cy + 0.08f * u);
                    sil.lineTo(cx - 0.72f * u, cy - 0.58f * u);
                    sil.close();
                    canvas.drawPath(sil, fill);
                } else if (type == HUD || type == MEMORY || type == PANEL) {
                    RectF card = new RectF(cx - 0.88f * u, cy - 0.60f * u,
                            cx + 0.88f * u, cy + 0.60f * u);
                    canvas.drawRoundRect(card, u * 0.22f, u * 0.22f, fill);
                } else if (type == LED || type == FLOATING || type == STICKS) {
                    canvas.drawCircle(cx, cy, u * 0.62f, fill);
                }
            }
            if (type == CHECK && checkProgress < 1f) {
                // Partial polyline: short arm, then long arm.
                float u = size / 2f;
                float ax = cx - 0.72f * u, ay = cy + 0.02f * u;
                float bx = cx - 0.22f * u, by = cy + 0.52f * u;
                float ex = cx + 0.74f * u, ey = cy - 0.52f * u;
                float l1 = (float) Math.hypot(bx - ax, by - ay);
                float l2 = (float) Math.hypot(ex - bx, ey - by);
                float done = checkProgress * (l1 + l2);
                Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
                p.setColor(color);
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeCap(Paint.Cap.ROUND);
                p.setStrokeJoin(Paint.Join.ROUND);
                p.setStrokeWidth(Math.max(2.2f * density, size * 0.11f));
                Path path = new Path();
                path.moveTo(ax, ay);
                if (done <= l1) {
                    float t = l1 > 0 ? done / l1 : 0f;
                    path.lineTo(ax + (bx - ax) * t, ay + (by - ay) * t);
                } else {
                    path.lineTo(bx, by);
                    float t = l2 > 0 ? (done - l1) / l2 : 0f;
                    path.lineTo(bx + (ex - bx) * t, by + (ey - by) * t);
                }
                canvas.drawPath(path, p);
                return;
            }
            Icons.draw(canvas, type, cx, cy, size, color, density);
        }
    }

    /**
     * Eight Auto step dots, no words: filled up to the current step,
     * current dot larger with a small marker above it. Shared by the
     * HUD and the M1/M2 panel so both read the same at a glance.
     */
    static final class StepDotsView extends View {
        private int step = 2;
        private int accent;
        private int accent2;
        private int muted;
        private float pulse = 1f;
        private ValueAnimator pulseAnim;
        // Animations2 (code97): step wave + brief arrow cue.
        private float waveFrom = -1f;
        private float waveTo = -1f;
        private float waveT = 1f;
        private ValueAnimator waveAnim;

        StepDotsView(Context context, int accent, int accent2, int muted) {
            super(context);
            this.accent = accent;
            this.accent2 = accent2;
            this.muted = muted;
            setFocusable(false);
            setClickable(false);
        }

        void setStep(int step, int accent, int accent2, int muted) {
            this.step = Math.max(0, Math.min(7, step));
            this.accent = accent;
            this.accent2 = accent2;
            this.muted = muted;
            invalidate();
        }

        /** Dots light in a wave from old step to new, arrow cue. */
        void wave(int fromStep, int toStep, boolean animate) {
            step = Math.max(0, Math.min(7, toStep));
            if (waveAnim != null) { waveAnim.cancel(); waveAnim = null; }
            if (!animate || fromStep < 0 || fromStep == toStep) {
                waveFrom = waveTo = step; waveT = 1f;
                if (animate) pulse(); else invalidate();
                return;
            }
            waveFrom = Math.max(0, Math.min(7, fromStep));
            waveTo = step;
            waveT = 0f;
            int dist = Math.abs(toStep - fromStep);
            waveAnim = ValueAnimator.ofFloat(0f, 1f);
            waveAnim.setDuration(260 + 80L * dist);
            waveAnim.setInterpolator(new DecelerateInterpolator());
            waveAnim.addUpdateListener(a -> {
                waveT = (float) a.getAnimatedValue();
                invalidate();
            });
            waveAnim.start();
        }

        void pulse() {
            if (pulseAnim != null) pulseAnim.cancel();
            pulseAnim = ValueAnimator.ofFloat(1.9f, 1f);
            pulseAnim.setDuration(650);
            pulseAnim.addUpdateListener(a -> {
                pulse = (float) a.getAnimatedValue();
                invalidate();
            });
            pulseAnim.start();
        }

        @Override protected void onDetachedFromWindow() {
            if (pulseAnim != null) pulseAnim.cancel();
            if (waveAnim != null) waveAnim.cancel();
            super.onDetachedFromWindow();
        }

        @Override protected void onDraw(Canvas canvas) {
            float density = getResources().getDisplayMetrics().density;
            float slot = getWidth() / 8f;
            float cy = getHeight() * 0.62f;
            Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeWidth(Math.max(1.5f * density, getHeight() * 0.07f));
            paint.setColor(Color.argb(70, Color.red(muted), Color.green(muted), Color.blue(muted)));
            canvas.drawLine(slot * 0.5f, cy, getWidth() - slot * 0.5f, cy, paint);
            paint.setStyle(Paint.Style.FILL);
            // Wave: effective step sweeps from old to new so dots
            // light one after another in the change direction.
            float effStep = waveT >= 1f || waveFrom < 0 ? step
                    : waveFrom + (waveTo - waveFrom) * waveT;
            int effCurrent = Math.round(effStep);
            for (int i = 0; i < 8; i++) {
                float cx = slot * (i + 0.5f);
                boolean current = i == effCurrent;
                boolean filled = i < effStep - 0.5f;
                float near = Math.max(0f, 1f - Math.abs(i - effStep));
                float r = getHeight() * (0.13f + 0.07f * near
                        * (waveT < 1f ? 1f : pulse));
                paint.setColor(current ? accent : filled ? accent2
                        : Color.argb(110, Color.red(muted), Color.green(muted), Color.blue(muted)));
                canvas.drawCircle(cx, cy, r, paint);
                if (i == step) {
                    Path marker = new Path();
                    float mw = getHeight() * 0.16f;
                    float my = cy - getHeight() * 0.34f;
                    marker.moveTo(cx - mw, my - mw);
                    marker.lineTo(cx + mw, my - mw);
                    marker.lineTo(cx, my);
                    marker.close();
                    paint.setColor(accent);
                    canvas.drawPath(marker, paint);
                }
            }
            // Brief arrow cue while the wave runs: up = more
            // power, down = colder. Gone when the wave settles.
            if (waveT < 1f && waveTo != waveFrom) {
                float alpha = (float) Math.sin(waveT * Math.PI);
                float cx = slot * (step + 0.5f);
                float mw = getHeight() * 0.20f;
                boolean up = waveTo > waveFrom;
                float baseY = up ? getHeight() * 0.16f
                        : getHeight() * 0.94f;
                Path arrow = new Path();
                if (up) {
                    arrow.moveTo(cx - mw, baseY + mw);
                    arrow.lineTo(cx + mw, baseY + mw);
                    arrow.lineTo(cx, baseY - mw * 0.4f);
                } else {
                    arrow.moveTo(cx - mw, baseY - mw);
                    arrow.lineTo(cx + mw, baseY - mw);
                    arrow.lineTo(cx, baseY + mw * 0.4f);
                }
                arrow.close();
                paint.setColor(Color.argb(Math.round(230 * alpha),
                        Color.red(accent), Color.green(accent),
                        Color.blue(accent)));
                canvas.drawPath(arrow, paint);
            }
        }
    }

    /**
     * Hero temperature arc (code97): thin arc fills with heat and
     * shifts accent -> amber -> red. Display only; the scale is a
     * reading aid, never a safety limit ColdTune enforces. Updates
     * only on the existing stats tick, no idle animation.
     */
    static final class TempArcView extends View {
        private float shownTemp = -1f;
        private int accent;
        private int muted;
        private int textColor = Color.WHITE;
        private String label = "CPU °C";
        private ValueAnimator anim;

        TempArcView(Context context, int accent, int muted) {
            super(context);
            this.accent = accent;
            this.muted = muted;
            setFocusable(false);
            setClickable(false);
            setImportantForAccessibility(
                    View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        }

        /** Number + tiny label drawn inside the arc (code98), so
         *  the arc reads as temperature without a separate number. */
        void setArcText(int textColor, String label) {
            this.textColor = textColor;
            this.label = label;
            setContentDescription(label + " temperature"
                    + (shownTemp >= 0
                    ? " " + Math.round(shownTemp) + " degrees" : ""));
            invalidate();
        }

        void setTemp(double celsius, boolean animate,
                     int accent, int muted) {
            this.accent = accent;
            this.muted = muted;
            if (anim != null) { anim.cancel(); anim = null; }
            if (celsius < 0) { shownTemp = -1f; invalidate(); return; }
            float target = (float) celsius;
            if (!animate || shownTemp < 0
                    || Math.abs(target - shownTemp) < 0.5f) {
                shownTemp = target; invalidate(); return;
            }
            final float from = shownTemp;
            anim = ValueAnimator.ofFloat(0f, 1f);
            anim.setDuration(700);
            anim.setInterpolator(new DecelerateInterpolator());
            anim.addUpdateListener(a -> {
                shownTemp = from + (target - from)
                        * (float) a.getAnimatedValue();
                invalidate();
            });
            anim.start();
        }

        @Override protected void onDetachedFromWindow() {
            if (anim != null) anim.cancel();
            super.onDetachedFromWindow();
        }

        @Override protected void onDraw(Canvas canvas) {
            float size = Math.min(getWidth(), getHeight());
            if (size <= 0) return;
            float cx = getWidth() / 2f, cy = getHeight() / 2f;
            float density = getResources().getDisplayMetrics().density;
            float r = size / 2f - Math.max(2f * density, size * 0.06f);
            RectF arc = new RectF(cx - r, cy - r, cx + r, cy + r);
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setStrokeWidth(Math.max(2.4f * density, size * 0.085f));
            p.setColor(Color.argb(70, Color.red(muted),
                    Color.green(muted), Color.blue(muted)));
            canvas.drawArc(arc, 135f, 270f, false, p);
            float frac = shownTemp < 0 ? 0f : Math.max(0f, Math.min(1f,
                    (shownTemp - 25f) / 65f));
            int amber = Color.rgb(255, 180, 84);
            int red = Color.rgb(255, 79, 79);
            int col = shownTemp <= 45f ? accent
                    : shownTemp <= 65f
                    ? Theme.blend(accent, amber, (shownTemp - 45f) / 20f)
                    : Theme.blend(amber, red,
                            Math.min(1f, (shownTemp - 65f) / 20f));
            p.setColor(col);
            canvas.drawArc(arc, 135f, 270f * frac, false, p);
            // Number inside the arc (code98): "42°" centered, tiny
            // CPU/BATTERY label under it. shownTemp animates, so the
            // number ticks with the arc fill.
            Paint t = new Paint(Paint.ANTI_ALIAS_FLAG);
            t.setTextAlign(Paint.Align.CENTER);
            t.setFakeBoldText(true);
            t.setColor(textColor);
            t.setTextSize(size * 0.34f);
            String num = shownTemp < 0 ? "—°"
                    : Math.round(shownTemp) + "°";
            Paint.FontMetrics fm = t.getFontMetrics();
            float baseline = cy - size * 0.02f
                    - (fm.ascent + fm.descent) / 2f;
            canvas.drawText(num, cx, baseline, t);
            t.setFakeBoldText(false);
            t.setColor(muted);
            // "CPU °C" tiny under number (approved mockup); shrink
            // the longer BATTERY °C so it stays inside the arc.
            t.setTextSize(size * 0.16f
                    * Math.min(1f, 6f / Math.max(6, label.length())));
            canvas.drawText(label, cx, cy + size * 0.30f, t);
        }
    }

    /** Circular reveal overlay for theme commit (code97). */
    static final class RevealView extends View {
        private float cx, cy, radius;
        private int fillColor;
        private int ringColor;

        RevealView(Context context) {
            super(context);
            setFocusable(false);
            setClickable(false);
            setImportantForAccessibility(
                    View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        }

        void setReveal(float cx, float cy, float radius,
                       int fillColor, int ringColor) {
            this.cx = cx; this.cy = cy; this.radius = radius;
            this.fillColor = fillColor; this.ringColor = ringColor;
            invalidate();
        }

        @Override protected void onDraw(Canvas canvas) {
            if (radius <= 0) return;
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            p.setStyle(Paint.Style.FILL);
            p.setColor(fillColor);
            canvas.drawCircle(cx, cy, radius, p);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(3f * getResources()
                    .getDisplayMetrics().density);
            p.setColor(ringColor);
            canvas.drawCircle(cx, cy, radius, p);
        }
    }
}
