package com.siny.mobilebasic.modules;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.content.pm.PackageInstaller;

import org.junit.Test;

public final class AutoUpdateInstallPolicyTest {
    @Test public void updaterRequestsNoUserActionOnAndroid12AndNewer() {
        assertEquals(-1, AutoUpdateModule.userActionRequirement(30));
        assertEquals(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED,
                AutoUpdateModule.userActionRequirement(31));
        assertEquals(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED,
                AutoUpdateModule.userActionRequirement(35));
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
