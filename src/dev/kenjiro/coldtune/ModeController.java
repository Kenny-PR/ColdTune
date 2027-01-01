package dev.kenjiro.coldtune;

import android.content.ComponentName;
import android.content.Context;
import android.content.SharedPreferences;
import android.provider.Settings;
import android.service.quicksettings.TileService;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Shared mode bookkeeping for app / QS tile / notification / boot.
 *
 * Persists two things the engine does not own:
 *  - "bootReapply": opt-in toggle (default OFF).
 *  - "lastMode": last VERIFIED applied mode id; Stock clears it, so boot
 *    reapply never resurrects a mode the user already turned off.
 * All tuning still goes through TuneEngine; this class only records
 * verified outcomes and asks the QS tile to refresh.
 */
public final class ModeController {

    private static final String PREFS = "coldtune_prefs";
    private static final String KEY_BOOT = "bootReapply";
    private static final String KEY_LAST = "lastMode";
    // Custom crash safety (Kenjiro code94): Custom is NEVER
    // reapplied after a device reboot. The boot count when Custom
    // was verified (and while its apply is pending) must match
    // the current boot, or desired mode falls back to Stock.
    private static final String KEY_CUSTOM_BOOT = "customBootCount";
    private static final String KEY_CUSTOM_PENDING_BOOT =
            "customApplyPendingBootCount";
    private static final String KEY_CUSTOM_NOTICE =
            "customRestartNotice";
    public static final String CUSTOM_RESTART_NOTICE =
            "Custom was not reapplied after restart. Started in Stock.";

    public static int bootCount(Context ctx) {
        try {
            return Settings.Global.getInt(ctx.getContentResolver(),
                    Settings.Global.BOOT_COUNT, -1);
        } catch (Exception e) {
            return -1;
        }
    }

    /** True when Custom was verified/pending in a previous boot:
     *  console crashed, rebooted, or lost power with Custom
     *  active or mid-apply. Same-boot app kills are NOT blocked:
     *  helper-script revival still reapplies Custom. */
    public static boolean customBlockedAfterRestart(Context ctx) {
        int cur = bootCount(ctx);
        if (cur < 0) return false; // BootReceiver clearing is fallback
        int applied = prefs(ctx).getInt(KEY_CUSTOM_BOOT, -1);
        int pending = prefs(ctx).getInt(KEY_CUSTOM_PENDING_BOOT, -1);
        return (applied >= 0 && applied != cur)
                || (pending >= 0 && pending != cur);
    }

    /** Record the Stock fallback once: keep the saved Custom
     *  profile values, clear Custom as desired/active target,
     *  leave a plain notice for app/panel to show. */
    public static synchronized boolean noteCustomRestartFallback(Context ctx) {
        SharedPreferences p = prefs(ctx);
        boolean wasCustom = TuneEngine.CUSTOM_ID.equals(
                p.getString(KEY_LAST, ""))
                || TuneEngine.CUSTOM_ID.equals(
                        TuneEngine.loadState(ctx).activeModeId)
                || p.getInt(KEY_CUSTOM_PENDING_BOOT, -1) >= 0;
        if (!wasCustom && !customBlockedAfterRestart(ctx)) return false;
        p.edit().putString(KEY_LAST, "")
                .putInt(KEY_CUSTOM_PENDING_BOOT, -1)
                .putBoolean(KEY_CUSTOM_NOTICE, true)
                .apply();
        return true;
    }

    public static boolean consumeCustomRestartNotice(Context ctx) {
        SharedPreferences p = prefs(ctx);
        if (!p.getBoolean(KEY_CUSTOM_NOTICE, false)) return false;
        p.edit().putBoolean(KEY_CUSTOM_NOTICE, false).apply();
        return true;
    }

    /** BootReceiver entry: Custom after restart -> Stock. */
    public static boolean handleCustomAfterBoot(Context ctx) {
        if (!customBlockedAfterRestart(ctx)
                && lastMode(ctx) != TuneEngine.MODE_CUSTOM
                && prefs(ctx).getInt(KEY_CUSTOM_PENDING_BOOT, -1) < 0) {
            return false;
        }
        boolean noted = noteCustomRestartFallback(ctx);
        if (noted) {
            String prev = TuneEngine.loadActionLog(ctx);
            TuneEngine.saveActionLog(ctx, (prev == null ? "" : prev)
                    + CUSTOM_RESTART_NOTICE
                    + " Custom profile kept; press Custom to reapply.\n");
        }
        return noted;
    }

    /** Shared with the engine: true while any apply/restore runs
     *  (app, tile, boot, notification). Detection reads it to avoid
     *  mutating state mid-apply; UI shows "Applying your mode…". */
    public static final AtomicBoolean APPLYING = TuneEngine.APPLY_IN_PROGRESS;

    private ModeController() { }

    /** English mode names (engine ids/logic unchanged). */
    public static final String[] MODE_NAMES_EN = {"Cold", "Balanced", "Performance", "Stock", "Auto", "Custom"};

    public static String modeName(int mode) {
        return mode >= 0 && mode < MODE_NAMES_EN.length ? MODE_NAMES_EN[mode] : "Unknown";
    }

    private static final String[][] EN_REPLACEMENTS = {
            {"ColdTune MVP 4 modos + diagnóstico", "ColdTune report"},
            {"# ColdTune estado (originales capturados en Stock)", "# ColdTune state (originals captured on Stock)"},
            {"Máximo frío y batería. Juegos ligeros y retro.", "Maximum cold and battery. Light and retro games."},
            {"Recomendado para la mayoría de juegos.", "Recommended for most games."},
            {"Más potencia, sigue por debajo de Stock.", "More power, still below Stock."},
            {"Valores originales de AYN, sin límites de ColdTune.", "Original AYN values, no ColdTune limits."},
            {"Parece que ya hay un perfil activo (", "It looks like a profile is already active ("},
            {") sin registro en esta instalación. ", ") with no record in this install. "},
            {"Reinicia la consola para volver a Stock y abre ColdTune de nuevo.",
             "Restart the console to return to Stock, then open ColdTune again."},
            {"La consola se reinició o AYN restableció los límites: estás en Stock.",
             "The console restarted or AYN reset the limits: you are on Stock."},
            {"Los límites actuales no coinciden con ningún modo ni con Stock. Solo puedes restaurar Stock. ",
             "Current limits do not match any mode or Stock. You can only restore Stock. "},
            {"Los límites actuales no coinciden con Stock ni con ningún modo, y no hay originales registrados. ",
             "Current limits do not match Stock or any mode, and there are no recorded originals. "},
            {" (leído vía PServer)", " (read via PServer)"},
            {"Techos leídos: ", "Caps read: "},
            {" (mínimos ", " (minimums "},
            {"Este equipo no reporta QCS8550 (reporta: ", "This device does not report QCS8550 (it reports: "},
            {"). ColdTune está hecho para la AYN Portal 2.", "). ColdTune is made for the AYN Portal 2."},
            {"PServer no está disponible o no responde. Sin PServer no puedo cambiar límites sin root.",
             "PServer is unavailable or not responding. Without PServer, limits cannot be changed without root."},
            {"Batería muy baja (", "Battery too low ("},
            {"%). Carga hasta al menos 15% y vuelve a intentar.", "%). Charge to at least 15% and try again."},
            {"El cluster ", "The "},
            {" no tiene los núcleos esperados (", " cluster does not have the expected cores ("},
            {"); reporta: ", "); it reports: "},
            {"El piso de ", "The floor for "},
            {"El techo de GPU de ", "The GPU cap for "},
            {"El techo de ", "The cap for "},
            {" no está en sus frecuencias disponibles. No aplico nada.",
             " is not in its available frequencies. Nothing was applied."},
            {" no está en los escalones de la GPU. No aplico nada.",
             " is not in the GPU steps. Nothing was applied."},
            {"Valores actuales raros en ", "Unexpected current values in "},
            {" (mínimo ", " (minimum "},
            {", máximo ", ", maximum "},
            {"). No aplico nada.", "). Nothing was applied."},
            {"La GPU no reporta escalones válidos (máximo actual: ",
             "The GPU does not report valid steps (current maximum: "},
            {"No pude capturar los valores originales seguros de ", "Could not capture safe original values for "},
            {"No pude leer los permisos originales de ", "Could not read original permissions for "},
            {". No aplico nada.", ". Nothing was applied."},
            {"No pude capturar el máximo original de la GPU.", "Could not capture the original GPU maximum."},
            {"Hay un modo activo pero faltan los originales registrados. ",
             "A mode is active but the recorded originals are missing. "},
            {"No hay originales registrados para restaurar. ", "There are no recorded originals to restore. "},
            {"No hay carpeta de archivos disponible para los scripts.", "No files folder is available for the scripts."},
            {"No pude escribir los scripts de ColdTune.", "Could not write the ColdTune scripts."},
            {"No pude escribir el script de restauración.", "Could not write the restore script."},
            {" activo y verificado. Se queda así hasta que restaures Stock o reinicies la consola.",
             " active and verified. It stays this way until you restore Stock or restart the console."},
            {"No se pudo aplicar ", "Could not apply "},
            {" como se esperaba (", " as expected ("},
            {"). Restauré Stock y quedó verificado. Copia el reporte y pásamelo para revisarlo.",
             "). Stock was restored and verified. Copy the report and send it for review."},
            {" y la restauración no se verificó completa (", " and the restore was not fully verified ("},
            {"). Toca Restaurar Stock otra vez y copia el reporte.",
             "). Tap Restore Stock again and copy the report."},
            {"Stock restaurado y verificado: valores y permisos originales de AYN.",
             "Stock restored and verified: original AYN values and permissions."},
            {"La restauración no se verificó completa (", "The restore was not fully verified ("},
            {"sin originales capturados", "no originals captured"},
            {" (techo esperado ", " (expected cap "},
            {" min efectivo=", " effective min="},
            {" (debe ser <= techo ", " (must be <= cap "},
            {" min sin protección (modo ", " min unprotected (mode "},
            {" max sin protección (modo ", " max unprotected (mode "},
            {" (esperado ", " (expected "},
            {"Aplicar rechazado: perfil sin registro. ", "Apply rejected: unregistered profile. "},
            {"Aplicar rechazado: estado desconocido. ", "Apply rejected: unknown state. "},
            {"Aplicar rechazado en preflight: ", "Apply rejected in preflight: "},
            {"Preflight aplicar ", "Apply preflight "},
            {"Preflight restaurar Stock:", "Restore Stock preflight:"},
            {"Restaurar rechazado en preflight: ", "Restore rejected in preflight: "},
            {"Restaurar rechazado: ", "Restore rejected: "},
            {"Cambio de modo desde ", "Mode change from "},
            {"; originales conservados, no se recapturan.", "; originals kept, not recaptured."},
            {"Scripts escritos en ", "Scripts written to "},
            {"muestra t=", "sample t="},
            {"VEREDICTO: ", "VERDICT: "},
            {" aplicado y verificado.", " applied and verified."},
            {"Readback NO coincide con ", "Readback does NOT match "},
            {": ", ": "},
            {" Intento UNA restauración a Stock.", " Attempting ONE restore to Stock."},
            {"aplicar falló; restauración verificada, Stock restaurado.",
             "apply failed; restore verified, Stock restored."},
            {"aplicar falló y la restauración no se verificó: ",
             "apply failed and restore was not verified: "},
            {"restauración verificada (valores y permisos): Stock restaurado.",
             "restore verified (values and permissions): Stock restored."},
            {"restauración no verificada: ", "restore not verified: "},
            {"ERROR escribiendo ", "ERROR writing "},
            {"ERROR comando PServer inválido (", "ERROR invalid PServer command ("},
            {"ERROR PServer no disponible al enviar: ", "ERROR PServer unavailable when sending: "},
            {" (se verifica por readback, sin reintentar)", " (verified by readback, no retry)"},
            {" (resultado incierto; se verifica por readback, sin reintentar)",
             " (uncertain result; verified by readback, no retry)"},
            {" devolvió ", " returned "},
            {"PServerBinder: no presente (checkService devolvió null)",
             "PServerBinder: not present (checkService returned null)"},
            {"PServerBinder: presente, vivo=", "PServerBinder: present, alive="},
            {"PServerBinder: no legible (", "PServerBinder: unreadable ("},
            {"PServer vivo=", "PServer alive="},
            {"lectura privilegiada vía PServer", "privileged read via PServer"},
            {"lectura directa", "direct read"},
            {"originales capturados: ", "captured originals: "},
            {"permisos originales: ", "original permissions: "},
            {"Fecha: ", "Date: "},
            {"Fabricante: ", "Manufacturer: "},
            {"Modelo: ", "Model: "},
            {"Estado detectado: ", "Detected state: "},
            {"Modo activo persistido: ", "Persisted active mode: "},
            {"(ninguno)", "(none)"},
            {"Originales registrados: ", "Recorded originals: "},
            {"Permisos originales: ", "Original permissions: "},
            {"Lectura de límites: ", "Limit read: "},
            {"privilegiada vía PServer", "privileged via PServer"},
            {"-- Límites actuales --", "-- Current limits --"},
            {" modos=", " modes="},
            {" modo=", " mode="},
            {" pasos=", " steps="},
            {"-- Batería --", "-- Battery --"},
            {"nivel=", "level="},
            {" temperatura=", " temperature="},
            {" °C voltaje=", " °C voltage="},
            {"fan_mode (solo lectura): ", "fan_mode (read-only): "},
            {"(no presente)", "(not present)"},
            {"-- Registro de acciones (app) --", "-- Action log (app) --"},
            {"Todavía no se ha aplicado ningún modo en esta instalación.",
             "No mode has been applied yet in this install."},
            {"-- result.log de los scripts (últimas líneas) --", "-- Script result.log (last lines) --"},
            {"(todavía no existe)", "(does not exist yet)"},
            {"Protocolo PServer estudiado de ClusterTune (MIT).",
             "PServer protocol studied from ClusterTune (MIT)."},
            {"(sin chmod)", "(no chmod)"},
            {"(vacío)", "(empty)"},
            {"no existe", "does not exist"},
            {"no legible", "unreadable"},
            {"Eficiencia", "Efficiency"},
            {"Rendimiento", "Performance"},
            {"Frío", "Cold"},
            {"Equilibrado", "Balanced"},
            {"batería=", "battery="},
            {" para Efficiency", " for Efficiency"},
            {" para Performance", " for Performance"},
            {" para Prime", " for Prime"},
            {"Aplicar rechazado: ", "Apply rejected: "},
            {"muestra verificada en ", "sample verified in "},
            {"muestra Stock verificada en ", "Stock sample verified in "},
            {"muestra ", "sample "},
            {" verificada en ", " verified in "},
            {"persisted=frio", "persisted=Cold"},
            {"persisted=equilibrado", "persisted=Balanced"},
            {"persisted=rendimiento", "persisted=Performance"},
            {"persisted=stock", "persisted=Stock"},
            {"APPLY frio ", "APPLY Cold "},
            {"APPLY equilibrado ", "APPLY Balanced "},
            {"APPLY rendimiento ", "APPLY Performance "},
            {"APPLY stock ", "APPLY Stock "},
    };

    /**
     * Translate engine-produced user text (errors, detection detail,
     * report, saved logs) to English without touching TuneEngine:
     * its logic and file stay byte-identical.
     */
    public static String english(String text) {
        if (text == null) return "";
        String out = text;
        for (String[] pair : EN_REPLACEMENTS) out = out.replace(pair[0], pair[1]);
        out = out.replace("Mode change from Cold a Balanced", "Mode change from Cold to Balanced")
                .replace("Mode change from Cold a Performance", "Mode change from Cold to Performance")
                .replace("Mode change from Balanced a Cold", "Mode change from Balanced to Cold")
                .replace("Mode change from Balanced a Performance", "Mode change from Balanced to Performance")
                .replace("Mode change from Performance a Cold", "Mode change from Performance to Cold")
                .replace("Mode change from Performance a Balanced", "Mode change from Performance to Balanced");
        return out;
    }


    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    public static boolean isBootReapply(Context ctx) {
        return prefs(ctx).getBoolean(KEY_BOOT, false);
    }

    public static void setBootReapply(Context ctx, boolean on) {
        prefs(ctx).edit().putBoolean(KEY_BOOT, on).apply();
    }

    /** Last verified non-Stock mode index (incl. Custom), or -1. */
    public static int lastMode(Context ctx) {
        String id = prefs(ctx).getString(KEY_LAST, "");
        int idx = TuneEngine.modeIndex(id == null ? "" : id);
        return (idx >= 0 && idx < 3) || idx == TuneEngine.MODE_CUSTOM
                ? idx : -1;
    }
    public static boolean isManualMode(int mode) {
        return (mode >= 0 && mode < 3) || mode == TuneEngine.MODE_CUSTOM;
    }
    public static String modeId(int mode) {
        if (mode == TuneEngine.MODE_CUSTOM) return TuneEngine.CUSTOM_ID;
        if (mode == TuneEngine.MODE_AUTO) return TuneEngine.AUTO_ID;
        return mode >= 0 && mode < TuneEngine.MODE_IDS.length
                ? TuneEngine.MODE_IDS[mode] : "";
    }

    /** Record a verified outcome. Stock clears the boot-reapply target. */
    public static void recordVerifiedMode(Context ctx, int mode) {
        SharedPreferences.Editor ed = prefs(ctx).edit()
                .putString(KEY_LAST, isManualMode(mode) ? modeId(mode) : "");
        if (mode == TuneEngine.MODE_CUSTOM) {
            ed.putInt(KEY_CUSTOM_BOOT, bootCount(ctx));
            ed.putInt(KEY_CUSTOM_PENDING_BOOT, -1);
            ed.putBoolean(KEY_CUSTOM_NOTICE, false);
        }
        ed.apply();
    }

    /** Mode the user set, surviving kills: Auto if left on, else
     *  persisted manual mode, else last verified mode. -1 = Stock. */
    public static int desiredMode(Context ctx) {
        TuneEngine.State st = TuneEngine.loadState(ctx);
        if (AutoFps.isEnabled(ctx) || TuneEngine.AUTO_ID.equals(st.activeModeId)) {
            return TuneEngine.MODE_AUTO;
        }
        int idx = TuneEngine.modeIndex(st.activeModeId);
        if (idx == TuneEngine.MODE_CUSTOM
                && customBlockedAfterRestart(ctx)) {
            noteCustomRestartFallback(ctx);
            return -1; // Stock after restart, never Custom
        }
        if (isManualMode(idx)) return idx;
        int last = lastMode(ctx);
        if (last == TuneEngine.MODE_CUSTOM
                && customBlockedAfterRestart(ctx)) {
            noteCustomRestartFallback(ctx);
            return -1;
        }
        return last;
    }

    /** Desired mode currently being restored, or -1. UI shows this
     *  instead of Checking/unknown while the reapply runs. */
    public static volatile int restoringDesiredMode = -1;
    /** Last desired-restore failure, shown instead of Checking. */
    public static volatile String lastRestoreError = "";
    private static final AtomicBoolean ENSURING = new AtomicBoolean(false);
    private static volatile long lastEnsureFailedMs;
    // Code114 loop guard: one desired-mode attempt per detection
    // signature per cooldown, success or failure. Panel open +
    // panel detection + heartbeat fired 3 Custom reapplies in one
    // second because clamped caps "verified" yet detection read
    // Stock. A changed desired mode or changed real mode is a new
    // signature and may act at once.
    private static volatile long lastEnsureAttemptMs;
    private static volatile String lastEnsureSignature = "";
    private static final long ENSURE_COOLDOWN_MS = 20_000;
    private static final String KEY_STOCK_BOOT_FIX = "stockBootFixBootCount";

    /**
     * Desired mode wins (Kenjiro, 2026-12-28 20:10): on revival or
     * app/panel open, if the user left a mode active and readback
     * caps are Stock, unknown, or a different mode, reapply the
     * desired mode verified instead of sitting on Checking/unknown.
     * Deduped, 20 s retry cooldown after a failure, never fights a
     * user Stock selection (desiredMode re-read inside the lock).
     * Call from any thread; work runs on its own thread.
     */
    public static void ensureDesiredMode(Context ctx, String reason) {
        final Context app = ctx.getApplicationContext();
        // Code116: panel/app/revival desired check also unsticks a
        // pinned-idle pwrlevel range (cooldown inside, Portal only).
        TuneEngine.unstickPwrlevelAsync(app, reason);
        int desired = desiredMode(app);
        if (desired < 0 || desired == TuneEngine.MODE_STOCK) {
            ensureStockCap(app, reason);
            return;
        }
        if (!ENSURING.compareAndSet(false, true)) return;
        restoringDesiredMode = desired;
        new Thread(() -> {
            TuneEngine.LogSink sink = line -> {
                String all = TuneEngine.loadActionLog(app);
                TuneEngine.saveActionLog(app, (all == null ? "" : all)
                        + line + "\n");
            };
            try {
                int want = desiredMode(app);
                if (want < 0 || want == TuneEngine.MODE_STOCK) return;
                if (want == TuneEngine.MODE_AUTO) {
                    if (!AutoFps.running) {
                        sink.log("Desired mode wins (" + reason
                                + "): restarting Auto controller.");
                        ColdTuneService.startAuto(app);
                    }
                    return;
                }
                int real = currentRealMode(app);
                if (real == want) return;
                String signature = want + "|" + real;
                long nowMs = System.currentTimeMillis();
                if (signature.equals(lastEnsureSignature)
                        && nowMs - lastEnsureAttemptMs < ENSURE_COOLDOWN_MS) {
                    sink.log("Desired mode reapply suppressed (" + reason
                            + "): same detection signature " + signature
                            + " attempted " + (nowMs - lastEnsureAttemptMs)
                            + " ms ago; cooldown "
                            + ENSURE_COOLDOWN_MS + " ms, no loop.");
                    return;
                }
                lastEnsureSignature = signature;
                lastEnsureAttemptMs = nowMs;
                long deadline = System.currentTimeMillis() + 10_000;
                while (APPLYING.get()
                        && System.currentTimeMillis() < deadline) {
                    Thread.sleep(250);
                }
                if (desiredMode(app) != want) return; // user changed it
                if (!APPLYING.compareAndSet(false, true)) return;
                try {
                    sink.log("Desired mode wins (" + reason + "): caps read "
                            + (real == TuneEngine.MODE_STOCK ? "Stock"
                                    : real >= 0 ? modeName(real) : "unknown")
                            + " but " + modeName(want)
                            + " was set; reapplying it verified.");
                    TuneEngine.Result r = applyVerified(app, want, sink);
                    if (r.success) {
                        int after = currentRealMode(app);
                        if (after != want) {
                            // Exact-verify success that detection cannot
                            // classify is a failure, never a loop trigger.
                            r = new TuneEngine.Result(false,
                                    modeName(want) + " applied but detection reads "
                                    + (after == TuneEngine.MODE_STOCK ? "Stock"
                                            : after >= 0 ? modeName(after)
                                            : "unknown")
                                    + "; not reapplying again until cooldown "
                                    + "or detection changes.");
                        }
                    }
                    sink.log("Desired mode restore "
                            + (r.success ? "verified: " + modeName(want)
                                    + " is active again."
                                    : "FAILED: " + english(r.message)));
                    if (!r.success) {
                        lastEnsureFailedMs = System.currentTimeMillis();
                        lastRestoreError = english(r.message);
                    } else {
                        lastRestoreError = "";
                    }
                    if (r.success) {
                        try { ColdTuneService.start(app, want); }
                        catch (Exception ignored) { }
                    }
                } finally {
                    APPLYING.set(false);
                }
            } catch (Exception e) {
                sink.log("Desired mode restore ERROR: "
                        + e.getClass().getSimpleName() + ": "
                        + e.getMessage());
            } finally {
                restoringDesiredMode = -1;
                ENSURING.set(false);
            }
        }, "coldtune-desired-mode").start();
    }

    /**
     * Desired Stock boot fix (code114): AYN may boot GPU cap 615
     * (or intermediate CPU caps) while desired is Stock/Custom
     * fallback. Run one verified true-Stock restore per boot
     * (CPU table + GPU 680). Marker is set only on exact success
     * or already-exact caps, so a PServer-not-ready boot failure
     * can retry on app/panel open under the same cooldown.
     * OP3 unchanged (TuneEngine.stockDriftDetail returns null).
     */
    public static void ensureStockCap(Context ctx, String reason) {
        final Context app = ctx.getApplicationContext();
        // Code116: boot desired-Stock path unsticks pinned idle too,
        // even when caps are already exact Stock.
        TuneEngine.unstickPwrlevelAsync(app, reason);
        int desired = desiredMode(app);
        if (desired >= 0 && desired != TuneEngine.MODE_STOCK) return;
        int boot = bootCount(app);
        if (boot >= 0
                && prefs(app).getInt(KEY_STOCK_BOOT_FIX, -1) == boot) return;
        if (!ENSURING.compareAndSet(false, true)) return;
        new Thread(() -> {
            TuneEngine.LogSink sink = line -> {
                String all = TuneEngine.loadActionLog(app);
                TuneEngine.saveActionLog(app, (all == null ? "" : all)
                        + line + "\n");
            };
            try {
                if (desiredMode(app) >= 0
                        && desiredMode(app) != TuneEngine.MODE_STOCK) return;
                String drift = TuneEngine.stockDriftDetail(app);
                if (drift == null) {
                    if (boot >= 0) prefs(app).edit()
                            .putInt(KEY_STOCK_BOOT_FIX, boot).apply();
                    return;
                }
                String signature = "stock|" + drift;
                long nowMs = System.currentTimeMillis();
                if (signature.equals(lastEnsureSignature)
                        && nowMs - lastEnsureAttemptMs < ENSURE_COOLDOWN_MS) {
                    sink.log("Stock cap fix suppressed (" + reason
                            + "): same drift attempted "
                            + (nowMs - lastEnsureAttemptMs)
                            + " ms ago; cooldown, no loop. " + drift);
                    return;
                }
                lastEnsureSignature = signature;
                lastEnsureAttemptMs = nowMs;
                long deadline = System.currentTimeMillis() + 10_000;
                while (APPLYING.get()
                        && System.currentTimeMillis() < deadline) {
                    Thread.sleep(250);
                }
                if (!APPLYING.compareAndSet(false, true)) return;
                try {
                    sink.log("Desired Stock cap fix (" + reason
                            + "): drift " + drift
                            + "; restoring true Stock verified once this boot.");
                    TuneEngine.prepareTrueStockOriginals(app);
                    TuneEngine.Result r =
                            applyVerified(app, TuneEngine.MODE_STOCK, sink);
                    String after = TuneEngine.stockDriftDetail(app);
                    boolean exact = r.success && after == null;
                    sink.log("Desired Stock cap fix "
                            + (exact ? "verified exact Stock (GPU 680)."
                                    : "FAILED: " + english(r.message)
                                            + (after != null
                                                    ? " drift after=" + after
                                                    : "")));
                    if (exact) {
                        lastRestoreError = "";
                        if (boot >= 0) prefs(app).edit()
                                .putInt(KEY_STOCK_BOOT_FIX, boot).apply();
                    } else {
                        lastEnsureFailedMs = System.currentTimeMillis();
                        lastRestoreError = english(r.message);
                    }
                } finally {
                    APPLYING.set(false);
                }
            } catch (Exception e) {
                sink.log("Desired Stock cap fix ERROR: "
                        + e.getClass().getSimpleName() + ": "
                        + e.getMessage());
            } finally {
                ENSURING.set(false);
            }
        }, "coldtune-stock-cap").start();
    }

    /** Real current mode by readback: 0..3, or -1 unknown/unregistered. */
    public static int currentRealMode(Context ctx) {
        TuneEngine.State s = TuneEngine.loadState(ctx);
        TuneEngine.Detection d = TuneEngine.detect(ctx, s);
        switch (d.kind) {
            case MODE: return d.mode;
            case STOCK: return TuneEngine.MODE_STOCK;
            default: return -1;
        }
    }

    /**
     * Apply (or restore Stock) through the engine and, only on verified
     * success, persist lastMode and refresh the tile. Call off main thread.
     * Caller owns the foreground-service/notification lifecycle.
     */
    public static TuneEngine.Result applyVerified(Context ctx, int mode,
                                                  TuneEngine.LogSink sink) {
        // Any manual mode or Stock stops Auto cleanly first.
        if (AutoFps.isEnabled(ctx) || AutoFps.running) {
            AutoFps.setEnabled(ctx, false);
            AutoFps.stop();
            sink.log("Auto FPS stopped by manual mode selection.");
        }
        if (mode == TuneEngine.MODE_CUSTOM) {
            // Pending marker: a reboot/crash during this apply is
            // detected next boot and falls back to Stock.
            prefs(ctx).edit().putInt(KEY_CUSTOM_PENDING_BOOT,
                    bootCount(ctx)).commit();
        }
        TuneEngine.Result r = mode == TuneEngine.MODE_STOCK
                ? TuneEngine.restoreStock(ctx, sink)
                : mode == TuneEngine.MODE_CUSTOM
                ? TuneEngine.applyCustom(ctx, sink)
                : TuneEngine.applyMode(ctx, mode, sink);
        if (mode == TuneEngine.MODE_CUSTOM && !r.success) {
            prefs(ctx).edit().putInt(KEY_CUSTOM_PENDING_BOOT, -1).apply();
        }
        if (r.success) recordVerifiedMode(ctx, mode);
        requestTileUpdate(ctx);
        return r;
    }

    public static void requestTileUpdate(Context ctx) {
        try {
            TileService.requestListeningState(ctx,
                    new ComponentName(ctx, ColdTuneTileService.class));
        } catch (Exception ignored) { }
    }
}
