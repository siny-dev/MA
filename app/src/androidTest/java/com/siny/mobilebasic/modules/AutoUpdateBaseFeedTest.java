package com.siny.mobilebasic.modules;

import android.content.Context;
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
        updater = new AutoUpdateModule(context, settings);
    }

    @After public void restoreSettingsAndRemoveTestDownload() {
        if (ownsTestPendingUpdate) updater.clearPendingUpdateAfterSuccess();
        settings.save(previousServer, previousToken, previousUpdateUrl);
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
        updater = new AutoUpdateModule(context, settings);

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
        assertTrue("Forced older source did not reach Android's installer boundary: " + forcedInstall.message,
                "install-started".equals(forcedInstall.status) || "needs-permission".equals(forcedInstall.status));
        assertTrue("Forced older-source package was lost before installer handoff.",
                !settings.pendingUpdatePath().isEmpty());
        updater.clearPendingUpdateAfterSuccess();
        ownsTestPendingUpdate = false;

        settings.save(previousServer, previousToken, baseUrl.replace("/manifest", "/bad-manifest"));
        AutoUpdateModule.Result invalid = updater.checkAndDownload();
        assertEquals("Bad-SHA update must be rejected.", "error", invalid.status);
        assertTrue("Invalid package must not be staged.", settings.pendingUpdatePath().isEmpty());

        settings.save(previousServer, previousToken, baseUrl);
        AutoUpdateModule.Result normal = updater.checkAndDownload();
        ownsTestPendingUpdate = !settings.pendingUpdatePath().isEmpty();
        assertEquals("New version was not staged: " + normal.message, "update-ready", normal.status);
        assertEquals(versionCode, settings.pendingUpdateVersionCode());
        AutoUpdateModule.Result install = updater.installPending(null);
        android.util.Log.i("BaseAutoUpdateTest", "PackageInstaller state: " + install.status);
        assertTrue("The verified update must reach Android's installer boundary.",
                "install-started".equals(install.status) || "needs-permission".equals(install.status));
        assertTrue("Installer result must not lose the verified package.", !settings.pendingUpdatePath().isEmpty());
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
            while (settings.pendingUpdatePath().isEmpty() && System.currentTimeMillis() < deadline) {
                Thread.sleep(100L);
            }
            ownsTestPendingUpdate = !settings.pendingUpdatePath().isEmpty();
            assertTrue("Launching the base app did not automatically download its newer feed version.",
                    ownsTestPendingUpdate);
            assertEquals("Automatic launch update used the wrong versionCode.",
                    Long.parseLong(args.getString("localUpdateVersionCode", "7")),
                    settings.pendingUpdateVersionCode());
            assertTrue("The verified automatic update did not request Android's installer permission flow.",
                    settings.pendingUpdateAwaitingPermission());
            android.util.Log.i("BaseAutoUpdateTest", "Automatic launch update reached Android permission gate");
        }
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
