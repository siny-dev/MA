package com.siny.mobilebasic.modules;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import com.siny.mobilebasic.AppIdentity;

/**
 * Transparent PackageInstaller callback. It explicitly opens MA after Android has
 * finished replacing the package, including when package replacement removed its old task.
 */
public final class UpdateStatusActivity extends Activity {
    public static final String ACTION_INSTALL_RESULT = "com.siny.mobilebasic.INSTALL_RESULT";
    private static final String TAG = "AutoUpdateInstall";
    private static final int VERSION_CHECK_ATTEMPTS = 12;
    private static final long VERSION_CHECK_DELAY_MS = 250L;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private SecureSettings settings;
    private int sessionId = -1;
    private boolean finishedHandoff;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        settings = new SecureSettings(this, AppIdentity.APP_ID);
        handle(getIntent());
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handle(intent);
    }

    @Override protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    private void handle(Intent intent) {
        if (intent == null || !ACTION_INSTALL_RESULT.equals(intent.getAction())) {
            finish();
            return;
        }

        sessionId = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1);
        int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS,
                PackageInstaller.STATUS_FAILURE);
        boolean current = isCurrentInstallResult(
                !settings.pendingUpdatePath().isEmpty(), sessionId,
                settings.pendingUpdateInstallSessionId());

        if (status == PackageInstaller.STATUS_SUCCESS && current) {
            verifyInstallAndReturnToMain(0);
            return;
        }

        if (current) {
            if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                // Do not launch Android's confirmation UI from an automatic update callback.
                settings.markPendingUpdateInstallFailure(false);
            } else {
                settings.markPendingUpdateInstallFailure(isTerminalInstallerFailure(status));
            }
        }
        openMainTask();
    }

    private void verifyInstallAndReturnToMain(int attempt) {
        if (finishedHandoff || isFinishing() || isDestroyed()) return;
        if (sessionId != settings.pendingUpdateInstallSessionId()) {
            openMainTask();
            return;
        }

        long pendingVersion = settings.pendingUpdateVersionCode();
        long installedVersion = installedVersionCode();
        if (shouldClearAfterVerifiedInstall(installedVersion, pendingVersion)) {
            new AutoUpdateModule(this, settings).clearPendingUpdateAfterSuccess();
            Log.i(TAG, "Installed version verified; launching updated MA");
            openMainTask();
            return;
        }

        if (attempt + 1 < VERSION_CHECK_ATTEMPTS) {
            handler.postDelayed(() -> verifyInstallAndReturnToMain(attempt + 1), VERSION_CHECK_DELAY_MS);
            return;
        }

        // Keep the verified APK and retry metadata if PackageManager has not caught up yet.
        settings.markPendingUpdateInstallFailure(false);
        Log.w(TAG, "PackageInstaller reported success but installed version is not visible yet; keeping update staged");
        openMainTask();
    }

    private long installedVersionCode() {
        try {
            PackageInfo info = getPackageManager().getPackageInfo(getPackageName(), 0);
            return Build.VERSION.SDK_INT >= 28 ? info.getLongVersionCode() : info.versionCode;
        } catch (PackageManager.NameNotFoundException missing) {
            return 0L;
        }
    }

    private void openMainTask() {
        if (finishedHandoff) return;
        finishedHandoff = true;
        handler.removeCallbacksAndMessages(null);
        Intent launch = getPackageManager().getLaunchIntentForPackage(getPackageName());
        if (launch != null) {
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                    | Intent.FLAG_ACTIVITY_CLEAR_TASK
                    | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
            try {
                // The package replacement can remove MA's previous task on some devices.
                // The installer callback is the foreground handoff point, so explicitly
                // launch the installed app instead of assuming an old task still exists.
                startActivity(launch);
                Log.i(TAG, "Launched MA after PackageInstaller callback");
            } catch (RuntimeException failure) {
                Log.e(TAG, "Could not reopen MA after PackageInstaller callback", failure);
            }
        } else {
            Log.e(TAG, "MA launcher activity is missing after package update");
        }
        finish();
    }

    static boolean isCurrentInstallResult(boolean hasPendingUpdate, int callbackSessionId,
                                         int expectedSessionId) {
        return hasPendingUpdate && callbackSessionId >= 0 && callbackSessionId == expectedSessionId;
    }

    static boolean shouldClearAfterVerifiedInstall(long installedVersionCode, long pendingVersionCode) {
        return AutoUpdateModule.pendingUpdateAlreadyInstalled(installedVersionCode, pendingVersionCode);
    }

    static boolean shouldRelaunchAfterVerifiedInstall(int status, long installedVersionCode,
                                                       long pendingVersionCode) {
        return status == PackageInstaller.STATUS_SUCCESS
                && shouldClearAfterVerifiedInstall(installedVersionCode, pendingVersionCode);
    }

    static boolean isTerminalInstallerFailure(int status) {
        return status == PackageInstaller.STATUS_FAILURE_ABORTED
                || status == PackageInstaller.STATUS_FAILURE_BLOCKED
                || status == PackageInstaller.STATUS_FAILURE_CONFLICT
                || status == PackageInstaller.STATUS_FAILURE_INCOMPATIBLE
                || status == PackageInstaller.STATUS_FAILURE_INVALID
                || status == PackageInstaller.STATUS_FAILURE_STORAGE;
    }
}
