package dev.kenjiro.coldtune;

import android.app.PendingIntent;
import android.content.Intent;
import android.graphics.drawable.Icon;
import android.os.Build;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;
import android.widget.Toast;

/**
 * Quick Settings tile: tap cycles Cold → Balanced → Performance →
 * Custom → Stock → Cold…, applied directly (no confirmation, per Kenjiro).
 * The apply itself runs in ColdTuneService (foreground), so the 5 s
 * readback verification survives the QS panel closing; this tile only
 * shows "Applying…" transiently and then the verified real mode.
 * Long-press opens the app via QS_TILE_PREFERENCES on MainActivity.
 */
public class ColdTuneTileService extends TileService {

    @Override public void onStartListening() {
        super.onStartListening();
        updateTile(null);
    }

    @Override public void onTileAdded() {
        super.onTileAdded();
        updateTile(null);
    }

    @Override public void onClick() {
        super.onClick();
        // A tile tap binds the process and revived ColdTune after
        // the tester spike kill; use that moment to also make sure
        // the detached revival watchdog is launched for next time.
        if (RestartReceiver.needed(this)) {
            RestartReceiver.arm(this);
            RevivalWatchdog.ensure(this, true, null);
        }
        if (ModeController.APPLYING.get()) {
            Toast.makeText(this, "ColdTune is already applying a mode…",
                    Toast.LENGTH_SHORT).show();
            return;
        }
        int current = ModeController.currentRealMode(this);
        if (current < 0) {
            Toast.makeText(this, "ColdTune: unknown state. "
                    + "Open the app to check it.", Toast.LENGTH_LONG).show();
            openApp();
            return;
        }
        // Cold -> Balanced -> Performance -> Custom -> Stock.
        int next = current == TuneEngine.MODE_AUTO ? TuneEngine.MODE_STOCK
                : current == TuneEngine.MODE_CUSTOM ? TuneEngine.MODE_STOCK
                : current == TuneEngine.MODE_RENDIMIENTO ? TuneEngine.MODE_CUSTOM
                : (current + 1) % 4;
        updateTile("Applying…");
        try {
            ColdTuneService.applyMode(this, next, false);
        } catch (Exception e) {
            // Foreground service could not start: revert tile to real mode.
            updateTile(null);
            Toast.makeText(this, "ColdTune could not apply "
                    + ModeController.modeName(next) + ". Open the app and try there.",
                    Toast.LENGTH_LONG).show();
        }
    }

    private void updateTile(String subtitleOverride) {
        Tile tile = getQsTile();
        if (tile == null) return;
        int mode = subtitleOverride != null ? -2 : ModeController.currentRealMode(this);
        tile.setLabel("ColdTune");
        if (subtitleOverride != null) {
            tile.setSubtitle(subtitleOverride);
            tile.setState(Tile.STATE_ACTIVE);
            tile.setContentDescription("ColdTune, applying mode");
        } else if (mode >= 0) {
            tile.setSubtitle(ModeController.modeName(mode));
            tile.setState(mode == TuneEngine.MODE_STOCK
                    ? Tile.STATE_INACTIVE : Tile.STATE_ACTIVE);
            tile.setContentDescription("ColdTune, " + ModeController.modeName(mode) + " mode"
                    + ". Tap to change.");
        } else {
            tile.setSubtitle("Check in app");
            tile.setState(Tile.STATE_INACTIVE);
            tile.setContentDescription("ColdTune, unknown state");
        }
        int iconId = getResources().getIdentifier(
                "ic_status_gauge", "drawable", getPackageName());
        if (iconId != 0) tile.setIcon(Icon.createWithResource(this, iconId));
        tile.updateTile();
    }

    private void openApp() {
        Intent open = new Intent(this, MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                | Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        if (Build.VERSION.SDK_INT >= 34) {
            PendingIntent pi = PendingIntent.getActivity(this, 11, open,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            startActivityAndCollapse(pi);
        } else {
            startActivityAndCollapse(open);
        }
    }
}
