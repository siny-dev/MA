package com.siny.mobilebasic.modules;

import android.app.job.JobParameters;
import android.app.job.JobService;

import com.siny.mobilebasic.AppIdentity;

public final class UpdateJobService extends JobService {
    private volatile Thread worker;

    @Override public boolean onStartJob(JobParameters params) {
        worker = new Thread(() -> {
            try {
                SecureSettings settings = new SecureSettings(this, AppIdentity.APP_ID);
                AutoUpdateModule updater = new AutoUpdateModule(this, settings);
                if (!settings.pendingUpdatePath().isEmpty()) {
                    boolean permissionReady = android.os.Build.VERSION.SDK_INT < 26
                            || getPackageManager().canRequestPackageInstalls();
                    if (settings.pendingUpdateAwaitingPermission() && !permissionReady) return;
                    if (settings.pendingUpdateAwaitingPermission()) {
                        settings.clearPendingUpdateAwaitingPermission();
                        settings.resetPendingUpdateInstallAttempted();
                    }
                    if (AutoUpdateModule.preparePendingInstallRetry(this, settings, System.currentTimeMillis())) {
                        updater.installPending(null);
                    }
                    return;
                }
                if (!shouldCheckRemoteUpdate(false, hasInternetConnection())) return;
                AutoUpdateModule.Result result = updater.checkAndDownload();
                if ("update-ready".equals(result.status)) updater.installPending(null);
            } finally {
                if (!Thread.currentThread().isInterrupted()) jobFinished(params, false);
            }
        }, "mobile-autoupdate-background");
        worker.setDaemon(true);
        worker.start();
        return true;
    }

    static boolean shouldCheckRemoteUpdate(boolean pendingUpdate, boolean networkAvailable) {
        return !pendingUpdate && networkAvailable;
    }

    private boolean hasInternetConnection() {
        android.net.ConnectivityManager manager =
                (android.net.ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
        if (manager == null) return false;
        android.net.Network active = manager.getActiveNetwork();
        if (active == null) return false;
        android.net.NetworkCapabilities capabilities = manager.getNetworkCapabilities(active);
        return capabilities != null && capabilities.hasCapability(
                android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET);
    }

    @Override public boolean onStopJob(JobParameters params) {
        Thread active = worker;
        if (active != null) active.interrupt();
        return true;
    }
}
