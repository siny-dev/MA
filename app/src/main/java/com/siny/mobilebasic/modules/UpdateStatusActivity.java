package com.siny.mobilebasic.modules;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

import com.siny.mobilebasic.AppIdentity;


/** Receives PackageInstaller callbacks and verifies the updated app actually reopened. */
public final class UpdateStatusActivity extends Activity {
    public static final String ACTION_INSTALL_RESULT = "com.siny.mobilebasic.INSTALL_RESULT";
    private static final int MAX_RELAUNCH_CHECKS = 20;
    private static final int MAX_RELAUNCH_ATTEMPTS = 4;
    private static final long INSTALL_VERIFY_DELAY_MS = 250L;
    private static final long RELAUNCH_RETRY_DELAY_MS = 1_000L;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private SecureSettings settings;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        handle(getIntent());
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handle(intent);
    }

    private void handle(Intent intent) {
        if (intent == null || !ACTION_INSTALL_RESULT.equals(intent.getAction())) {
            finish();
            return;
        }
        settings = new SecureSettings(this, AppIdentity.APP_ID);
        int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
        int callbackSessionId = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1);
        int expectedSessionId = settings.pendingUpdateInstallSessionId();
        if (!isCurrentInstallResult(!settings.pendingUpdatePath().isEmpty(), callbackSessionId, expectedSessionId)) {
            finish();
            return;
        }
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            // Keep the prior automatic-update behavior: never turn a background update into
            // an Android installer screen/button. Preserve the verified package and retry it
            // through the scheduled updater after Android declines the silent session.
            settings.markPendingUpdateInstallFailure(false);
            android.util.Log.w("AutoUpdateInstall",
                    "Android requested user action; kept verified update staged without opening UI");
        } else if (status == PackageInstaller.STATUS_SUCCESS) {
            verifyInstallThenRelaunch(callbackSessionId, 0);
            return;
        } else {
            boolean terminal = isTerminalInstallerFailure(status);
            settings.markPendingUpdateInstallFailure(terminal);
            Toast.makeText(this, terminal
                    ? "Android가 자동 업데이트를 중단했습니다. 설치 화면은 열지 않았습니다."
                    : "Android가 자동 업데이트를 적용하지 않았습니다. 잠시 후 자동으로 다시 시도합니다.",
                    Toast.LENGTH_LONG).show();
        }
        finish();
    }

    private void verifyInstallThenRelaunch(int sessionId, int check) {
        if (isFinishing() || isDestroyed()
                || !isCurrentInstallResult(!settings.pendingUpdatePath().isEmpty(), sessionId,
                settings.pendingUpdateInstallSessionId())) return;

        long installedVersion = installedVersionCode();
        long pendingVersion = settings.pendingUpdateVersionCode();
        if (shouldRelaunchAfterVerifiedInstall(PackageInstaller.STATUS_SUCCESS,
                installedVersion, pendingVersion)) {
            relaunchMainActivity(sessionId, 0);
            return;
        }

        if (check + 1 < MAX_RELAUNCH_CHECKS) {
            mainHandler.postDelayed(() -> verifyInstallThenRelaunch(sessionId, check + 1),
                    INSTALL_VERIFY_DELAY_MS);
            return;
        }

        // Keep the verified APK and retry state if PackageManager has not exposed the
        // installed version yet. Never turn this into an installer confirmation screen.
        settings.markPendingUpdateInstallFailure(false);
        android.util.Log.w("AutoUpdateInstall",
                "Installer reported success but PackageManager did not confirm the target version; keeping update staged");
        finish();
    }

    private void relaunchMainActivity(int sessionId, int attempt) {
        if (isFinishing() || isDestroyed()
                || settings.pendingUpdatePath().isEmpty()
                || sessionId != settings.pendingUpdateInstallSessionId()) return;
        Intent launch = new Intent(this, com.siny.mobilebasic.MainActivity.class);
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        try {
            startActivity(launch);
            // startActivity() returning only means Android accepted the request; it does not
            // prove that the relaunched MA process reached onCreate. MainActivity clears the
            // staged package only after PackageManager confirms the installed version. Keep the
            // package/session marker until that acknowledgement arrives, and retry the launch if
            // Android dropped the background launch without throwing an exception.
            mainHandler.postDelayed(() -> confirmRelaunchOrRetry(sessionId, attempt),
                    RELAUNCH_RETRY_DELAY_MS);
        } catch (RuntimeException launchFailure) {
            if (attempt + 1 < MAX_RELAUNCH_ATTEMPTS) {
                mainHandler.postDelayed(() -> relaunchMainActivity(sessionId, attempt + 1),
                        RELAUNCH_RETRY_DELAY_MS);
            } else {
                settings.markPendingUpdateInstallFailure(false);
                android.util.Log.e("AutoUpdateInstall",
                        "Updated MA could not be reopened automatically; update remains retryable", launchFailure);
                finish();
            }
        }
    }

    private void confirmRelaunchOrRetry(int sessionId, int attempt) {
        if (isFinishing() || isDestroyed()) return;
        // The updated MainActivity acknowledges by clearing staged state after its own
        // PackageManager version check. A cleared or replaced session must not be relaunched.
        if (settings.pendingUpdatePath().isEmpty()
                || sessionId != settings.pendingUpdateInstallSessionId()) {
            finish();
            return;
        }
        if (attempt + 1 < MAX_RELAUNCH_ATTEMPTS) {
            relaunchMainActivity(sessionId, attempt + 1);
        } else {
            // Keep the verified package and make the normal launch/foreground retry path
            // eligible again if Android never brought the new activity to the foreground.
            settings.markPendingUpdateInstallFailure(false);
            android.util.Log.e("AutoUpdateInstall",
                    "Updated MA launch was not acknowledged; staged update remains recoverable");
            finish();
        }
    }

    @Override protected void onDestroy() {
        mainHandler.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    static boolean isCurrentInstallResult(boolean hasPendingUpdate, int callbackSessionId, int expectedSessionId) {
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

    private long installedVersionCode() {
        try {
            android.content.pm.PackageInfo info = getPackageManager().getPackageInfo(getPackageName(), 0);
            return Build.VERSION.SDK_INT >= 28 ? info.getLongVersionCode() : info.versionCode;
        } catch (android.content.pm.PackageManager.NameNotFoundException missing) {
            return 0L;
        }
    }
}
