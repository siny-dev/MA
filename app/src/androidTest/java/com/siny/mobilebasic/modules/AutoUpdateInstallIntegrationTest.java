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
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

/** Exercises PackageInstaller callbacks even if package replacement removed MA's previous task. */
@RunWith(AndroidJUnit4.class)
public final class AutoUpdateInstallIntegrationTest {
    @Test public void installerCallbackUsesPlatformSupportedBackgroundLaunchOptIns() {
        assumeTrue("PendingIntent creator BAL opt-in is required on Android 14+.",
                Build.VERSION.SDK_INT >= 34);
        ActivityOptions creatorOptions = AutoUpdateModule.installerCallbackActivityOptions();
        if (Build.VERSION.SDK_INT >= 35) {
            assertNotNull("The callback receiver must have explicit creator launch privileges.", creatorOptions);
            assertEquals("The receiver callback must carry its creator opt-in.",
                    AutoUpdateModule.installerCallbackActivityStartMode(Build.VERSION.SDK_INT),
                    creatorOptions.getPendingIntentCreatorBackgroundActivityStartMode());
        } else {
            assertNull("Android 14 must keep its legacy PendingIntent creator behavior.", creatorOptions);
        }
        ActivityOptions senderOptions = AutoUpdateModule.installerCallbackSenderActivityOptions();
        assertNotNull("The receiver's handoff must explicitly opt in as PendingIntent sender.", senderOptions);
        assertEquals("The receiver must grant the handoff's background launch.",
                AutoUpdateModule.installerCallbackActivityStartMode(Build.VERSION.SDK_INT),
                senderOptions.getPendingIntentBackgroundActivityStartMode());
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
        assertEquals("The pending version changed before launching MA.",
                stagedVersion, settings.pendingUpdateVersionCode());
        assertTrue("The installed MA package has no launcher intent after staging.",
                context.getPackageManager().getLaunchIntentForPackage(context.getPackageName()) != null);
    }

}
