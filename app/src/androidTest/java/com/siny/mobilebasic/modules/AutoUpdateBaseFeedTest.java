package com.siny.mobilebasic.modules;

import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.app.Activity;
import android.app.Instrumentation;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.TextView;

import com.siny.mobilebasic.AppIdentity;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

import androidx.test.core.app.ApplicationProvider;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.siny.mobilebasic.MainActivity;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

/** Exercises the generic base-tool updater contract against a disposable local feed. */
@RunWith(AndroidJUnit4.class)
public final class AutoUpdateBaseFeedTest {
    private Context context;
    private SecureSettings settings;
    private String previousServer;
    private String previousToken;
    private String previousUpdateUrl;
    private AutoUpdateModule updater;
    private boolean ownsTestPendingUpdate;

    @Before public void setUp() {
        context = ApplicationProvider.getApplicationContext();
        settings = new SecureSettings(context, AppIdentity.APP_ID);
        previousServer = settings.repository();
        previousToken = settings.autosyncToken();
        previousUpdateUrl = settings.updateManifestUrl();
        updater = new AutoUpdateModule(context, settings, "");
    }

    @After public void restoreSettingsAndRemoveTestDownload() {
        if (ownsTestPendingUpdate) updater.clearPendingUpdateAfterSuccess();
        settings.save(previousServer, previousToken, previousUpdateUrl);
    }

    @Test public void staleOrMismatchedFeedDoesNotClaimTheInstalledAppIsLatest() throws Exception {
        assumeTrue("Refusing to replace an existing pending update.", settings.pendingUpdatePath().isEmpty());
        Bundle args = InstrumentationRegistry.getArguments();
        String baseUrl = args.getString("localUpdateManifestUrl", "");
        assumeTrue("Disposable local AutoUpdate feed is not configured; run the isolated AutoUpdate emulator harness.",
                baseUrl.startsWith("http://127.0.0.1:"));

        settings.save(previousServer, previousToken, baseUrl.replace("/manifest", "/stale-feed-manifest"));
        AutoUpdateModule.Result stale = updater.checkAndDownload();
        assertEquals("A lagging update feed must not report the installed app as latest.",
                "feed-behind", stale.status);
        assertTrue(stale.message.contains("최신이라고 판정하지 않았습니다"));

        settings.save(previousServer, previousToken,
                baseUrl.replace("/manifest", "/version-name-mismatch-manifest"));
        AutoUpdateModule.Result mismatch = updater.checkAndDownload();
        assertEquals("Equal version codes with different names must be surfaced as inconsistent metadata.",
                "version-name-mismatch", mismatch.status);
        assertTrue(mismatch.message.contains("versionCode는 같지만 버전명이 다릅니다"));
        assertTrue("A stale or inconsistent feed must not stage an APK.", settings.pendingUpdatePath().isEmpty());
    }

    @Test public void retriesTransientApkDigestMismatchAndStagesOnlyTheVerifiedDownload() throws Exception {
        assumeTrue("Refusing to replace an existing pending update.", settings.pendingUpdatePath().isEmpty());
        Bundle args = InstrumentationRegistry.getArguments();
        String baseUrl = args.getString("localUpdateManifestUrl", "");
        assumeTrue("Disposable local AutoUpdate feed is not configured; run the isolated AutoUpdate emulator harness.",
                baseUrl.startsWith("http://127.0.0.1:"));
        assertEquals("GitHub release assets should be fetched with a cache-busting nonce after a digest mismatch.",
                "https://github.com/siny-dev/auto-update/releases/download/tag/MA.apk?_ma_refresh=23",
                AutoUpdateModule.cacheBustedGithubAssetUrl(
                        "https://github.com/siny-dev/auto-update/releases/download/tag/MA.apk", 23L));
        String signedObjectUrl = "https://storage.example.test/package.apk?signature=keep-exact";
        assertEquals("Signed non-GitHub URLs must remain byte-for-byte unchanged.", signedObjectUrl,
                AutoUpdateModule.cacheBustedGithubAssetUrl(signedObjectUrl, 23L));

        settings.save(previousServer, previousToken, baseUrl.replace("/manifest", "/transient-integrity-manifest"));
        AutoUpdateModule.Result result = updater.checkAndDownload();
        ownsTestPendingUpdate = !settings.pendingUpdatePath().isEmpty();

        assertEquals("A transient stale/corrupt CDN response should be fetched again, then verified: "
                + result.message, "update-ready", result.status);
        assertEquals(Long.parseLong(args.getString("localUpdateVersionCode", "7")),
                settings.pendingUpdateVersionCode());
        java.io.File staged = new java.io.File(settings.pendingUpdatePath());
        assertTrue("Only a complete, verified APK should be staged after retry.",
                staged.isFile() && staged.length() > 0L);
    }

    @Test public void templateUpdaterHandlesRollbackEmergencyAndAutomaticInstallBoundary() throws Exception {
        assumeTrue("Refusing to replace an existing pending update.", settings.pendingUpdatePath().isEmpty());
        Bundle args = InstrumentationRegistry.getArguments();
        String baseUrl = args.getString("localUpdateManifestUrl", "");
        assumeTrue("Disposable local AutoUpdate feed is not configured; run the isolated AutoUpdate emulator harness.",
                baseUrl.startsWith("http://127.0.0.1:"));
        long versionCode = Long.parseLong(args.getString("localUpdateVersionCode", "7"));

        // The recovery manifest is a separate app-repository feed. Prove that it
        // still stages a verified mandatory package when the normal stable feed
        // is broken, as an emergency channel must not depend on that feed.
        String independentEmergencyUrl = baseUrl.replace("/manifest", "/independent-emergency-manifest");
        updater = new AutoUpdateModule(context, settings, independentEmergencyUrl);
        settings.save(previousServer, previousToken, baseUrl.replace("/manifest", "/bad-manifest"));
        AutoUpdateModule.Result independentEmergency = updater.checkAndDownload();
        ownsTestPendingUpdate = !settings.pendingUpdatePath().isEmpty();
        assertEquals("Independent recovery feed did not bypass the broken stable package: "
                + independentEmergency.message, "update-ready", independentEmergency.status);
        assertTrue("Independent recovery command must require the update.", independentEmergency.mandatory);
        assertEquals("Independent recovery command chose the wrong install code.",
                Long.parseLong(args.getString("localForceVersionCode", "0")),
                settings.pendingUpdateVersionCode());
        updater.clearPendingUpdateAfterSuccess();
        ownsTestPendingUpdate = false;
        updater = new AutoUpdateModule(context, settings, "");

        settings.save(previousServer, previousToken, baseUrl.replace("/manifest", "/rollback-manifest"));
        AutoUpdateModule.RollbackCatalog rollback = updater.getRollbackCatalog();
        assertEquals("The rollback picker must retain the full version history.", 580, rollback.versions.size());
        boolean foundStable = false;
        for (AutoUpdateModule.RollbackVersion version : rollback.versions) {
            if (version.stable && version.sourceVersionCode == 4) foundStable = true;
        }
        assertTrue("The marked stable source was not identified in the app rollback list.", foundStable);

        settings.save(previousServer, previousToken, baseUrl.replace("/manifest", "/emergency-manifest"));
        AutoUpdateModule.Result emergency = updater.checkAndDownload();
        ownsTestPendingUpdate = !settings.pendingUpdatePath().isEmpty();
        assertEquals("Forced older source was not staged: " + emergency.message, "update-ready", emergency.status);
        assertTrue("Forced update must be mandatory.", emergency.mandatory);
        assertTrue("Forced-update state must persist for the app-wide blocker.", settings.pendingUpdateMandatory());
        long forcedInstallCode = Long.parseLong(args.getString("localForceVersionCode", "0"));
        assertEquals("The selected older source must still use a higher Android install code.",
                forcedInstallCode, settings.pendingUpdateVersionCode());
        assertEquals("The selected source-version label must be preserved.",
                args.getString("localForceVersion", "1.0.001"), settings.pendingUpdateVersionName());
        assertEquals("Local forced older source test", settings.pendingUpdateMessage());
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            // The mandatory installer request intentionally opens Android's own
            // unknown-app-sources screen. Return to MA before exercising its recovery action.
            InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK);
            scenario.onActivity(activity -> assertTrue(
                    "Forced-update release guidance was not shown in the app.",
                    containsText(activity.getWindow().getDecorView(), "Local forced older source test")));
            scenario.onActivity(activity -> assertTrue(
                    "The requested emergency-patch label changed.",
                    containsText(activity.getWindow().getDecorView(), "긴급패치가 필요합니다")));
            scenario.onActivity(activity -> assertTrue(
                    "The requested rollback label changed.",
                    containsText(activity.getWindow().getDecorView(), "버전 롤백")));
            scenario.onActivity(activity -> {
                View rollbackButton = findTextView(activity.getWindow().getDecorView(), "버전 롤백");
                assertTrue("The rollback escape action is not clickable.", rollbackButton != null && rollbackButton.performClick());
            });
            long rollbackPickerDeadline = System.currentTimeMillis() + 10_000L;
            while (!activeWindowContains("롤백할 버전 선택") && System.currentTimeMillis() < rollbackPickerDeadline) {
                Thread.sleep(100L);
            }
            assertTrue("The mandatory update overlay did not open the rollback version picker.",
                    activeWindowContains("롤백할 버전 선택"));
            InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK);
        }
        AutoUpdateModule.RollbackCatalog emergencyCatalog = updater.getRollbackCatalog();
        assertEquals("The emergency feed did not expose its recovery rollback entry.", 1,
                emergencyCatalog.versions.size());
        AutoUpdateModule.Result recoveryRollback = updater.checkAndDownloadRollback(emergencyCatalog.versions.get(0));
        assertEquals("Rollback could not replace the staged mandatory package: " + recoveryRollback.message,
                "update-ready", recoveryRollback.status);
        assertTrue("Choosing a rollback must replace the mandatory gate state.", !settings.pendingUpdateMandatory());
        assertEquals("The rollback source label was not retained.", "1.0.001", settings.pendingUpdateVersionName());

        settings.save(previousServer, previousToken, baseUrl.replace("/manifest", "/emergency-manifest"));
        emergency = updater.checkAndDownload();
        assertEquals("Emergency package could not be restaged after rollback validation.", "update-ready", emergency.status);
        ownsTestPendingUpdate = !settings.pendingUpdatePath().isEmpty();
        AutoUpdateModule.Result forcedInstall = updater.installPending(null);
        android.util.Log.i("BaseAutoUpdateTest", "Forced old-source PackageInstaller state: " + forcedInstall.status);
        assertTrue("Forced older source did not reach Android's install/relaunch boundary: " + forcedInstall.message,
                "install-started".equals(forcedInstall.status) || "needs-permission".equals(forcedInstall.status)
                        || "needs-relaunch-access".equals(forcedInstall.status));
        assertTrue("Forced older-source package was lost before Android's install/relaunch gate.",
                !settings.pendingUpdatePath().isEmpty());
        updater.clearPendingUpdateAfterSuccess();
        ownsTestPendingUpdate = false;

        settings.save(previousServer, previousToken, baseUrl.replace("/manifest", "/bad-manifest"));
        AutoUpdateModule.Result invalid = updater.checkAndDownload();
        assertEquals("Bad-SHA update must be rejected.", "error", invalid.status);
        assertTrue("A persistent digest mismatch must remain clearly identified after retry.",
                invalid.message.contains("SHA-256"));
        assertTrue("Invalid package must not be staged.", settings.pendingUpdatePath().isEmpty());

        settings.save(previousServer, previousToken, baseUrl);
        AutoUpdateModule.Result normal = updater.checkAndDownload();
        ownsTestPendingUpdate = !settings.pendingUpdatePath().isEmpty();
        assertEquals("New version was not staged: " + normal.message, "update-ready", normal.status);
        assertEquals(versionCode, settings.pendingUpdateVersionCode());
        AutoUpdateModule.Result install = updater.installPending(null);
        android.util.Log.i("BaseAutoUpdateTest", "PackageInstaller state: " + install.status);
        assertTrue("The verified update must reach Android's install/relaunch boundary.",
                "install-started".equals(install.status) || "needs-permission".equals(install.status)
                        || "needs-relaunch-access".equals(install.status));
        assertTrue("Android's installation gate must not lose the verified package.", !settings.pendingUpdatePath().isEmpty());
    }

    @Test public void launchingTheBaseAppAutomaticallyChecksAndStagesAnUpdate() throws Exception {
        assumeTrue("Refusing to replace an existing pending update.", settings.pendingUpdatePath().isEmpty());
        Bundle args = InstrumentationRegistry.getArguments();
        String baseUrl = args.getString("localUpdateManifestUrl", "");
        assumeTrue("Disposable local AutoUpdate feed is not configured; run the isolated AutoUpdate emulator harness.",
                baseUrl.startsWith("http://127.0.0.1:"));
        settings.save(previousServer, previousToken, baseUrl);
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            long deadline = System.currentTimeMillis() + 30_000L;
            while (System.currentTimeMillis() < deadline) {
                boolean staged = !settings.pendingUpdatePath().isEmpty();
                boolean installerBoundaryReached = settings.pendingUpdateAwaitingPermission()
                        || settings.pendingUpdateInstallSessionId() >= 0;
                boolean relaunchAccessDialog = activeWindowContains("업데이트 후 자동 재실행");
                if (staged && (installerBoundaryReached || relaunchAccessDialog)) break;
                Thread.sleep(100L);
            }
            ownsTestPendingUpdate = !settings.pendingUpdatePath().isEmpty();
            assertTrue("Launching the base app did not automatically download its newer feed version.",
                    ownsTestPendingUpdate);
            assertEquals("Automatic launch update used the wrong versionCode.",
                    Long.parseLong(args.getString("localUpdateVersionCode", "7")),
                    settings.pendingUpdateVersionCode());
            boolean permissionGate = settings.pendingUpdateAwaitingPermission();
            boolean installerSessionStarted = settings.pendingUpdateInstallSessionId() >= 0;
            boolean relaunchAccessDialog = activeWindowContains("업데이트 후 자동 재실행");
            assertTrue("The verified automatic update did not reach Android's install or relaunch gate.",
                    permissionGate || installerSessionStarted || relaunchAccessDialog);
            android.util.Log.i("BaseAutoUpdateTest", permissionGate
                    ? "Automatic launch update reached Android permission gate"
                    : installerSessionStarted ? "Automatic launch update created Android installer session"
                    : "Automatic launch update reached Android's relaunch permission gate");
        }
    }

    @Test public void brokenFeedsAndDownloadsNeverReplaceTheLastVerifiedPackage() throws Exception {
        assumeTrue("Refusing to replace an existing pending update.", settings.pendingUpdatePath().isEmpty());
        Bundle args = InstrumentationRegistry.getArguments();
        String baseUrl = args.getString("localUpdateManifestUrl", "");
        assumeTrue("Disposable local AutoUpdate feed is not configured; run the isolated AutoUpdate emulator harness.",
                baseUrl.startsWith("http://127.0.0.1:"));

        // Keep this scenario hermetic: failure tests must not quietly depend on a live recovery server.
        updater = new AutoUpdateModule(context, settings, "");
        settings.save(previousServer, previousToken, baseUrl);
        AutoUpdateModule.Result staged = updater.checkAndDownload();
        assertEquals("The control package must be staged before injecting failures: " + staged.message,
                "update-ready", staged.status);
        ownsTestPendingUpdate = true;
        String protectedPath = settings.pendingUpdatePath();
        long protectedVersion = settings.pendingUpdateVersionCode();
        byte[] protectedBytes = java.nio.file.Files.readAllBytes(new java.io.File(protectedPath).toPath());

        String[] failingFeeds = {
                "/missing-manifest",       // gone release metadata
                "/unavailable-manifest",   // server unavailable
                "/redirect-loop-manifest", // proxy/CDN redirect loop
                "/invalid-json-manifest",  // HTML proxy error returned with HTTP 200
                "/bad-manifest",           // valid feed, incorrect digest
                "/corrupt-package-manifest", // matching digest for a non-APK body
                "/missing-package-manifest", // metadata exists, release asset is gone
                "/partial-download-manifest" // connection closes halfway through the APK
        };
        for (String route : failingFeeds) {
            settings.save(previousServer, previousToken, baseUrl.replace("/manifest", route));
            AutoUpdateModule.Result failure = updater.checkAndDownload();
            assertTrue("Injected failure was reported as a successful update for " + route
                            + ": " + failure.status + " · " + failure.message,
                    !"update-ready".equals(failure.status) && !"install-started".equals(failure.status)
                            && !"up-to-date".equals(failure.status));
            assertEquals("The previously verified package reference was lost after " + route,
                    protectedPath, settings.pendingUpdatePath());
            assertEquals("The pending version changed after " + route,
                    protectedVersion, settings.pendingUpdateVersionCode());
            assertTrue("The verified recovery package disappeared after " + route,
                    new java.io.File(protectedPath).isFile());
            assertTrue("A failed candidate overwrote the verified recovery package after " + route,
                    java.util.Arrays.equals(protectedBytes,
                            java.nio.file.Files.readAllBytes(new java.io.File(protectedPath).toPath())));
        }
    }


    @Test public void remoteUpdatePollingWaitsForNetworkButPendingPackagesDoNot() {
        assertFalse("A pending local install must bypass remote polling.",
                UpdateJobService.shouldCheckRemoteUpdate(true, false));
        assertFalse("An offline app must not repeatedly contact the update feed.",
                UpdateJobService.shouldCheckRemoteUpdate(false, false));
        assertTrue("Remote update checks should resume when internet returns.",
                UpdateJobService.shouldCheckRemoteUpdate(false, true));
    }

    @Test public void pendingInstallerRetryUsesBackoffAndNeverStrandsVerifiedPackage() {
        long now = 100L * 60L * 60L * 1000L;
        long firstDelay = AutoUpdateModule.pendingInstallRetryDelayMs(1);
        long secondDelay = AutoUpdateModule.pendingInstallRetryDelayMs(2);
        assertTrue("A fresh verified package must be installable.",
                AutoUpdateModule.shouldRetryPendingInstall(false, 0L, 0, false, false, false, now));
        assertFalse("An active Android installer session must not be duplicated.",
                AutoUpdateModule.shouldRetryPendingInstall(true, now - firstDelay * 2, 1, false, false, true, now));
        assertFalse("Automatic retries must not start before the backoff expires.",
                AutoUpdateModule.shouldRetryPendingInstall(true, now - firstDelay + 1, 1, false, false, false, now));
        assertTrue("An expired attempt must be retried automatically.",
                AutoUpdateModule.shouldRetryPendingInstall(true, now - firstDelay, 1, false, false, false, now));
        assertEquals("Retries should back off exponentially.", firstDelay * 2L, secondDelay);
        assertFalse("The second retry must also respect its longer backoff.",
                AutoUpdateModule.shouldRetryPendingInstall(true, now - secondDelay + 1, 2, false, false, false, now));
        assertTrue("A later retry resumes automatically after its backoff.",
                AutoUpdateModule.shouldRetryPendingInstall(true, now - secondDelay, 2, false, false, false, now));
        assertTrue("A device clock moving backward must not strand a verified package.",
                AutoUpdateModule.shouldRetryPendingInstall(true, now + firstDelay, 1, false, false, false, now));
        assertEquals("Long failures must reach a finite six-hour retry ceiling.",
                AutoUpdateModule.PENDING_INSTALL_RETRY_MAX_DELAY_MS,
                AutoUpdateModule.pendingInstallRetryDelayMs(30));
        assertTrue("A verified package must remain eligible after many transient failures.",
                AutoUpdateModule.shouldRetryPendingInstall(true,
                        now - AutoUpdateModule.PENDING_INSTALL_RETRY_MAX_DELAY_MS, 30,
                        false, false, false, now));
        assertTrue("Old installations with incomplete retry metadata must recover.",
                AutoUpdateModule.shouldRetryPendingInstall(true, 0L, 30, false, false, false, now));
        assertFalse("Android install permission must be handled before retrying.",
                AutoUpdateModule.shouldRetryPendingInstall(false, 0L, 0, false, true, false, now));
        assertFalse("A terminal installer failure must wait for a deliberate user retry.",
                AutoUpdateModule.shouldRetryPendingInstall(true, 0L, 1, true, false, false, now));
    }

    @Test public void staleInstallerResultsCannotEraseOrMisreportAnUninstalledUpdate() {
        assertFalse("A callback without a pending package must be ignored.",
                UpdateStatusActivity.isCurrentInstallResult(false, 17, 17));
        assertFalse("A delayed callback from an older install session must be ignored.",
                UpdateStatusActivity.isCurrentInstallResult(true, 16, 17));
        assertFalse("A callback without a session ID must not clear pending state.",
                UpdateStatusActivity.isCurrentInstallResult(true, -1, 17));
        assertFalse("A session callback must not be accepted when no session is recorded.",
                UpdateStatusActivity.isCurrentInstallResult(true, 17, -1));
        assertTrue("Only the currently recorded install session should be accepted.",
                UpdateStatusActivity.isCurrentInstallResult(true, 17, 17));

        assertFalse("Installer success alone must not clear a package that is not installed.",
                UpdateStatusActivity.shouldClearAfterVerifiedInstall(1027, 1036));
        assertTrue("The pending package may be cleared once PackageManager reports its version.",
                UpdateStatusActivity.shouldClearAfterVerifiedInstall(1036, 1036));
        assertTrue("A version newer than the pending one also confirms installation.",
                UpdateStatusActivity.shouldClearAfterVerifiedInstall(1037, 1036));
        assertFalse("The app must not relaunch on a failed or unverified install.",
                UpdateStatusActivity.shouldRelaunchAfterVerifiedInstall(
                        android.content.pm.PackageInstaller.STATUS_SUCCESS, 1027, 1036));
        assertFalse("An installer failure must never relaunch the app as if it were updated.",
                UpdateStatusActivity.shouldRelaunchAfterVerifiedInstall(
                        android.content.pm.PackageInstaller.STATUS_FAILURE, 1036, 1036));
        assertTrue("A verified update should automatically reopen MA.",
                UpdateStatusActivity.shouldRelaunchAfterVerifiedInstall(
                        android.content.pm.PackageInstaller.STATUS_SUCCESS, 1036, 1036));
        assertTrue("User cancellation must remain distinguishable from a transient installer error.",
                UpdateStatusActivity.isTerminalInstallerFailure(
                        android.content.pm.PackageInstaller.STATUS_FAILURE_ABORTED));
        assertFalse("A transient installer failure must remain retryable.",
                UpdateStatusActivity.isTerminalInstallerFailure(
                        android.content.pm.PackageInstaller.STATUS_FAILURE));
    }

    @Test public void pendingUserActionKeepsUpdateStagedWithoutOpeningAndroidSettings() throws Exception {
        assumeTrue("Refusing to replace an existing pending update.", settings.pendingUpdatePath().isEmpty());
        android.content.pm.PackageInfo installed = context.getPackageManager().getPackageInfo(
                context.getPackageName(), 0);
        long installedCode = android.os.Build.VERSION.SDK_INT >= 28
                ? installed.getLongVersionCode() : installed.versionCode;
        int sessionId = 7242;
        settings.setPendingUpdate("unused-pending-action-test.apk", installedCode + 1L,
                "callback-test", true);
        settings.markPendingUpdateInstallAttempted(sessionId);

        Intent callback = new Intent(context, UpdateStatusActivity.class)
                .setAction(UpdateStatusActivity.ACTION_INSTALL_RESULT)
                .putExtra(android.content.pm.PackageInstaller.EXTRA_SESSION_ID, sessionId)
                .putExtra(android.content.pm.PackageInstaller.EXTRA_STATUS,
                        android.content.pm.PackageInstaller.STATUS_PENDING_USER_ACTION)
                .putExtra(Intent.EXTRA_INTENT,
                        new Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES));
        Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
        Instrumentation.ActivityMonitor settingsMonitor = instrumentation.addMonitor(
                new IntentFilter(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES), null, false);
        try (ActivityScenario<UpdateStatusActivity> scenario = ActivityScenario.launch(callback)) {
            instrumentation.waitForIdleSync();
            assertNull("A background update must not send the user to Android settings/install UI.",
                    instrumentation.waitForMonitorWithTimeout(settingsMonitor, 250L));
            assertFalse("The verified package must remain staged for automatic retry.",
                    settings.pendingUpdatePath().isEmpty());
            assertFalse("A pending action is retryable, not a terminal block.",
                    settings.pendingUpdateInstallBlocked());
            assertEquals("The callback session must be cleared before retry.", -1,
                    settings.pendingUpdateInstallSessionId());
        } finally {
            instrumentation.removeMonitor(settingsMonitor);
            settings.clearPendingUpdate();
        }
    }

    @Test public void packageInstallerCallbackOpensMainActivityDirectlyAndAcknowledgesInstalledVersion() throws Exception {
        assumeTrue("Refusing to replace an existing pending update.", settings.pendingUpdatePath().isEmpty());
        android.content.pm.PackageInfo installed = context.getPackageManager().getPackageInfo(
                context.getPackageName(), 0);
        long installedCode = android.os.Build.VERSION.SDK_INT >= 28
                ? installed.getLongVersionCode() : installed.versionCode;
        int sessionId = 7243;
        // MainActivity starts its normal launch check in onResume. Keep this callback test
        // isolated from the harness feed so the relaunched app cannot stage another package.
        settings.save(previousServer, previousToken, "");
        settings.setPendingUpdate("unused-relaunch-ack-test.apk", installedCode,
                "relaunch-ack-test", false);
        settings.markPendingUpdateInstallAttempted(sessionId);

        Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
        Intent callback = new Intent(context, MainActivity.class)
                .setAction(UpdateStatusActivity.ACTION_INSTALL_RESULT)
                .putExtra(android.content.pm.PackageInstaller.EXTRA_SESSION_ID, sessionId)
                .putExtra(android.content.pm.PackageInstaller.EXTRA_STATUS,
                        android.content.pm.PackageInstaller.STATUS_SUCCESS);
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(callback)) {
            instrumentation.waitForIdleSync();
            scenario.onActivity(activity -> assertFalse("MA must remain visible after the installer callback.",
                    activity.isFinishing()));
            long deadline = android.os.SystemClock.uptimeMillis() + 5_000L;
            while (!settings.pendingUpdatePath().isEmpty()
                    && android.os.SystemClock.uptimeMillis() < deadline) {
                Thread.sleep(50L);
            }
            assertTrue("The new MainActivity must acknowledge its verified installed version.",
                    settings.pendingUpdatePath().isEmpty());
        } finally {
            settings.clearPendingUpdate();
        }
    }

    @Test public void callbackCreatedByOlderVersionOpensMaWithoutExistingTask() throws Exception {
        assumeTrue("Refusing to replace an existing pending update.", settings.pendingUpdatePath().isEmpty());
        android.content.pm.PackageInfo installed = context.getPackageManager().getPackageInfo(
                context.getPackageName(), 0);
        long installedCode = android.os.Build.VERSION.SDK_INT >= 28
                ? installed.getLongVersionCode() : installed.versionCode;
        int sessionId = 7244;
        settings.save(previousServer, previousToken, "");
        settings.setPendingUpdate("unused-legacy-callback-test.apk", installedCode,
                "legacy-callback-test", false);
        settings.markPendingUpdateInstallAttempted(sessionId);

        // 1.0.073 and earlier stored this explicit component in the live installer session.
        // The Android installer can remove MA's previous task during package replacement.
        // Model the callback with no MA Activity underneath and require it to start the launcher.
        Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
        Instrumentation.ActivityMonitor mainMonitor = instrumentation.addMonitor(
                MainActivity.class.getName(), null, false);
        Intent legacyCallback = new Intent(context, UpdateStatusActivity.class)
                .setAction(UpdateStatusActivity.ACTION_INSTALL_RESULT)
                .putExtra(android.content.pm.PackageInstaller.EXTRA_SESSION_ID, sessionId)
                .putExtra(android.content.pm.PackageInstaller.EXTRA_STATUS,
                        android.content.pm.PackageInstaller.STATUS_SUCCESS)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            instrumentation.startActivitySync(legacyCallback);
            Activity main = instrumentation.waitForMonitorWithTimeout(mainMonitor, 5_000L);
            assertNotNull("The legacy installer callback must reopen MA even without an existing task.", main);
            instrumentation.waitForIdleSync();
            assertTrue("The installed version must acknowledge and clear its staged update.",
                    settings.pendingUpdatePath().isEmpty());
        } finally {
            instrumentation.removeMonitor(mainMonitor);
            settings.clearPendingUpdate();
        }
    }

    @Test public void pendingRetryAbandonsOrphanedInactiveInstallerSession() throws Exception {
        android.content.pm.PackageInstaller installer = context.getPackageManager().getPackageInstaller();
        android.content.pm.PackageInstaller.SessionParams params = new android.content.pm.PackageInstaller.SessionParams(
                android.content.pm.PackageInstaller.SessionParams.MODE_FULL_INSTALL);
        params.setAppPackageName(context.getPackageName());
        int sessionId = installer.createSession(params);
        SecureSettings settings = new SecureSettings(context, AppIdentity.APP_ID);
        try {
            settings.setPendingUpdate("unused-staged-package.apk", 777L, "9.9.9", false);
            settings.markPendingUpdateInstallAttempted(sessionId);
            long retryAt = settings.pendingUpdateInstallAttemptedAt()
                    + AutoUpdateModule.pendingInstallRetryDelayMs(settings.pendingUpdateInstallAttemptCount());
            assertTrue("A due retry should clear the orphaned session before starting again.",
                    AutoUpdateModule.preparePendingInstallRetry(context, settings, retryAt));
            assertEquals("Retry preparation should release the old installer session.", -1,
                    settings.pendingUpdateInstallSessionId());
            long abandonDeadline = android.os.SystemClock.uptimeMillis() + 5_000L;
            boolean orphanStillListed;
            do {
                orphanStillListed = false;
                for (android.content.pm.PackageInstaller.SessionInfo session : installer.getMySessions()) {
                    if (session.getSessionId() == sessionId) {
                        orphanStillListed = true;
                        break;
                    }
                }
                if (orphanStillListed) Thread.sleep(100L);
            } while (orphanStillListed && android.os.SystemClock.uptimeMillis() < abandonDeadline);
            assertFalse("An inactive orphaned session must be abandoned before retrying.", orphanStillListed);
        } finally {
            try { installer.abandonSession(sessionId); } catch (RuntimeException ignored) { }
            settings.clearPendingUpdate();
        }
    }

    @Test public void appDeclaresAndroidSilentSelfUpdateCapability() {
        try {
            android.content.pm.PackageInfo info = context.getPackageManager().getPackageInfo(
                    context.getPackageName(), android.content.pm.PackageManager.GET_PERMISSIONS);
            boolean canRequestInstall = false;
            boolean declaresNoUserActionUpdate = false;
            if (info.requestedPermissions != null) {
                for (String permission : info.requestedPermissions) {
                    if ("android.permission.REQUEST_INSTALL_PACKAGES".equals(permission)) {
                        canRequestInstall = true;
                    }
                    if ("android.permission.UPDATE_PACKAGES_WITHOUT_USER_ACTION".equals(permission))
                        declaresNoUserActionUpdate = true;
                }
            }
            assertTrue("MA must declare REQUEST_INSTALL_PACKAGES before it can reach Android's install flow.",
                    canRequestInstall);
            assertTrue("MA must declare Android's no-user-action self-update capability.",
                    declaresNoUserActionUpdate);
            assertTrue("MA must meet Android 15's target SDK threshold for no-user-action updates.",
                    info.applicationInfo.targetSdkVersion >= 33);
            android.content.Intent permissionSettings = AutoUpdateModule.createInstallPermissionSettingsIntent(context);
            assertEquals(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    permissionSettings.getAction());
            assertEquals("package:" + context.getPackageName(), permissionSettings.getDataString());
            assertFalse("Permission setup must open Android settings, never the package installer.",
                    android.content.Intent.ACTION_INSTALL_PACKAGE.equals(permissionSettings.getAction()));
        } catch (android.content.pm.PackageManager.NameNotFoundException missing) {
            throw new AssertionError("MA package permissions could not be read.", missing);
        }
    }

    @Test public void packageIntegrityErrorsExplainDigestAndSignerFailuresSeparately() {
        String digest = AutoUpdateModule.safeMessage(new SecurityException(
                "Update package SHA-256 does not match the manifest"));
        String signer = AutoUpdateModule.safeMessage(new SecurityException(
                "APK signing certificate does not match the installed app"));
        assertTrue("A digest failure should identify the manifest hash mismatch.", digest.contains("SHA-256"));
        assertTrue("A signer failure should explain that the installed app signature differs.",
                signer.contains("서명 인증서") && signer.contains("현재 설치된 MA"));
        assertFalse("Digest and signing failures must not collapse into the same generic message.",
                digest.equals(signer));
    }

    private static boolean containsText(View view, String expected) {
        if (view instanceof TextView && ((TextView) view).getText().toString().contains(expected)) return true;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                if (containsText(group.getChildAt(i), expected)) return true;
            }
        }
        return false;
    }

    private static View findTextView(View view, String expected) {
        if (view instanceof TextView && expected.contentEquals(((TextView) view).getText())) return view;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                View found = findTextView(group.getChildAt(i), expected);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static boolean activeWindowContains(String expected) {
        AccessibilityNodeInfo root = InstrumentationRegistry.getInstrumentation()
                .getUiAutomation().getRootInActiveWindow();
        return root != null && nodeContainsText(root, expected);
    }

    private static boolean nodeContainsText(AccessibilityNodeInfo node, String expected) {
        CharSequence text = node.getText();
        if (text != null && expected.contentEquals(text)) return true;
        for (int i = 0; i < node.getChildCount(); i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child != null && nodeContainsText(child, expected)) return true;
        }
        return false;
    }
}
