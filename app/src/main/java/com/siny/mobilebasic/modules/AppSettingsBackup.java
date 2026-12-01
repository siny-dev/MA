package com.siny.mobilebasic.modules;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;

/** Portable, app-scoped text backup for MA settings. */
public final class AppSettingsBackup {
    private static final int SCHEMA = 1;
    private static final int MAX_BYTES = 32 * 1024;
    private static final int MAX_VALUE_LENGTH = 8192;

    private AppSettingsBackup() { }

    public static String encode(String appId, Settings settings) throws JSONException {
        JSONObject json = new JSONObject();
        json.put("schema", SCHEMA);
        json.put("app_id", checked(appId, "app_id"));
        json.put("autosync_repository", checked(settings.repository, "autosync_repository"));
        json.put("autosync_branch", checked(settings.branch, "autosync_branch"));
        json.put("github_write_token", checked(settings.githubToken, "github_write_token"));
        json.put("autoupdate_manifest_url", checked(settings.updateManifestUrl, "autoupdate_manifest_url"));
        json.put("gemini_api_key", checked(settings.geminiApiKey, "gemini_api_key"));
        json.put("naver_client_id", checked(settings.naverClientId, "naver_client_id"));
        json.put("naver_client_secret", checked(settings.naverClientSecret, "naver_client_secret"));
        return json.toString(2) + "\n";
    }

    /** Writes an app-private, automatically named snapshot without opening a file picker. */
    public static File saveAutomatically(File privateDirectory, String appId, Settings settings)
            throws IOException, JSONException {
        if (privateDirectory == null || settings == null) throw new IllegalArgumentException("Backup destination and settings are required.");
        File target = automaticFile(privateDirectory, appId);
        if (!privateDirectory.isDirectory() && !privateDirectory.mkdirs()) {
            throw new IOException("Could not create the private settings directory.");
        }
        File temporary = new File(privateDirectory, target.getName() + ".tmp");
        byte[] data = encode(appId, settings).getBytes(StandardCharsets.UTF_8);
        try (FileOutputStream output = new FileOutputStream(temporary)) {
            output.write(data);
            output.flush();
            output.getFD().sync();
        }
        try {
            Files.move(temporary.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException unsupported) {
            Files.move(temporary.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
        }
        return target;
    }

    /** Reads the current app's automatic snapshot, or returns null if none exists yet. */
    public static Settings loadAutomatically(File privateDirectory, String expectedAppId)
            throws IOException, JSONException {
        if (privateDirectory == null) throw new IllegalArgumentException("Settings directory is required.");
        File source = automaticFile(privateDirectory, expectedAppId);
        if (!source.isFile()) return null;
        try (InputStream input = new FileInputStream(source)) {
            return decode(input, expectedAppId);
        }
    }

    public static File automaticFile(File privateDirectory, String appId) throws JSONException {
        if (privateDirectory == null) throw new IllegalArgumentException("Settings directory is required.");
        if (appId == null || !appId.matches("[a-z0-9][a-z0-9._-]{0,62}")) {
            throw new JSONException("Invalid app_id value.");
        }
        return new File(privateDirectory, appId + "-settings.json");
    }

    public static Settings decode(InputStream input, String expectedAppId)
            throws IOException, JSONException {
        if (input == null) throw new IOException("Backup file is unavailable.");
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        byte[] buffer = new byte[4096];
        int count;
        while ((count = input.read(buffer)) != -1) {
            if (bytes.size() + count > MAX_BYTES) throw new IOException("Backup file is too large.");
            bytes.write(buffer, 0, count);
        }
        JSONObject json = new JSONObject(bytes.toString(StandardCharsets.UTF_8.name()));
        if (json.optInt("schema", 0) != SCHEMA
                || !expectedAppId.equals(json.optString("app_id", ""))) {
            throw new JSONException("This backup does not belong to this MA app.");
        }
        return new Settings(
                checked(json.getString("autosync_repository"), "autosync_repository"),
                checked(json.getString("autosync_branch"), "autosync_branch"),
                checked(json.getString("github_write_token"), "github_write_token"),
                checked(json.getString("autoupdate_manifest_url"), "autoupdate_manifest_url"),
                checked(json.getString("gemini_api_key"), "gemini_api_key"),
                checked(json.getString("naver_client_id"), "naver_client_id"),
                checked(json.getString("naver_client_secret"), "naver_client_secret"));
    }

    private static String checked(String value, String field) throws JSONException {
        if (value == null || value.length() > MAX_VALUE_LENGTH) {
            throw new JSONException("Invalid " + field + " value.");
        }
        return value;
    }

    public static final class Settings {
        public final String repository;
        public final String branch;
        public final String githubToken;
        public final String updateManifestUrl;
        public final String geminiApiKey;
        public final String naverClientId;
        public final String naverClientSecret;

        public Settings(String repository, String branch, String githubToken, String updateManifestUrl,
                        String geminiApiKey, String naverClientId, String naverClientSecret) {
            this.repository = repository;
            this.branch = branch;
            this.githubToken = githubToken;
            this.updateManifestUrl = updateManifestUrl;
            this.geminiApiKey = geminiApiKey;
            this.naverClientId = naverClientId;
            this.naverClientSecret = naverClientSecret;
        }
    }
}
