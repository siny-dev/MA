package com.siny.mobilebasic.modules;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;

import org.json.JSONObject;
import org.junit.Test;

import java.io.IOException;

public final class AutoUpdateEmergencyFeedTest {
    private static final String SHA = "a".repeat(64);

    @Test public void acceptsOnlyEnabledMandatoryPatchForThisAppAndPackage() throws Exception {
        JSONObject feed = new JSONObject()
                .put("schema", 1).put("platform", "android")
                .put("app_id", "ma-3c44c3e1b8")
                .put("package_name", "com.siny.apps.ma_3c44c3e1b8")
                .put("emergency_patch", new JSONObject()
                        .put("enabled", true).put("mandatory", true)
                        .put("version", "1.0.042").put("version_code", 1029)
                        .put("apk_url", "https://github.com/siny-dev/MA/releases/download/v1/MA.apk")
                        .put("sha256", SHA).put("message", "복구 패치"));

        AutoUpdateModule.EmergencyPatch patch = AutoUpdateModule.parseEmergencyPatch(
                feed, "ma-3c44c3e1b8", "com.siny.apps.ma_3c44c3e1b8");

        assertEquals("1.0.042", patch.versionName);
        assertEquals(1029L, patch.versionCode);
        assertEquals(SHA, patch.sha256);
        assertEquals("복구 패치", patch.message);
    }

    @Test public void ignoresDisabledOrAbsentCommand() throws Exception {
        assertNull(AutoUpdateModule.parseEmergencyPatch(new JSONObject(), "ma", "pkg"));
        JSONObject disabled = new JSONObject().put("emergency_patch",
                new JSONObject().put("enabled", false));
        assertNull(AutoUpdateModule.parseEmergencyPatch(disabled, "ma", "pkg"));
    }

    @Test public void rejectsWrongAppAndMalformedCommandInsteadOfApplyingIt() {
        JSONObject wrongApp = new JSONObject();
        try {
            wrongApp.put("schema", 1).put("platform", "android").put("app_id", "other")
                    .put("package_name", "pkg")
                    .put("emergency_patch", new JSONObject().put("enabled", true));
        } catch (Exception e) { throw new AssertionError(e); }
        assertThrows(IOException.class,
                () -> AutoUpdateModule.parseEmergencyPatch(wrongApp, "ma", "pkg"));

        JSONObject malformed = new JSONObject();
        try {
            malformed.put("schema", 1).put("platform", "android").put("app_id", "ma")
                    .put("package_name", "pkg")
                    .put("emergency_patch", new JSONObject().put("enabled", true)
                            .put("mandatory", true).put("version", "1.1")
                            .put("version_code", 2).put("apk_url", "https://example.test/a.apk")
                            .put("sha256", "bad"));
        } catch (Exception e) { throw new AssertionError(e); }
        assertThrows(IOException.class,
                () -> AutoUpdateModule.parseEmergencyPatch(malformed, "ma", "pkg"));
    }
}
