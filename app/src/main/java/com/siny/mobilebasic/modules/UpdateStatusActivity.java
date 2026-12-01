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
            settings.markPendingUpdateInstallFailure(false);
            Toast.makeText(this, "Android가 자동 업데이트를 허용하지 않아 적용이 대기 중입니다. 설치 화면은 열지 않았습니다.",
                    Toast.LENGTH_LONG).show();
        } else if (status == PackageInstaller.STATUS_SUCCESS) {
            long installedVersion = installedVersionCode();
            if (shouldClearAfterVerifiedInstall(installedVersion, settings.pendingUpdateVersionCode())) {
                new AutoUpdateModule(this, settings).clearPendingUpdateAfterSuccess();
                Toast.makeText(this, "업데이트를 적용했습니다.", Toast.LENGTH_LONG).show();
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

    static boolean isCurrentInstallResult(boolean hasPendingUpdate, int callbackSessionId, int expectedSessionId) {
        return hasPendingUpdate && callbackSessionId >= 0 && callbackSessionId == expectedSessionId;
    }

    static boolean shouldClearAfterVerifiedInstall(long installedVersionCode, long pendingVersionCode) {
        return AutoUpdateModule.pendingUpdateAlreadyInstalled(installedVersionCode, pendingVersionCode);
    }

    static boolean shouldOpenFallbackInstaller(int status, boolean fallbackAlreadyAttempted) {
        return false;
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
