package com.siny.mobilebasic.modules;

import android.app.ActivityOptions;
import android.Manifest;
import android.content.ComponentName;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;

import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.siny.mobilebasic.AppIdentity;

import org.junit.Test;
import org.junit.runner.RunWith;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

/** Exercises the real PackageInstaller callback into MA's launcher activity after replacement. */
@RunWith(AndroidJUnit4.class)
public final class AutoUpdateInstallIntegrationTest {
    @Test public void packageInstallerCallbackUsesReceiverRelayOnAndroid15Plus() throws Exception {
        assertFalse(AutoUpdateModule.usesInstallResultReceiver(34));
        assertTrue(AutoUpdateModule.usesInstallResultReceiver(35));
        assertTrue(AutoUpdateModule.usesInstallResultReceiver(36));
        assertTrue(AutoUpdateModule.usesInstallResultReceiver(37));

        Context context = ApplicationProvider.getApplicationContext();
        assertNotNull("Keep the receiver declared for PackageInstaller sessions created by older MA releases.",
                context.getPackageManager().getReceiverInfo(
                        new ComponentName(context, UpdateInstallResultReceiver.class), 0));

        if (Build.VERSION.SDK_INT >= 34) {
            ActivityOptions creator = AutoUpdateModule.installerCallbackActivityOptions();
            assertNotNull("The PackageInstaller callback creator must opt in to BAL.", creator);
            assertEquals(AutoUpdateModule.installerCallbackActivityStartMode(Build.VERSION.SDK_INT),
                    creator.getPendingIntentCreatorBackgroundActivityStartMode());
        }
        if (Build.VERSION.SDK_INT >= 35) {
            ActivityOptions sender = AutoUpdateModule.installerCallbackSenderActivityOptions();
            assertNotNull("The app-owned relay sender must opt in to BAL on Android 15+.", sender);
            assertEquals(AutoUpdateModule.installerCallbackActivityStartMode(Build.VERSION.SDK_INT),
                    sender.getPendingIntentBackgroundActivityStartMode());
        }
    }

    @Test public void relaunchDoesNotRequestOverlayPermission() {
        Context context = ApplicationProvider.getApplicationContext();
        try {
            android.content.pm.PackageInfo info = context.getPackageManager().getPackageInfo(
                    context.getPackageName(), PackageManager.GET_PERMISSIONS);
            assertNotNull(info.requestedPermissions);
            boolean declared = false;
            for (String permission : info.requestedPermissions) {
                declared |= Manifest.permission.SYSTEM_ALERT_WINDOW.equals(permission);
            }
            assertFalse("MA must not ask for overlay access to relaunch after an update.", declared);
        } catch (PackageManager.NameNotFoundException missing) {
            throw new AssertionError("Installed MA package metadata is unavailable", missing);
        }
    }

    @Test public void verifiedPackageReachesAndroidInstallerWithoutLosingRecoveryState() {
        Context context = ApplicationProvider.getApplicationContext();
        SecureSettings settings = new SecureSettings(context, AppIdentity.APP_ID);
        assumeTrue("Refusing to replace an existing pending package.", settings.pendingUpdatePath().isEmpty());

        Bundle args = InstrumentationRegistry.getArguments();
        String manifestUrl = args.getString("localUpdateManifestUrl", "");
        assumeTrue("The end-to-end test must use a disposable local feed or the configured public GitHub feed.",
                manifestUrl.startsWith("http://127.0.0.1:")
                        || manifestUrl.startsWith("https://raw.githubusercontent.com/"));

        // Keep the verified package and feed configured after instrumentation exits.
        // The host runner launches MA normally and verifies the real installer callback.
        settings.save(settings.repository(), settings.autosyncToken(), manifestUrl);
        AutoUpdateModule updater = new AutoUpdateModule(context, settings, "");
        AutoUpdateModule.Result staged = updater.checkAndDownload();
        assertEquals("A valid candidate did not stage: " + staged.message, "update-ready", staged.status);
        String stagedPath = settings.pendingUpdatePath();
        long stagedVersion = settings.pendingUpdateVersionCode();
        assertFalse("The update path must refer to a staged package.", stagedPath.isEmpty());

        assertTrue("The staged candidate file is missing.", new java.io.File(stagedPath).isFile());
        assertTrue("Instrumentation must leave PackageInstaller commit to the launcher flow.",
                settings.pendingUpdateInstallSessionId() < 0);
        assertEquals("The pending version changed before launching MA.",
                stagedVersion, settings.pendingUpdateVersionCode());
        assertTrue("The installed MA package has no launcher intent after staging.",
                context.getPackageManager().getLaunchIntentForPackage(context.getPackageName()) != null);
    }

}
