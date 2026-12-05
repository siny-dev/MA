package com.siny.mobilebasic.modules;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.app.ActivityOptions;
import android.os.Build;
import android.os.Bundle;

import androidx.test.core.app.ActivityScenario;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.siny.mobilebasic.AppIdentity;
import com.siny.mobilebasic.MainActivity;

import org.junit.Test;
import org.junit.runner.RunWith;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

/** Stages a disposable candidate; the host launches MA after instrumentation has exited. */
@RunWith(AndroidJUnit4.class)
public final class AutoUpdateInstallIntegrationTest {
    @Test public void installerCallbackAllowsAndroid15ToReopenMainActivity() {
        assumeTrue("PendingIntent creator BAL opt-in is required on Android 14+.",
                Build.VERSION.SDK_INT >= 34);
        ActivityOptions options = AutoUpdateModule.installerCallbackActivityOptions();
        assertNotNull("The PackageInstaller callback must explicitly grant its activity launch.", options);
        assertEquals("The callback must permit PackageInstaller to reopen MA after the app process stops.",
                ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED,
                options.getPendingIntentCreatorBackgroundActivityStartMode());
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

    @Test public void successfulInstallerCallbackOpensMainActivityAndClearsVerifiedUpdate() throws Exception {
        Context context = ApplicationProvider.getApplicationContext();
        SecureSettings settings = new SecureSettings(context, AppIdentity.APP_ID);
        assumeTrue("Refusing to overwrite an existing pending package.", settings.pendingUpdatePath().isEmpty());
        PackageInfo installed = context.getPackageManager().getPackageInfo(context.getPackageName(), 0);
        long installedCode = Build.VERSION.SDK_INT >= 28 ? installed.getLongVersionCode() : installed.versionCode;
        int sessionId = 7241;
        settings.setPendingUpdate("unused-installer-callback-test.apk", installedCode,
                "callback-test", false);
        settings.markPendingUpdateInstallAttempted(sessionId);
        Intent callback = new Intent(context, MainActivity.class)
                .setAction(UpdateStatusActivity.ACTION_INSTALL_RESULT)
                .putExtra(PackageInstaller.EXTRA_SESSION_ID, sessionId)
                .putExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_SUCCESS);
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(callback)) {
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            assertTrue("The successful update callback should clear its verified staged state.",
                    settings.pendingUpdatePath().isEmpty());
            scenario.onActivity(activity -> assertFalse(activity.isFinishing()));
        } finally {
            settings.clearPendingUpdate();
        }
    }
}
