package com.siny.mobilebasic.modules;

import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.os.Build;
import android.os.Bundle;
import android.widget.Toast;

import com.siny.mobilebasic.AppIdentity;


/** Receives PackageInstaller callbacks and records recoverable outcomes for bounded retry. */
public final class UpdateStatusActivity extends Activity {
    public static final String ACTION_INSTALL_RESULT = "com.siny.mobilebasic.INSTALL_RESULT";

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
        SecureSettings settings = new SecureSettings(this, AppIdentity.APP_ID);
        int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
        int callbackSessionId = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1);
        int expectedSessionId = settings.pendingUpdateInstallSessionId();
        if (!isCurrentInstallResult(!settings.pendingUpdatePath().isEmpty(), callbackSessionId, expectedSessionId)) {
            finish();
            return;
        }
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            Intent userAction = pendingUserAction(intent);
            if (userAction != null) {
                // Some Android builds still require their own confirmation UI even for a
                // self-update. Let the system installer present that UI; never imitate it.
                try {
                    startActivity(userAction);
                } catch (RuntimeException launchFailure) {
                    settings.markPendingUpdateInstallFailure(false);
                    Toast.makeText(this, "Android 업데이트 화면을 열지 못했습니다. 다시 시도해 주세요.",
                            Toast.LENGTH_LONG).show();
                }
            } else {
                settings.markPendingUpdateInstallFailure(false);
                Toast.makeText(this, "Android 업데이트 확인을 시작하지 못했습니다. 다시 시도해 주세요.",
                        Toast.LENGTH_LONG).show();
            }
        } else if (status == PackageInstaller.STATUS_SUCCESS) {
            long installedVersion = installedVersionCode();
            long pendingVersion = settings.pendingUpdateVersionCode();
            if (shouldRelaunchAfterVerifiedInstall(status, installedVersion, pendingVersion)) {
                new AutoUpdateModule(this, settings).clearPendingUpdateAfterSuccess();
                relaunchMainActivity();
            } else {
                // A success callback is not enough: after process death or a stale callback,
                // keep the verified package until PackageManager confirms the new version.
                settings.markPendingUpdateInstallFailure(false);
                Toast.makeText(this, "설치 결과를 확인하지 못했습니다. 업데이트 파일을 보관하고 다시 확인합니다.",
                        Toast.LENGTH_LONG).show();
            }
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

    private static Intent pendingUserAction(Intent callback) {
        if (Build.VERSION.SDK_INT >= 33) {
            return callback.getParcelableExtra(Intent.EXTRA_INTENT, Intent.class);
        }
        //noinspection deprecation
        return (Intent) callback.getParcelableExtra(Intent.EXTRA_INTENT);
    }

    private void relaunchMainActivity() {
        Intent launch = getPackageManager().getLaunchIntentForPackage(getPackageName());
        if (launch == null) return;
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP
                | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
        try {
            startActivity(launch);
        } catch (RuntimeException launchFailure) {
            android.util.Log.e("AutoUpdateInstall", "Updated MA could not be reopened automatically", launchFailure);
        }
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
