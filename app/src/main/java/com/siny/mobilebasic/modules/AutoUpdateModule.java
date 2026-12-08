package com.siny.mobilebasic.modules;

import android.app.Activity;
import android.app.ActivityOptions;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageInstaller;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.provider.Settings;

import com.siny.mobilebasic.AppIdentity;
import com.siny.mobilebasic.MainActivity;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.HashSet;
import java.util.Set;

/** Per-app Android updater. Android's package installer always remains the final signer and approval gate. */
public final class AutoUpdateModule {
    public static final int API_MAJOR = 1;
    public static final long FOREGROUND_INTERVAL_MS = 10L * 60L * 1000L;
    public static final long BACKGROUND_INTERVAL_MS = 15L * 60L * 1000L;
    private static final int MAX_MANIFEST_BYTES = 1024 * 1024;
    private static final long MAX_APK_BYTES = 256L * 1024L * 1024L;
    private static final int MAX_APK_DIGEST_ATTEMPTS = 2;
    private static final Object UPDATE_LOCK = new Object();
    private final Context context;
    private final SecureSettings settings;
    private final String emergencyUpdateManifestUrl;

    public AutoUpdateModule(Context context,SecureSettings settings){
        this(context,settings,(context.getApplicationInfo().flags&android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE)!=0
                ?"":settings.emergencyUpdateManifestUrl());
    }

    AutoUpdateModule(Context context,SecureSettings settings,String emergencyUpdateManifestUrl){
        this.context=context.getApplicationContext();
        this.settings=settings;
        this.emergencyUpdateManifestUrl=emergencyUpdateManifestUrl==null?"":emergencyUpdateManifestUrl.trim();
    }

    public Result checkAndDownload(){
        synchronized(UPDATE_LOCK){return checkAndDownloadLocked();}
    }

    public Result checkAvailableVersion(){
        synchronized(UPDATE_LOCK){return checkAvailableVersionLocked();}
    }

    private Result checkAvailableVersionLocked(){
        String manifestUrl=settings.updateManifestUrl().trim();
        try{
            Result recovery=checkEmergencyFeed(emergencyUpdateManifestUrl);
            if(recovery!=null)return recovery;
            if(manifestUrl.isEmpty())return new Result("not-configured","앱별 업데이트 manifest 주소가 설정되지 않았습니다.",0L);
            validateUrl(manifestUrl,isDebuggable());
            JSONObject manifest=new JSONObject(readUrl(manifestUrl,MAX_MANIFEST_BYTES));
            if(manifest.optLong("schema",-1L)!=1||!"android".equals(manifest.optString("platform"))
                    ||!AppIdentity.APP_ID.equals(manifest.optString("app_id"))
                    ||!context.getPackageName().equals(manifest.optString("package_name")))
                return new Result("blocked","업데이트 앱 식별자가 일치하지 않습니다.",0L);
            long installed=installedVersionCode();
            JSONObject emergency=manifest.optJSONObject("emergency_patch");
            if(emergency!=null&&emergency.optBoolean("enabled",false)){
                String emergencyName=emergency.optString("version","").trim();
                long emergencyCode=emergency.optLong("version_code",0L);
                String emergencyUrl=emergency.optString("apk_url","").trim();
                String emergencySha=emergency.optString("sha256","").toLowerCase(Locale.ROOT);
                if(!emergency.optBoolean("mandatory",false)||emergencyName.isEmpty()||emergencyCode<=0
                        ||!emergencySha.matches("[0-9a-f]{64}"))
                    return new Result("blocked","긴급패치 정보가 올바르지 않아 앱 보호를 위해 중단했습니다.",0L);
                validateUrl(emergencyUrl,isDebuggable());
                if(emergencyCode>installed)
                    return downloadAndPrepare(emergencyCode,emergencyName,emergencyUrl,emergencySha,"emergency",true,
                            safeEmergencyMessage(emergency.optString("message","")));
            }
            long version=manifest.getLong("version_code");
            String versionName=manifest.getString("version").trim();
            if(version<=0||versionName.isEmpty())return new Result("blocked","업데이트 버전 정보가 올바르지 않습니다.",0L);
            if(version<=installed){
                String installedName=installedVersionName();
                String comparison=compareInstalledVersionToFeed(installed,installedName,version,versionName);
                if("up-to-date".equals(comparison))return new Result(comparison,"최신 버전입니다.",version,versionName);
                if("feed-behind".equals(comparison))return new Result(comparison,
                        "업데이트 저장소 버전이 현재 설치 버전보다 낮습니다. 최신이라고 판정하지 않았습니다.",version,versionName);
                return new Result(comparison,
                        "설치 버전과 저장소의 versionCode는 같지만 버전명이 다릅니다. 업데이트 정보를 확인하세요.",version,versionName);
            }
            return new Result("update-available","새 버전을 사용할 수 있습니다.",version,versionName);
        }catch(Exception e){
            if(isDebuggable())android.util.Log.e("AutoUpdateDiag","Stable feed version check failed: "+e.getClass().getSimpleName()+" · "+safeMessage(e),e);
            return new Result("error",safeMessage(e),0L);
        }
    }

    private Result checkAndDownloadLocked(){
        String manifestUrl=settings.updateManifestUrl().trim();
        try{
            // Recovery is checked first from the app's independent repository. A broken or stale
            // AutoUpdate stable feed must not hide an explicitly published recovery package.
            Result recovery = checkEmergencyFeed(emergencyUpdateManifestUrl);
            if (recovery != null) return recovery;
            if(manifestUrl.isEmpty())return new Result("not-configured","앱별 업데이트 manifest 주소가 설정되지 않았습니다.",0L);
            validateUrl(manifestUrl,isDebuggable());
            JSONObject manifest=new JSONObject(readUrl(manifestUrl,MAX_MANIFEST_BYTES));
            if(manifest.optLong("schema",-1L)!=1||!"android".equals(manifest.optString("platform"))
                    ||!AppIdentity.APP_ID.equals(manifest.optString("app_id"))
                    ||!context.getPackageName().equals(manifest.optString("package_name")))
                return new Result("blocked","업데이트 앱 식별자가 일치하지 않습니다.",0L);
            long installed=installedVersionCode();
            JSONObject emergency=manifest.optJSONObject("emergency_patch");
            if(emergency!=null&&emergency.optBoolean("enabled",false)){
                String emergencyName=emergency.optString("version","").trim();
                long emergencyCode=emergency.optLong("version_code",0L);
                String emergencyUrl=emergency.optString("apk_url","").trim();
                String emergencySha=emergency.optString("sha256","").toLowerCase(Locale.ROOT);
                if(!emergency.optBoolean("mandatory",false)||emergencyName.isEmpty()||emergencyCode<=0
                        ||!emergencySha.matches("[0-9a-f]{64}"))
                    return new Result("blocked","긴급패치 정보가 올바르지 않아 앱 보호를 위해 중단했습니다.",0L);
                validateUrl(emergencyUrl,isDebuggable());
                if(emergencyCode>installed)
                    return downloadAndPrepare(emergencyCode,emergencyName,emergencyUrl,emergencySha,"emergency",true,
                            safeEmergencyMessage(emergency.optString("message","")));
            }
            long version=manifest.getLong("version_code");
            String versionName=manifest.getString("version").trim();
            String apkUrl=manifest.getString("apk_url").trim();
            String sha=manifest.getString("sha256").toLowerCase(Locale.ROOT);
            if(version<=0||versionName.isEmpty())return new Result("blocked","업데이트 버전 정보가 올바르지 않습니다.",0L);
            if(version<=installed){
                String installedName=installedVersionName();
                String comparison=compareInstalledVersionToFeed(installed,installedName,version,versionName);
                if("up-to-date".equals(comparison))return new Result(comparison,"최신 버전입니다.",version,versionName);
                if("feed-behind".equals(comparison))return new Result(comparison,
                        "업데이트 저장소 버전이 현재 설치 버전보다 낮습니다. 최신이라고 판정하지 않았습니다.",version,versionName);
                return new Result(comparison,
                        "설치 버전과 저장소의 versionCode는 같지만 버전명이 다릅니다. 업데이트 정보를 확인하세요.",version,versionName);
            }
            return downloadAndPrepare(version,versionName,apkUrl,sha,"update",false);
        }catch(Exception e){
            if (isDebuggable()) android.util.Log.e("AutoUpdateDiag", "Stable feed check failed: " + e.getClass().getSimpleName() + " · " + safeMessage(e), e);
            return new Result("error",safeMessage(e),0L);
        }
    }

    private Result checkEmergencyFeed(String emergencyUrl) {
        if (emergencyUrl == null || emergencyUrl.isEmpty()
                || emergencyUrl.equals(settings.updateManifestUrl().trim())) return null;
        final JSONObject feed;
        try {
            validateUrl(emergencyUrl, isDebuggable());
            feed = new JSONObject(readUrl(emergencyUrl, MAX_MANIFEST_BYTES));
        } catch (Exception unavailable) {
            // A missing recovery command is normal; continue with the regular update feed.
            return null;
        }
        final EmergencyPatch patch;
        try {
            patch = parseEmergencyPatch(feed, AppIdentity.APP_ID, context.getPackageName());
        } catch (IOException invalid) {
            return new Result("blocked", safeMessage(invalid), 0L);
        }
        if (patch == null) return null;
        try {
            validateUrl(patch.apkUrl, isDebuggable());
            if (patch.versionCode > installedVersionCode())
                return downloadAndPrepare(patch.versionCode, patch.versionName, patch.apkUrl,
                        patch.sha256, "emergency", true, safeEmergencyMessage(patch.message));
            return null;
        } catch (Exception invalid) {
            return new Result("blocked", safeMessage(invalid), 0L);
        }
    }

    static EmergencyPatch parseEmergencyPatch(JSONObject feed, String expectedAppId,
                                               String expectedPackageName) throws IOException {
        JSONObject patch = feed.optJSONObject("emergency_patch");
        if (patch == null || !patch.optBoolean("enabled", false)) return null;
        if (feed.optLong("schema", -1L) != 1L || !"android".equals(feed.optString("platform"))
                || !expectedAppId.equals(feed.optString("app_id"))
                || !expectedPackageName.equals(feed.optString("package_name")))
            throw new IOException("긴급패치 앱 식별자가 일치하지 않습니다.");
        String name = patch.optString("version", "").trim();
        long code = patch.optLong("version_code", 0L);
        String apk = patch.optString("apk_url", "").trim();
        String sha = patch.optString("sha256", "").toLowerCase(Locale.ROOT);
        if (!patch.optBoolean("mandatory", false) || name.isEmpty() || code <= 0
                || !sha.matches("[0-9a-f]{64}") || apk.isEmpty())
            throw new IOException("긴급패치 정보가 올바르지 않아 앱 보호를 위해 중단했습니다.");
        return new EmergencyPatch(name, code, apk, sha, patch.optString("message", ""));
    }

    static final class EmergencyPatch {
        final String versionName, apkUrl, sha256, message;
        final long versionCode;
        EmergencyPatch(String name, long code, String url, String digest, String note) {
            versionName=name; versionCode=code; apkUrl=url; sha256=digest; message=note;
        }
    }

    public RollbackCatalog getRollbackCatalog() throws Exception {
        String manifestUrl=settings.updateManifestUrl().trim();
        if(manifestUrl.isEmpty())throw new IOException("Update manifest is not configured");
        validateUrl(manifestUrl,isDebuggable());
        JSONObject manifest=new JSONObject(readUrl(manifestUrl,MAX_MANIFEST_BYTES));
        if(manifest.optLong("schema")!=1||!"android".equals(manifest.optString("platform"))
                ||!AppIdentity.APP_ID.equals(manifest.optString("app_id"))
                ||!context.getPackageName().equals(manifest.optString("package_name")))
            throw new IOException("Update manifest identity does not match this app");
        long stableCode=manifest.optLong("stable_source_version_code",manifest.optLong("version_code",0L));
        JSONArray items=manifest.optJSONArray("rollback_versions");
        java.util.ArrayList<RollbackVersion> versions=new java.util.ArrayList<>();
        if(items!=null){
            long installed=installedVersionCode();
            for(int i=0;i<items.length();i++){
                JSONObject item=items.optJSONObject(i);if(item==null)continue;
                String name=item.optString("version","").trim();
                long sourceCode=item.optLong("source_version_code",0L);
                long installCode=item.optLong("version_code",0L);
                String url=item.optString("apk_url","").trim();
                String digest=item.optString("sha256","").toLowerCase(Locale.ROOT);
                if(name.isEmpty()||sourceCode<0||installCode<=installed||!digest.matches("[0-9a-f]{64}"))continue;
                try{validateUrl(url,isDebuggable());}catch(RuntimeException invalid){continue;}
                versions.add(new RollbackVersion(name,sourceCode,installCode,url,digest,sourceCode==stableCode));
            }
        }
        versions.sort((a,b)->Long.compare(b.sourceVersionCode,a.sourceVersionCode));
        return new RollbackCatalog(manifest.optString("version",""),manifest.optLong("version_code",0L),versions);
    }

    public Result checkAndDownloadRollback(RollbackVersion version){
        synchronized(UPDATE_LOCK){
            if(version==null)return new Result("blocked","롤백할 버전을 확인할 수 없습니다.",0L);
            try{
                if(version.installVersionCode<=installedVersionCode())
                    return new Result("blocked","현재 버전보다 높은 롤백 설치 파일이 필요합니다.",version.installVersionCode,version.versionName);
                validateUrl(version.apkUrl,isDebuggable());
                return downloadAndPrepare(version.installVersionCode,version.versionName,version.apkUrl,
                        version.sha256,"rollback",false);
            }catch(Exception e){return new Result("error",safeMessage(e),version.installVersionCode,version.versionName);}
        }
    }

    private Result downloadAndPrepare(long version,String versionName,String apkUrl,String sha,String prefix,boolean mandatory) throws Exception {
        return downloadAndPrepare(version,versionName,apkUrl,sha,prefix,mandatory,"");
    }

    private Result downloadAndPrepare(long version,String versionName,String apkUrl,String sha,String prefix,
                                     boolean mandatory,String displayMessage) throws Exception {
        if(!sha.matches("[0-9a-f]{64}"))return new Result("blocked","업데이트 SHA-256 형식이 올바르지 않습니다.",version,versionName);
        validateUrl(apkUrl,isDebuggable());
        File directory=new File(context.getNoBackupFilesDir(),"autoupdate/"+AppIdentity.APP_ID);
        if(!directory.exists()&&!directory.mkdirs())return new Result("error","업데이트 임시 폴더를 만들지 못했습니다.",version,versionName);
        File target=new File(directory,prefix+"-"+version+".apk");
        File temporary=new File(directory,prefix+"-"+version+".part");
        try{
            boolean digestMatched=false;
            for(int attempt=0;attempt<MAX_APK_DIGEST_ATTEMPTS;attempt++){
                if(temporary.exists()&&!temporary.delete())throw new IOException("Could not remove the previous partial update package");
                String requestUrl=cacheBustedGithubAssetUrl(apkUrl,System.currentTimeMillis()+attempt);
                download(requestUrl,temporary);
                if(temporary.length()<=0||temporary.length()>MAX_APK_BYTES)throw new IOException("Update package size is outside the allowed range");
                if(sha256(temporary).equals(sha)){
                    digestMatched=true;
                    break;
                }
                if(isDebuggable())android.util.Log.w("AutoUpdateDiag","Downloaded APK SHA-256 did not match on attempt "+(attempt+1)+"/"+MAX_APK_DIGEST_ATTEMPTS);
            }
            if(!digestMatched)throw new SecurityException("Update package SHA-256 does not match the manifest after a fresh download retry");
            verifyApk(temporary,version);
            replaceAtomically(temporary,target);
            settings.setPendingUpdate(target.getAbsolutePath(),version,versionName,mandatory,displayMessage);
            String message="emergency".equals(prefix)?"긴급패치 파일을 확인했습니다.":"rollback".equals(prefix)
                    ?"롤백 버전 파일을 확인했습니다.":"새 버전 파일을 확인했습니다.";
            return new Result("update-ready",message,version,versionName,mandatory);
        }catch(Exception e){if(temporary.exists())temporary.delete();throw e;}
    }

    private static void replaceAtomically(File source,File target) throws IOException{
        try{Files.move(source.toPath(),target.toPath(),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);}
        catch(AtomicMoveNotSupportedException e){Files.move(source.toPath(),target.toPath(),StandardCopyOption.REPLACE_EXISTING);}
    }

    public Result installPending(Activity activity){
        synchronized(UPDATE_LOCK){return installPendingLocked(activity);}
    }

    public void clearPendingUpdateAfterSuccess(){
        synchronized(UPDATE_LOCK){
            String path=settings.pendingUpdatePath();
            if(!path.isEmpty()){
                try{File apk=new File(path).getCanonicalFile();File allowedRoot=new File(context.getNoBackupFilesDir(),"autoupdate/"+AppIdentity.APP_ID).getCanonicalFile();
                    if(allowedRoot.equals(apk.getParentFile())&&apk.isFile())apk.delete();
                }catch(IOException ignored){}
            }
            settings.clearPendingUpdate();
        }
    }

    private Result installPendingLocked(Activity activity){
        String path=settings.pendingUpdatePath();
        if(path.isEmpty())return new Result("no-update","적용할 업데이트가 없습니다.",0L);
        try{
            File apk=new File(path).getCanonicalFile();
            File allowedRoot=new File(context.getNoBackupFilesDir(),"autoupdate/"+AppIdentity.APP_ID).getCanonicalFile();
            if(!allowedRoot.equals(apk.getParentFile())||!apk.isFile()||apk.length()<=0||apk.length()>MAX_APK_BYTES)throw new IOException("Verified update package is unavailable");
            if(Build.VERSION.SDK_INT>=26&&!context.getPackageManager().canRequestPackageInstalls()){
                settings.markPendingUpdateAwaitingPermission();
                return new Result("needs-permission","Android가 자동 업데이트 설치 권한을 허용하지 않아 적용을 대기합니다.",settings.pendingUpdateVersionCode());
            }
            PackageInstaller installer=context.getPackageManager().getPackageInstaller();
            PackageInstaller.SessionParams params=new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
            params.setAppPackageName(context.getPackageName());params.setSize(apk.length());
            configureUserActionRequirement(params);
            int sessionId=-1;
            try{
                sessionId=installer.createSession(params);
                // Persist the session before writing/committing so a process death cannot create duplicate installs.
                settings.markPendingUpdateInstallAttempted(sessionId);
                try(PackageInstaller.Session session=installer.openSession(sessionId)){
                    try(FileInputStream input=new FileInputStream(apk);OutputStream output=session.openWrite("mobile-update.apk",0,apk.length())){
                        byte[] buffer=new byte[64*1024];int n;while((n=input.read(buffer))!=-1)output.write(buffer,0,n);session.fsync(output);
                    }
                    PendingIntent callback;
                    if (Build.VERSION.SDK_INT >= 35) {
                        // Android 15+ requires both the PI creator and sender to explicitly
                        // delegate BAL privileges. The receiver forwards PackageInstaller's
                        // completion while keeping the app's launch request under MA's control.
                        Intent launchIntent=new Intent(context,MainActivity.class)
                                .setAction(UpdateStatusActivity.ACTION_INSTALL_RESULT)
                                .putExtra(PackageInstaller.EXTRA_SESSION_ID,sessionId)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK
                                        | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
                        int launchFlags=PendingIntent.FLAG_CANCEL_CURRENT;
                        if(Build.VERSION.SDK_INT>=31)launchFlags|=PendingIntent.FLAG_MUTABLE;
                        ActivityOptions launchCreatorOptions=installerCallbackActivityOptions();
                        PendingIntent launchRequest=PendingIntent.getActivity(context,sessionId,launchIntent,
                                launchFlags,launchCreatorOptions.toBundle());
                        Intent resultIntent=new Intent(context,UpdateInstallResultReceiver.class)
                                .setAction(UpdateStatusActivity.ACTION_INSTALL_RESULT)
                                .putExtra(PackageInstaller.EXTRA_SESSION_ID,sessionId)
                                .putExtra(UpdateInstallResultReceiver.EXTRA_LAUNCH_REQUEST,launchRequest);
                        int flags=PendingIntent.FLAG_CANCEL_CURRENT;
                        if(Build.VERSION.SDK_INT>=31)flags|=PendingIntent.FLAG_MUTABLE;
                        callback=PendingIntent.getBroadcast(context,sessionId,resultIntent,flags);
                    } else {
                        // Android 14 and earlier cannot honor the Android 15 creator opt-in.
                        // Keep their original system-to-Activity callback path; the transparent
                        // callback then verifies the installed package and opens MA in foreground.
                        Intent callbackIntent=new Intent(context,UpdateStatusActivity.class)
                                .setAction(UpdateStatusActivity.ACTION_INSTALL_RESULT)
                                .putExtra(PackageInstaller.EXTRA_SESSION_ID,sessionId)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK
                                        | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
                        int flags=PendingIntent.FLAG_CANCEL_CURRENT;
                        if(Build.VERSION.SDK_INT>=31)flags|=PendingIntent.FLAG_MUTABLE;
                        callback=PendingIntent.getActivity(context,sessionId,callbackIntent,flags);
                    }
                    // PackageInstaller refuses commit while any write stream remains open.
                    session.commit(callback.getIntentSender());
                }
            }catch(Exception installFailure){
                if(sessionId>=0){
                    try{installer.abandonSession(sessionId);}catch(Exception abandonFailure){installFailure.addSuppressed(abandonFailure);}
                }
                android.util.Log.e("AutoUpdateInstall", "Silent package install session failed; no installer UI will be opened", installFailure);
                settings.markPendingUpdateInstallFailure(false);
                return new Result("error","Android가 자동 업데이트를 적용하지 못했습니다. 설치 화면은 열지 않았습니다.",settings.pendingUpdateVersionCode());
            }
            return new Result("install-started","Android에 자동 업데이트 적용을 요청했습니다.",settings.pendingUpdateVersionCode());
        }catch(Exception e){
            android.util.Log.e("AutoUpdateInstall", "PackageInstaller rejected staged update", e);
            String message=e instanceof SecurityException
                    ? "Android 설치기가 업데이트 적용을 거부했습니다. 업데이트 확인을 다시 시도해 주세요."
                    : "Android 설치 단계에서 업데이트를 적용하지 못했습니다. 최신 버전을 다시 확인하세요.";
            return new Result("error",message,settings.pendingUpdateVersionCode());
        }
    }

    /**
     * PackageInstaller sends this activity PendingIntent after committing an app update,
     * when MA's process has been stopped. Apps targeting Android 15 must explicitly
     * delegate background-launch privileges to the PendingIntent sender or Android may
     * install the package without reopening MA.
     */
    static ActivityOptions installerCallbackActivityOptions() {
        // Creator-side BAL delegation was introduced in Android 15 (API 35).
        // Android 14 ignores that opt-in, so preserve its legacy PendingIntent behavior.
        if (Build.VERSION.SDK_INT < 35) return null;
        ActivityOptions options = ActivityOptions.makeBasic();
        options.setPendingIntentCreatorBackgroundActivityStartMode(
                installerCallbackActivityStartMode(Build.VERSION.SDK_INT));
        return options;
    }

    static ActivityOptions installerCallbackSenderActivityOptions() {
        if (Build.VERSION.SDK_INT < 34) return null;
        ActivityOptions options = ActivityOptions.makeBasic();
        options.setPendingIntentBackgroundActivityStartMode(
                installerCallbackActivityStartMode(Build.VERSION.SDK_INT));
        return options;
    }

    static int installerCallbackActivityStartMode(int sdkInt) {
        if (sdkInt >= 36) {
            // Android 16 deprecated ALLOWED. PackageInstaller is a privileged system sender,
            // so explicitly grant the callback the mode that permits its foreground handoff.
            return ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOW_ALWAYS;
        }
        if (sdkInt >= 34) return ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED;
        return ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_SYSTEM_DEFINED;
    }

    static int userActionRequirement(int sdkInt) {
        // Request an eligible self-update without an app-level confirmation. Android checks
        // the manifest declaration, installer state, target SDK, and update ownership itself.
        // Treating UPDATE_PACKAGES_WITHOUT_USER_ACTION as a runtime grant incorrectly skipped
        // this request and made PackageInstaller fall back to its confirmation screen.
        return sdkInt < 31 ? -1 : PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED;
    }

    private static void configureUserActionRequirement(PackageInstaller.SessionParams params) {
        int requirement = userActionRequirement(Build.VERSION.SDK_INT);
        if (requirement < 0) return;
        try {
            params.setRequireUserAction(requirement);
        } catch (SecurityException denied) {
            // Do not downgrade to an interactive installer path. Android will return a status
            // callback if this device does not permit a silent self-update.
            throw denied;
        }
    }

    public static Intent createInstallPermissionSettingsIntent(Context context) {
        return new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES)
                .setData(Uri.parse("package:" + context.getPackageName()));
    }

    static final long PENDING_INSTALL_RETRY_BASE_DELAY_MS = 10L * 60L * 1000L;
    static final long PENDING_INSTALL_RETRY_MAX_DELAY_MS = 6L * 60L * 60L * 1000L;

    static long pendingInstallRetryDelayMs(int attemptCount) {
        if (attemptCount <= 1) return PENDING_INSTALL_RETRY_BASE_DELAY_MS;
        int shift = Math.min(attemptCount - 1, 10);
        long delay;
        try {
            delay = Math.multiplyExact(PENDING_INSTALL_RETRY_BASE_DELAY_MS, 1L << shift);
        } catch (ArithmeticException overflow) {
            delay = PENDING_INSTALL_RETRY_MAX_DELAY_MS;
        }
        return Math.min(delay, PENDING_INSTALL_RETRY_MAX_DELAY_MS);
    }

    static boolean shouldRetryPendingInstall(boolean attempted, long attemptedAt, int attemptCount,
                                             boolean blocked, boolean awaitingPermission,
                                             boolean activeSession, long now) {
        if (blocked || awaitingPermission || activeSession) return false;
        if (!attempted) return true;
        // Legacy installs persisted an attempted flag without a timestamp. Do not strand
        // a verified package just because the old retry bookkeeping is incomplete.
        if (attemptedAt <= 0L) return true;
        if (now < attemptedAt) return true;
        return now - attemptedAt >= pendingInstallRetryDelayMs(Math.max(1, attemptCount));
    }

    public static boolean shouldRetryPendingInstall(Context context, SecureSettings settings, long now) {
        boolean active = hasActivePendingInstallSession(context, settings.pendingUpdateInstallSessionId());
        return shouldRetryPendingInstall(settings.pendingUpdateInstallAttempted(),
                settings.pendingUpdateInstallAttemptedAt(), settings.pendingUpdateInstallAttemptCount(),
                settings.pendingUpdateInstallBlocked(), settings.pendingUpdateAwaitingPermission(), active, now);
    }

    public static boolean preparePendingInstallRetry(Context context, SecureSettings settings, long now) {
        if (!shouldRetryPendingInstall(context, settings, now)) return false;
        abandonInactivePendingInstallSession(context, settings.pendingUpdateInstallSessionId());
        settings.preparePendingUpdateInstallRetry();
        return true;
    }

    static void abandonInactivePendingInstallSession(Context context, int sessionId) {
        if (sessionId < 0) return;
        PackageInstaller installer = context.getPackageManager().getPackageInstaller();
        try {
            for (PackageInstaller.SessionInfo session : installer.getMySessions()) {
                if (session.getSessionId() != sessionId) continue;
                if (session.isActive()) return;
                installer.abandonSession(sessionId);
                return;
            }
        } catch (RuntimeException failure) {
            android.util.Log.w("AutoUpdateInstall", "Could not clean up a stale installer session", failure);
        }
    }

    static boolean hasActivePendingInstallSession(Context context, int sessionId) {
        if (sessionId < 0) return false;
        try {
            for (PackageInstaller.SessionInfo session : context.getPackageManager().getPackageInstaller().getMySessions()) {
                if (session.getSessionId() == sessionId && session.isActive()) return true;
            }
        } catch (RuntimeException failure) {
            android.util.Log.w("AutoUpdateInstall", "Could not inspect pending installer session", failure);
        }
        return false;
    }

    public static boolean isSecureUrl(String value,boolean debugBuild){
        try{validateUrl(value,debugBuild);return true;}catch(RuntimeException e){return false;}
    }

    public static boolean pendingUpdateAlreadyInstalled(long installedVersion,long pendingVersion){
        return pendingVersion>0&&installedVersion>=pendingVersion;
    }

    private long installedVersionCode() throws PackageManager.NameNotFoundException{
        PackageInfo info=context.getPackageManager().getPackageInfo(context.getPackageName(),0);
        return Build.VERSION.SDK_INT>=28?info.getLongVersionCode():info.versionCode;
    }

    private String installedVersionName() throws PackageManager.NameNotFoundException{
        PackageInfo info=context.getPackageManager().getPackageInfo(context.getPackageName(),0);
        return info.versionName==null?"":info.versionName.trim();
    }

    public static String compareInstalledVersionToFeed(long installedCode,String installedName,
                                                       long feedCode,String feedName){
        if(feedCode>installedCode)return "update-available";
        if(feedCode<installedCode)return "feed-behind";
        String installed=installedName==null?"":installedName.trim();
        String published=feedName==null?"":feedName.trim();
        return installed.equals(published)?"up-to-date":"version-name-mismatch";
    }

    private void verifyApk(File file,long expectedVersion) throws Exception{
        PackageManager pm=context.getPackageManager();
        int flags=Build.VERSION.SDK_INT>=28?PackageManager.GET_SIGNING_CERTIFICATES:PackageManager.GET_SIGNATURES;
        PackageInfo candidate=pm.getPackageArchiveInfo(file.getAbsolutePath(),flags);
        PackageInfo installed=pm.getPackageInfo(context.getPackageName(),flags);
        if(candidate==null||!context.getPackageName().equals(candidate.packageName))throw new SecurityException("APK package name does not match this app");
        long candidateVersion=Build.VERSION.SDK_INT>=28?candidate.getLongVersionCode():candidate.versionCode;
        if(candidateVersion!=expectedVersion||candidateVersion<=installedVersionCode())throw new SecurityException("APK version code is invalid");
        if(Build.VERSION.SDK_INT>=28){
            if(candidate.signingInfo==null||installed.signingInfo==null||!sameSigners(candidate.signingInfo.getApkContentsSigners(),installed.signingInfo.getApkContentsSigners()))throw new SecurityException("APK signing certificate does not match the installed app");
        }else if(candidate.signatures==null||installed.signatures==null||!sameSigners(candidate.signatures,installed.signatures))throw new SecurityException("APK signing certificate does not match the installed app");
    }

    private static boolean sameSigners(android.content.pm.Signature[] a,android.content.pm.Signature[] b){
        if(a.length==0||a.length!=b.length)return false;
        outer:for(android.content.pm.Signature left:a){for(android.content.pm.Signature right:b)if(MessageDigest.isEqual(left.toByteArray(),right.toByteArray()))continue outer;return false;}return true;
    }

    private String readUrl(String url,int maximum) throws IOException{
        HttpURLConnection connection=openFollowingRedirects(cacheBustedManifestUrl(url,System.currentTimeMillis()),"application/json");
        try{int code=connection.getResponseCode();if(code!=200)throw new IOException("Manifest server returned HTTP "+code);return readLimited(connection.getInputStream(),maximum);}finally{connection.disconnect();}
    }

    private void download(String url,File target) throws IOException{
        HttpURLConnection connection=openFollowingRedirects(url,"application/vnd.android.package-archive, application/octet-stream");
        try{int code=connection.getResponseCode();if(code!=200)throw new IOException("Update server returned HTTP "+code);long declared=connection.getContentLengthLong();if(declared>MAX_APK_BYTES)throw new IOException("Update package exceeds size limit");try(InputStream in=connection.getInputStream();OutputStream out=Files.newOutputStream(target.toPath())){byte[] buffer=new byte[64*1024];int n;long total=0;while((n=in.read(buffer))!=-1){total+=n;if(total>MAX_APK_BYTES)throw new IOException("Update package exceeds size limit");out.write(buffer,0,n);}}}finally{connection.disconnect();}
    }

    public static String cacheBustedManifestUrl(String value,long nonce){
        if(value==null||value.trim().isEmpty())throw new IllegalArgumentException("Update manifest URL is empty.");
        return value+(value.contains("?")?"&":"?")+"_ma_refresh="+nonce;
    }

    static String cacheBustedGithubAssetUrl(String value,long nonce){
        if(value==null||value.trim().isEmpty())throw new IllegalArgumentException("Update APK URL is empty.");
        try{
            URI uri=URI.create(value);
            String path=uri.getPath()==null?"":uri.getPath();
            String[] segments=path.split("/");
            boolean githubReleaseAsset="github.com".equalsIgnoreCase(uri.getHost())
                    &&segments.length>=6&&"releases".equals(segments[3])&&"download".equals(segments[4]);
            if(!githubReleaseAsset)return value;
            return value+(value.contains("?")?"&":"?")+"_ma_refresh="+nonce;
        }catch(RuntimeException invalid){return value;}
    }

    private HttpURLConnection openFollowingRedirects(String value,String accept) throws IOException{
        String current=value;Set<String> visited=new HashSet<>();
        for(int redirects=0;redirects<=5;redirects++){
            validateUrl(current,isDebuggable());
            if(!visited.add(current))throw new IOException("Update URL redirect loop detected");
            HttpURLConnection connection=null;
            try{
                connection=(HttpURLConnection)new URL(current).openConnection();
                connection.setRequestMethod("GET");connection.setRequestProperty("Accept",accept);
                connection.setUseCaches(false);connection.setRequestProperty("Cache-Control","no-cache, no-store, max-age=0");connection.setRequestProperty("Pragma","no-cache");
                connection.setConnectTimeout(6000);connection.setReadTimeout(12000);connection.setInstanceFollowRedirects(false);
                int code=connection.getResponseCode();
                if(code==301||code==302||code==303||code==307||code==308){
                    String location=connection.getHeaderField("Location");
                    if(location==null||location.trim().isEmpty())throw new IOException("Update redirect has no destination");
                    if(redirects==5)throw new IOException("Update URL redirected too many times");
                    URI source=URI.create(current),destination=source.resolve(location).normalize();
                    String next=destination.toASCIIString();
                    if("https".equalsIgnoreCase(source.getScheme())&& !"https".equalsIgnoreCase(destination.getScheme()))
                        throw new IOException("Update redirect attempted to leave HTTPS");
                    if(!isAllowedRedirect(current,next,isDebuggable()))throw new IOException("Update redirect destination is not allowed");
                    connection.disconnect();connection=null;current=next;continue;
                }
                return connection;
            }catch(IOException|RuntimeException e){
                if(connection!=null)connection.disconnect();
                if(e instanceof IOException)throw(IOException)e;
                throw new IOException("Update redirect URL is invalid",e);
            }
        }
        throw new IOException("Update URL redirected too many times");
    }

    public static boolean isAllowedRedirect(String from,String to,boolean debugBuild){
        try{
            validateUrl(from,debugBuild);validateUrl(to,debugBuild);
            URI source=URI.create(from),destination=URI.create(to);
            return !"https".equalsIgnoreCase(source.getScheme())||"https".equalsIgnoreCase(destination.getScheme());
        }catch(RuntimeException e){return false;}
    }

    private boolean isDebuggable(){return(context.getApplicationInfo().flags&android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE)!=0;}

    private static void validateUrl(String value,boolean debugBuild){
        URI uri=URI.create(value);String scheme=uri.getScheme(),host=uri.getHost();
        if(host==null||uri.getUserInfo()!=null||uri.getFragment()!=null)throw new IllegalArgumentException("Update URLs must not embed credentials or a fragment.");
        if("https".equalsIgnoreCase(scheme))return;
        boolean local="localhost".equalsIgnoreCase(host)||"127.0.0.1".equals(host)||"::1".equals(host)||(debugBuild&&"10.0.2.2".equals(host));
        if(!"http".equalsIgnoreCase(scheme)||!local)throw new IllegalArgumentException("Updates require trusted HTTPS outside local debug tests.");
    }

    private static String readLimited(InputStream input,int maximum) throws IOException{try(InputStream in=input;ByteArrayOutputStream out=new ByteArrayOutputStream()){byte[] b=new byte[8192];int n,total=0;while((n=in.read(b))!=-1){total+=n;if(total>maximum)throw new IOException("Update manifest is too large");out.write(b,0,n);}return out.toString(StandardCharsets.UTF_8.name());}}
    private static String sha256(File file) throws Exception{MessageDigest digest=MessageDigest.getInstance("SHA-256");try(InputStream in=new FileInputStream(file)){byte[] b=new byte[64*1024];int n;while((n=in.read(b))!=-1)digest.update(b,0,n);}StringBuilder hex=new StringBuilder();for(byte x:digest.digest())hex.append(String.format(Locale.ROOT,"%02x",x&0xff));return hex.toString();}
    public static String safeMessage(Exception e){
        String detail=e.getMessage()==null?"":e.getMessage().toLowerCase(Locale.ROOT);
        if(detail.contains("sha-256"))return "내려받은 APK의 SHA-256이 업데이트 manifest와 다릅니다.";
        if(detail.contains("package name"))return "APK 패키지명이 현재 설치된 앱과 다릅니다.";
        if(detail.contains("version code"))return "APK versionCode가 업데이트 manifest와 다릅니다.";
        if(detail.contains("signing certificate")||detail.contains("certificate does not match"))
            return "업데이트 APK의 서명 인증서가 현재 설치된 MA와 다릅니다. 기존 앱 보호를 위해 설치를 중단했습니다.";
        if(detail.contains("manifest server returned http 404"))return "GitHub에서 업데이트 manifest를 찾지 못했습니다 (HTTP 404).";
        if(detail.contains("update server returned http 404"))return "GitHub 릴리스에서 APK 파일을 찾지 못했습니다 (HTTP 404).";
        if(detail.contains("redirect"))return "업데이트 주소가 안전하지 않은 리디렉션을 반환했습니다.";
        if(e instanceof SecurityException)return "업데이트 보안 검사가 실패했습니다. 파일 무결성 오류로 확인되지는 않았습니다.";
        if(e instanceof IOException)return "업데이트 서버 접속 또는 파일 다운로드에 실패했습니다.";
        return "업데이트 manifest 주소나 형식을 확인하세요.";
    }

    private static String safeEmergencyMessage(String message){
        if(message==null)return "";
        String safe=message.replaceAll("[\\p{Cntrl}]"," ").replaceAll("\\s+"," ").trim();
        return safe.length()>200?safe.substring(0,200):safe;
    }

    public static final class Result{public final String status,message,versionName;public final long versionCode;public final boolean mandatory;Result(String s,String m,long v){this(s,m,v,"");}Result(String s,String m,long v,String name){this(s,m,v,name,false);}Result(String s,String m,long v,String name,boolean required){status=s;message=m;versionCode=v;versionName=name==null?"":name;mandatory=required;}}
    public static final class RollbackCatalog {
        public final String stableVersion; public final long stableVersionCode; public final java.util.List<RollbackVersion> versions;
        RollbackCatalog(String name,long code,java.util.List<RollbackVersion> items){stableVersion=name;stableVersionCode=code;versions=java.util.Collections.unmodifiableList(items);}
    }
    public static final class RollbackVersion {
        public final String versionName,apkUrl,sha256; public final long sourceVersionCode,installVersionCode; public final boolean stable;
        RollbackVersion(String name,long sourceCode,long installCode,String url,String digest,boolean isStable){versionName=name;sourceVersionCode=sourceCode;installVersionCode=installCode;apkUrl=url;sha256=digest;stable=isStable;}
    }
}
