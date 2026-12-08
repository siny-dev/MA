package com.siny.mobilebasic.modules;

import android.app.ActivityOptions;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.util.Log;

import com.siny.mobilebasic.MainActivity;

/**
 * Receives PackageInstaller's completion signal, then explicitly opts in as the
 * PendingIntent sender when asking Android to bring the updated MA task forward.
 */
public final class UpdateInstallResultReceiver extends BroadcastReceiver {
    private static final String TAG = "AutoUpdateInstall";
    public static final String EXTRA_LAUNCH_REQUEST = "com.siny.mobilebasic.extra.INSTALL_LAUNCH_REQUEST";

    @Override public void onReceive(Context context, Intent callback) {
        if (callback == null
                || !UpdateStatusActivity.ACTION_INSTALL_RESULT.equals(callback.getAction())) return;

        PendingIntent launchRequest;
        if (Build.VERSION.SDK_INT >= 33) {
            launchRequest = callback.getParcelableExtra(EXTRA_LAUNCH_REQUEST, PendingIntent.class);
        } else {
            launchRequest = callback.getParcelableExtra(EXTRA_LAUNCH_REQUEST);
        }
        if (launchRequest == null) {
            Log.e(TAG, "PackageInstaller callback did not contain MA's pre-created relaunch request");
            return;
        }

        try {
            ActivityOptions senderOptions = AutoUpdateModule.installerCallbackSenderActivityOptions();
            if (senderOptions == null) {
                launchRequest.send(context, 0, callback, null, null);
            } else {
                launchRequest.send(context, 0, callback, null, null, null, senderOptions.toBundle());
            }
        } catch (PendingIntent.CanceledException | RuntimeException failure) {
            Log.e(TAG, "Could not reopen MA after PackageInstaller completed the update", failure);
        }
    }
}
