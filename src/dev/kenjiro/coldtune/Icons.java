package dev.kenjiro.coldtune;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.view.View;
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

    /** Mode index -> icon type. */
    static final int[] MODE_ICON_TYPES = {SNOW, SCALES, BOLT, CHIP, TARGET};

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

        /** Slow fan spin, only while its submenu is open. */
        void setSpinning(boolean spinning) {
            if (spinning) {
                if (spinAnim != null && spinAnim.isRunning()) return;
                spinAnim = ValueAnimator.ofFloat(getRotation(), getRotation() + 360f);
                spinAnim.setDuration(2400);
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
            super.onDetachedFromWindow();
        }

        @Override protected void onDraw(Canvas canvas) {
            float size = Math.min(getWidth(), getHeight()) * 0.92f;
            if (size <= 0) return;
            float density = getResources().getDisplayMetrics().density;
            Icons.draw(canvas, type, getWidth() / 2f, getHeight() / 2f,
                    size, color, density);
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
            for (int i = 0; i < 8; i++) {
                float cx = slot * (i + 0.5f);
                boolean current = i == step;
                boolean filled = i < step;
                float r = getHeight() * (current ? 0.20f * pulse : 0.13f);
                paint.setColor(current ? accent : filled ? accent2
                        : Color.argb(110, Color.red(muted), Color.green(muted), Color.blue(muted)));
                canvas.drawCircle(cx, cy, r, paint);
                if (current) {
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
        }
    }
}
