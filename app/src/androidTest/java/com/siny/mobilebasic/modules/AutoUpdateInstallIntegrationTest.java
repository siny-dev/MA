package com.siny.mobilebasic.modules;

import android.app.ActivityOptions;
import android.content.Context;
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
    @Test public void installerCallbackGrantsLauncherCreatorBackgroundLaunchOptIn() {
        assumeTrue("Direct launcher callback options are used on Android 14+.", Build.VERSION.SDK_INT >= 34);
        ActivityOptions creatorOptions = AutoUpdateModule.installerCallbackActivityOptions();
        assertNotNull("The launcher PendingIntent creator must explicitly grant background launch privilege.",
                creatorOptions);
        assertEquals("The launcher PendingIntent must carry its creator opt-in.",
                AutoUpdateModule.installerCallbackActivityStartMode(Build.VERSION.SDK_INT),
                creatorOptions.getPendingIntentCreatorBackgroundActivityStartMode());
    }

    @Test public void backgroundRelaunchGateRequiresExplicitOverlayAccessOnAndroid14Plus() {
        assertFalse(AutoUpdateModule.needsInstallerCallbackOverlayAccess(33, false));
        assertTrue(AutoUpdateModule.needsInstallerCallbackOverlayAccess(34, false));
        assertTrue(AutoUpdateModule.needsInstallerCallbackOverlayAccess(36, false));
        assertFalse(AutoUpdateModule.needsInstallerCallbackOverlayAccess(34, true));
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

        // Keep both the verified package and its loopback feed configured after the
        // instrumentation process exits. The host runner then launches MA normally;
        // onResume must commit this package, and Android must deliver its real completion
        // callback through the receiver's explicitly opted-in Activity PendingIntent.
        settings.save(settings.repository(), settings.autosyncToken(), manifestUrl);
        AutoUpdateModule updater = new AutoUpdateModule(context, settings, "");
        AutoUpdateModule.Result staged = updater.checkAndDownload();
        assertEquals("A valid candidate did not stage: " + staged.message, "update-ready", staged.status);
        String stagedPath = settings.pendingUpdatePath();
        long stagedVersion = settings.pendingUpdateVersionCode();
        assertFalse("The update path must refer to a staged package.", stagedPath.isEmpty());

        assertTrue("The staged candidate file is missing.", new java.io.File(stagedPath).isFile());
        if (Build.VERSION.SDK_INT >= 34) {
            assertFalse("The test must begin without Android's one-time background-relaunch access.",
                    AutoUpdateModule.hasInstallerCallbackOverlayAccess(context));
            AutoUpdateModule.Result gated = updater.installPending(null);
            assertEquals("The updater must preserve the verified package until relaunch access is granted.",
                    "needs-relaunch-access", gated.status);
            assertTrue("A blocked relaunch must not create or commit an installer session.",
                    settings.pendingUpdateInstallSessionId() < 0);
        }
        assertEquals("The pending version changed before launching MA.",
                stagedVersion, settings.pendingUpdateVersionCode());
        assertTrue("The installed MA package has no launcher intent after staging.",
                context.getPackageManager().getLaunchIntentForPackage(context.getPackageName()) != null);
    }

}
