package dev.kenjiro.coldtune;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.widget.Toast;

/**
 * PackageInstaller status sink for the built-in updater. The system
 * sends STATUS_PENDING_USER_ACTION with the confirmation intent —
 * the user always confirms the install, nothing is silent.
 */
public class InstallReceiver extends BroadcastReceiver {

    static final String ACTION = "dev.kenjiro.coldtune.INSTALL_STATUS";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) return;
        int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS,
                PackageInstaller.STATUS_FAILURE);
        String message = intent.getStringExtra(
                PackageInstaller.EXTRA_STATUS_MESSAGE);
        switch (status) {
            case PackageInstaller.STATUS_PENDING_USER_ACTION: {
                Intent confirm = intent.getParcelableExtra(Intent.EXTRA_INTENT);
                if (confirm != null) {
                    confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    try {
                        context.startActivity(confirm);
                    } catch (Exception e) {
                        Toast.makeText(context,
                                "Could not open the install confirmation.",
                                Toast.LENGTH_LONG).show();
                    }
                }
                break;
            }
            case PackageInstaller.STATUS_SUCCESS:
                Toast.makeText(context, "ColdTune updated.",
                        Toast.LENGTH_LONG).show();
                break;
            case PackageInstaller.STATUS_FAILURE_ABORTED:
                Toast.makeText(context, "Update cancelled.",
                        Toast.LENGTH_SHORT).show();
                break;
            default:
                Toast.makeText(context, "Update failed"
                                + (message != null && !message.isEmpty()
                                        ? ": " + message : "."),
                        Toast.LENGTH_LONG).show();
                break;
        }
    }
}
