package com.siny.mobilebasic.modules;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.app.ActivityOptions;
import android.content.pm.PackageInstaller;

import org.junit.Test;

public final class AutoUpdateInstallPolicyTest {
    @Test public void packageInstallerCompletionUsesForegroundActivityHandoff() {
        assertEquals(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_SYSTEM_DEFINED,
                AutoUpdateModule.installerCallbackActivityStartMode(33));
        assertEquals(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED,
                AutoUpdateModule.installerCallbackActivityStartMode(34));
        assertEquals(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED,
                AutoUpdateModule.installerCallbackActivityStartMode(35));
        assertEquals(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOW_ALWAYS,
                AutoUpdateModule.installerCallbackActivityStartMode(36));
        assertEquals(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOW_ALWAYS,
                AutoUpdateModule.installerCallbackActivityStartMode(37));
    }

    @Test public void updaterRequestsNoUserActionOnAndroid12AndNewer() {
        assertEquals(-1, AutoUpdateModule.userActionRequirement(30));
        assertEquals(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED,
                AutoUpdateModule.userActionRequirement(31));
        assertEquals(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED,
                AutoUpdateModule.userActionRequirement(35));
    }

    @Test public void overlayAccessIsRequiredOnlyForAndroid14PlusBackgroundRelaunch() {
        assertFalse(AutoUpdateModule.needsInstallerCallbackOverlayAccess(33, false));
        assertFalse(AutoUpdateModule.needsInstallerCallbackOverlayAccess(34, true));
        assertTrue(AutoUpdateModule.needsInstallerCallbackOverlayAccess(34, false));
        assertTrue(AutoUpdateModule.needsInstallerCallbackOverlayAccess(35, false));
    }

    @Test public void relaunchWaitsUntilPackageManagerShowsTheUpdatedVersion() {
        assertFalse(UpdateStatusActivity.shouldRelaunchAfterVerifiedInstall(
                PackageInstaller.STATUS_SUCCESS, 69L, 70L));
        assertTrue(UpdateStatusActivity.shouldRelaunchAfterVerifiedInstall(
                PackageInstaller.STATUS_SUCCESS, 70L, 70L));
        assertFalse(UpdateStatusActivity.shouldRelaunchAfterVerifiedInstall(
                PackageInstaller.STATUS_FAILURE, 70L, 70L));
    }
}
