package com.siny.mobilebasic.modules;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;

import java.nio.ByteBuffer;
import java.security.KeyStore;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/** Stores app settings separately and encrypts the AutoSync token with Android Keystore AES-GCM. */
public final class SecureSettings {
    private static final String PREFS = "mobile_basic_settings";
    private static final String KEY_ALIAS_PREFIX = "com.siny.mobilebasic.token.";
    private static final String REPOSITORY = "autosync_repository";
    private static final String SETTINGS_SAVED = "settings_saved";
    private static final String GITHUB_TOKEN = "autosync_github_token_gcm";
    private static final String LEGACY_TOKEN = "autosync_token_gcm";
    private static final String UPDATE_URL = "autoupdate_manifest_url";
    private static final String ENCRYPTED_TOKEN = "autosync_token_gcm";
    private static final String CLOVA_STUDIO_KEY = "ma_clova_studio_api_key_gcm";
    private static final String NAVER_API_KEY_ID = "ma_naver_api_key_id_gcm";
    private static final String NAVER_API_KEY = "ma_naver_api_key_gcm";
    private final SharedPreferences prefs;
    private final String keyAlias;
    private final String defaultRepository;
    private final String defaultRepositoryBranch;
    private final String defaultUpdateUrl;
    private final String defaultEmergencyUpdateUrl;

    public SecureSettings(Context context, String appId) {
        Context app = context.getApplicationContext();
        prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        keyAlias = KEY_ALIAS_PREFIX + appId;
        defaultRepository = assetSyncValue(app, "repository");
        defaultRepositoryBranch = assetSyncValue(app, "branch");
        defaultUpdateUrl = assetValue(app, "update_manifest_url");
        defaultEmergencyUpdateUrl = assetValue(app, "emergency_update_manifest_url");
    }

    public String repository() {
        String configured = prefs.getString(REPOSITORY, "").trim();
        if (configured.matches("[A-Za-z0-9-]{1,39}/[A-Za-z0-9._-]{1,100}")) return configured;
        return defaultRepository;
    }
    public String repositoryBranch() {
        String configured = prefs.getString("autosync_repository_branch", "").trim();
        if (!configured.isEmpty()) return configured;
        return defaultRepositoryBranch.isEmpty() ? "main" : defaultRepositoryBranch;
    }
    public String updateManifestUrl() { return prefs.getString(UPDATE_URL, defaultUpdateUrl); }
    /** Independent recovery feed hosted with the app source, not in the AutoUpdate stable feed. */
    public String emergencyUpdateManifestUrl() { return defaultEmergencyUpdateUrl; }

    private static String assetValue(Context context, String key) {
        try (InputStream input = context.getAssets().open("mobile-app.json");
             ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[4096];
            int count;
            while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
            JSONObject config = new JSONObject(output.toString("UTF-8"));
            String value = config.optString(key, "").trim();
            return value;
        } catch (Exception ignored) {
            return "";
        }
    }
    private static String assetSyncValue(Context context, String key) {
        try (InputStream input = context.getAssets().open("mobile-app.json");
             ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[4096]; int count;
            while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
            JSONObject config = new JSONObject(output.toString("UTF-8"));
            JSONObject sync = config.optJSONObject("sync");
            return sync == null ? "" : sync.optString(key, "").trim();
        } catch (Exception ignored) { return ""; }
    }
    private static String provisionValue(Context context, String expectedAppId, String key) {
        try (InputStream input = context.getAssets().open("autosync-provision.json");
             ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[4096];
            int count;
            while ((count = input.read(buffer)) != -1) output.write(buffer, 0, count);
            JSONObject config = new JSONObject(output.toString("UTF-8"));
            int schema = config.optInt("schema", 0);
            if (schema != 3 || !"github-repository".equals(config.optString("mode", "")) || !expectedAppId.equals(config.optString("app_id", ""))) return "";
            return config.optString(key, "").trim();
        } catch (Exception ignored) {
            return "";
        }
    }
    public String githubToken() {
        String value = prefs.getString(GITHUB_TOKEN, "");
        if (!value.isEmpty()) return decrypt(value);
        return "";
    }

    /** The encrypted preference slot is retained so existing installs keep their configured key. */
    public String geminiApiKey() { return decryptSetting(CLOVA_STUDIO_KEY); }
    /** Legacy alias for code/tests that still refer to the former assistant provider. */
    public String clovaStudioApiKey() { return geminiApiKey(); }
    public String naverApiKeyId() { return decryptSetting(NAVER_API_KEY_ID); }
    public String naverApiKey() { return decryptSetting(NAVER_API_KEY); }

    /** Returns the user-configurable values for an explicit portable backup. */
    public AppSettingsBackup.Settings exportableSettings() {
        return new AppSettingsBackup.Settings(repository(), repositoryBranch(), githubToken(),
                updateManifestUrl(), geminiApiKey(), naverApiKeyId(), naverApiKey());
    }

    /** True when this install already has settings, including settings written by older MA builds. */
    public boolean hasSavedUserSettings() {
        return prefs.getBoolean(SETTINGS_SAVED, false)
                || prefs.contains(REPOSITORY) || prefs.contains(GITHUB_TOKEN)
                || prefs.contains(LEGACY_TOKEN) || prefs.contains(ENCRYPTED_TOKEN)
                || prefs.contains(UPDATE_URL) || prefs.contains(CLOVA_STUDIO_KEY)
                || prefs.contains(NAVER_API_KEY_ID) || prefs.contains(NAVER_API_KEY)
                || prefs.contains("autosync_repository_branch");
    }

    /** Imports a portable backup while keeping credentials encrypted in app storage. */
    public void restoreSettings(AppSettingsBackup.Settings backup) {
        if (backup == null) throw new IllegalArgumentException("Settings backup is required.");
        save(backup.repository, backup.githubToken, backup.updateManifestUrl);
        if (!prefs.edit().putString("autosync_repository_branch",
                backup.branch == null ? "" : backup.branch.trim())
                .putBoolean(SETTINGS_SAVED, true).commit()) {
            throw new IllegalStateException("Could not persist the imported settings.");
        }
        saveAssistant(backup.geminiApiKey, backup.naverClientId, backup.naverClientSecret);
    }

    private String decryptSetting(String preference) {
        String value = prefs.getString(preference, "");
        return value.isEmpty() ? "" : decrypt(value);
    }

    /** Legacy getter retained for old call sites; local H255 tokens are no longer used. */
    public String autosyncToken() { return githubToken(); }

    public void save(String repository, String token, String updateManifestUrl) {
        String encrypted = token == null || token.isEmpty() ? "" : encrypt(token);
        boolean persisted = prefs.edit().putString(REPOSITORY, repository == null ? "" : repository.trim())
                .putString(GITHUB_TOKEN, encrypted)
                .putString(UPDATE_URL, updateManifestUrl == null ? "" : updateManifestUrl.trim())
                .putBoolean(SETTINGS_SAVED, true).commit();
        if (!persisted) throw new IllegalStateException("Could not persist MA settings.");
    }

    /** Stores MA service credentials encrypted with the app's Android Keystore key. */
    public void saveAssistant(String geminiApiKey, String naverApiKeyId, String naverApiKey) {
        String gemini = encryptSetting(geminiApiKey);
        String naverId = encryptSetting(naverApiKeyId);
        String naver = encryptSetting(naverApiKey);
        boolean persisted = prefs.edit().putString(CLOVA_STUDIO_KEY, gemini)
                .putString(NAVER_API_KEY_ID, naverId)
                .putString(NAVER_API_KEY, naver)
                .putBoolean(SETTINGS_SAVED, true).commit();
        if (!persisted) throw new IllegalStateException("Could not persist MA API settings.");
    }

    private String encryptSetting(String value) {
        return value == null || value.trim().isEmpty() ? "" : encrypt(value.trim());
    }

    public String pendingUpdatePath() { return prefs.getString("pending_update_path", ""); }
    public long pendingUpdateVersionCode() { return prefs.getLong("pending_update_version_code", 0L); }
    public String pendingUpdateVersionName() { return prefs.getString("pending_update_version_name", ""); }
    public String pendingUpdateMessage() { return prefs.getString("pending_update_message", ""); }
    public boolean pendingUpdateMandatory() { return prefs.getBoolean("pending_update_mandatory", false); }
    public boolean pendingUpdateInstallAttempted() { return prefs.getBoolean("pending_update_install_attempted", false); }
    public boolean pendingUpdateFallbackAttempted() { return prefs.getBoolean("pending_update_fallback_attempted", false); }
    public void markPendingUpdateFallbackAttempted() { prefs.edit().putBoolean("pending_update_fallback_attempted", true).apply(); }
    public boolean pendingUpdateAwaitingPermission() { return prefs.getBoolean("pending_update_awaiting_permission", false); }
    public int pendingUpdateInstallAttemptCount() { return prefs.getInt("pending_update_install_attempt_count", 0); }
    public long pendingUpdateInstallAttemptedAt() { return prefs.getLong("pending_update_install_attempted_at", 0L); }
    public int pendingUpdateInstallSessionId() { return prefs.getInt("pending_update_install_session_id", -1); }
    public boolean pendingUpdateInstallBlocked() { return prefs.getBoolean("pending_update_install_blocked", false); }
    public void setPendingUpdate(String path, long versionCode) { setPendingUpdate(path, versionCode, "", false); }
    public void setPendingUpdate(String path, long versionCode, String versionName, boolean mandatory) {
        setPendingUpdate(path, versionCode, versionName, mandatory, "");
    }
    public void setPendingUpdate(String path, long versionCode, String versionName, boolean mandatory, String message) {
        boolean persisted = prefs.edit().putString("pending_update_path", path).putLong("pending_update_version_code", versionCode)
                .putString("pending_update_version_name", versionName == null ? "" : versionName)
                .putString("pending_update_message", message == null ? "" : message)
                .putBoolean("pending_update_mandatory", mandatory)
                .putBoolean("pending_update_install_attempted", false)
                .putBoolean("pending_update_fallback_attempted", false)
                .putBoolean("pending_update_awaiting_permission", false)
                .putInt("pending_update_install_attempt_count", 0)
                .putLong("pending_update_install_attempted_at", 0L)
                .putInt("pending_update_install_session_id", -1)
                .putBoolean("pending_update_install_blocked", false).commit();
        if (!persisted) throw new IllegalStateException("Verified update recovery state could not be saved.");
    }
    public void markPendingUpdateInstallAttempted() { markPendingUpdateInstallAttempted(-1); }
    public void markPendingUpdateInstallAttempted(int sessionId) {
        SharedPreferences.Editor edit = prefs.edit().putBoolean("pending_update_install_attempted", true)
                .putLong("pending_update_install_attempted_at", System.currentTimeMillis())
                .putInt("pending_update_install_session_id", sessionId);
        if (!pendingUpdateInstallAttempted()) edit.putInt("pending_update_install_attempt_count",
                pendingUpdateInstallAttemptCount() + 1);
        edit.commit();
    }
    public void markPendingUpdateInstallFailure(boolean terminal) {
        prefs.edit().putBoolean("pending_update_install_attempted", true)
                .putLong("pending_update_install_attempted_at", System.currentTimeMillis())
                .putInt("pending_update_install_session_id", -1)
                .putBoolean("pending_update_install_blocked", terminal || pendingUpdateInstallBlocked()).apply();
    }
    public void resetPendingUpdateInstallAttempted() {
        prefs.edit().putBoolean("pending_update_install_attempted", false)
                .putBoolean("pending_update_fallback_attempted", false)
                .putLong("pending_update_install_attempted_at", 0L)
                .putInt("pending_update_install_session_id", -1).apply();
    }
    public void preparePendingUpdateInstallRetry() {
        prefs.edit().putBoolean("pending_update_install_attempted", false)
                .putBoolean("pending_update_fallback_attempted", false)
                .putLong("pending_update_install_attempted_at", 0L)
                .putInt("pending_update_install_session_id", -1).apply();
    }
    public void resetPendingUpdateInstallRetryBudget() {
        prefs.edit().putBoolean("pending_update_install_attempted", false)
                .putBoolean("pending_update_fallback_attempted", false)
                .putLong("pending_update_install_attempted_at", 0L)
                .putInt("pending_update_install_session_id", -1)
                .putInt("pending_update_install_attempt_count", 0)
                .putBoolean("pending_update_install_blocked", false).apply();
    }
    public void markPendingUpdateAwaitingPermission() {
        prefs.edit().putBoolean("pending_update_awaiting_permission", true).apply();
    }
    public void clearPendingUpdateAwaitingPermission() {
        prefs.edit().putBoolean("pending_update_awaiting_permission", false).apply();
    }
    public void clearPendingUpdate() {
        prefs.edit().remove("pending_update_path").remove("pending_update_version_code")
                .remove("pending_update_version_name").remove("pending_update_message").remove("pending_update_mandatory")
                .remove("pending_update_install_attempted").remove("pending_update_fallback_attempted")
                .remove("pending_update_awaiting_permission").remove("pending_update_install_attempt_count")
                .remove("pending_update_install_attempted_at").remove("pending_update_install_session_id")
                .remove("pending_update_install_blocked").apply();
    }

    private SecretKey key() throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        java.security.Key existing = store.getKey(keyAlias, null);
        if (existing instanceof SecretKey) return (SecretKey) existing;
        KeyGenerator generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore");
        generator.init(new KeyGenParameterSpec.Builder(keyAlias,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .setUserAuthenticationRequired(false)
                .build());
        return generator.generateKey();
    }

    private String encrypt(String plaintext) {
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, key());
            byte[] iv = cipher.getIV();
            byte[] body = cipher.doFinal(plaintext.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            ByteBuffer packed = ByteBuffer.allocate(4 + iv.length + body.length);
            packed.putInt(iv.length).put(iv).put(body);
            return Base64.encodeToString(packed.array(), Base64.NO_WRAP);
        } catch (Exception e) {
            throw new IllegalStateException("Could not encrypt the AutoSync credential", e);
        }
    }

    private String decrypt(String encoded) {
        try {
            byte[] packedBytes = Base64.decode(encoded, Base64.NO_WRAP);
            ByteBuffer packed = ByteBuffer.wrap(packedBytes);
            int ivLength = packed.getInt();
            if (ivLength < 12 || ivLength > 32 || packed.remaining() <= ivLength) throw new IllegalArgumentException("Invalid encrypted setting");
            byte[] iv = new byte[ivLength]; packed.get(iv);
            byte[] body = new byte[packed.remaining()]; packed.get(body);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(128, iv));
            return new String(cipher.doFinal(body), java.nio.charset.StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw new IllegalStateException("Could not decrypt the AutoSync credential; re-enter it in Settings", e);
        }
    }
}
