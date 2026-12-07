package com.siny.mobilebasic.modules;

import static org.junit.Assert.assertEquals;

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
}
