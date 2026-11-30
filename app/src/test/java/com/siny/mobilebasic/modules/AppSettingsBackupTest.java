package com.siny.mobilebasic.modules;

import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;

public class AppSettingsBackupTest {
    @Test public void roundTripKeepsAllSettingsAndEscapedText() throws Exception {
        AppSettingsBackup.Settings source = new AppSettingsBackup.Settings(
                "siny-dev/autosync-ma-test", "main", "ghp_secret-token", "https://example.test/feed.json",
                "AIza-key-\"quoted\"", "naver-id", "naver-secret");
        String json = AppSettingsBackup.encode("ma-test", source);
        AppSettingsBackup.Settings restored = AppSettingsBackup.decode(input(json), "ma-test");

        assertEquals(source.repository, restored.repository);
        assertEquals(source.branch, restored.branch);
        assertEquals(source.githubToken, restored.githubToken);
        assertEquals(source.updateManifestUrl, restored.updateManifestUrl);
        assertEquals(source.geminiApiKey, restored.geminiApiKey);
        assertEquals(source.naverClientId, restored.naverClientId);
        assertEquals(source.naverClientSecret, restored.naverClientSecret);
    }

    @Test public void rejectsBackupForAnotherApp() throws Exception {
        String json = AppSettingsBackup.encode("ma-one",
                new AppSettingsBackup.Settings("", "main", "", "", "", "", ""));
        try {
            AppSettingsBackup.decode(input(json), "ma-two");
            fail("Expected app identity rejection");
        } catch (org.json.JSONException expected) {
            // expected
        }
    }

    @Test public void rejectsOversizedBackupBeforeParsing() throws Exception {
        byte[] bytes = new byte[40 * 1024];
        try {
            AppSettingsBackup.decode(new ByteArrayInputStream(bytes), "ma-test");
            fail("Expected size rejection");
        } catch (IOException expected) {
            // expected
        }
    }

    private static ByteArrayInputStream input(String value) {
        return new ByteArrayInputStream(value.getBytes(StandardCharsets.UTF_8));
    }
}
