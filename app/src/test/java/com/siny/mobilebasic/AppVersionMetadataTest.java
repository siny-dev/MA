package com.siny.mobilebasic;

import static org.junit.Assert.assertEquals;

import org.json.JSONObject;
import org.junit.Test;

import java.nio.file.Files;
import java.nio.file.Paths;

public final class AppVersionMetadataTest {
    @Test public void applicationAndAutoUpdateVersionsStayInSync() throws Exception {
        JSONObject root = new JSONObject(Files.readString(Paths.get("version.json")));
        JSONObject asset = new JSONObject(Files.readString(Paths.get(
                "app/src/main/assets/version.json")));

        assertEquals(root.getString("app_id"), asset.getString("app_id"));
        assertEquals(root.getString("version"), asset.getString("version"));
        assertEquals(root.getInt("version_code"), asset.getInt("version_code"));
    }
}
