package com.siny.mobilebasic.modules;

import com.siny.mobilebasic.MainActivity;
import android.content.pm.PackageInstaller;


/**
 * Compatibility entry point for PackageInstaller callbacks created by older MA versions.
 * Keep this component registered: existing install sessions target it explicitly. By making
 * the callback activity the MA screen itself, success no longer depends on a second
 * background startActivity call, which Android may silently block after installation.
 */
public final class UpdateStatusActivity extends MainActivity {
    public static final String ACTION_INSTALL_RESULT = "com.siny.mobilebasic.INSTALL_RESULT";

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

}
