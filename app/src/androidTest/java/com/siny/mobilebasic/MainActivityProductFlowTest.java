package com.siny.mobilebasic;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import android.app.Activity;
import android.Manifest;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;

import com.siny.mobilebasic.modules.SecureSettings;
import com.siny.mobilebasic.assistant.GeminiAssistantClient;

import org.junit.Test;
import org.junit.runner.RunWith;

import java.lang.reflect.Field;
import java.util.concurrent.atomic.AtomicReference;

@RunWith(AndroidJUnit4.class)
public final class MainActivityProductFlowTest {
    @Test public void homeRendersBrandVersionAndApprovedControlsAndMicPressOpensConfigurationWhenKeysAreMissing() throws Exception {
        android.app.Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
        SharedPreferences preferences = instrumentation.getTargetContext()
                .getSharedPreferences("mobile_basic_settings", Activity.MODE_PRIVATE);
        String[] credentialKeys = {
                "ma_clova_studio_api_key_gcm",
                "ma_naver_api_key_id_gcm",
                "ma_naver_api_key_gcm"
        };
        String[] savedValues = new String[credentialKeys.length];
        boolean[] hadSavedValues = new boolean[credentialKeys.length];
        for (int i = 0; i < credentialKeys.length; i++) {
            hadSavedValues[i] = preferences.contains(credentialKeys[i]);
            savedValues[i] = preferences.getString(credentialKeys[i], null);
        }
        Activity activity = null;
        try {
            SharedPreferences.Editor clear = preferences.edit();
            for (String key : credentialKeys) clear.remove(key);
            assertTrue("test must isolate configured credentials without losing them", clear.commit());

            Intent launch = instrumentation.getTargetContext().getPackageManager()
                    .getLaunchIntentForPackage("com.siny.apps.ma_3c44c3e1b8");
            assertNotNull("MA launch activity must be registered", launch);
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            activity = instrumentation.startActivitySync(launch);
            instrumentation.waitForIdleSync();

            TextView title = findText(activity.getWindow().getDecorView(), "MA");
            TextView subtitle = findText(activity.getWindow().getDecorView(), "Mother’s Assistant");
            String installedVersion = instrumentation.getTargetContext().getPackageManager()
                    .getPackageInfo(instrumentation.getTargetContext().getPackageName(), 0).versionName;
            TextView version = findText(activity.getWindow().getDecorView(), "버전 " + installedVersion);
            TextView microphone = findText(activity.getWindow().getDecorView(), "말하기");
            TextView taxi = findText(activity.getWindow().getDecorView(), "🚕");
            assertNotNull("MA brand should be visible", title);
            assertNotNull("assistant subtitle should be visible", subtitle);
            assertNotNull("installed version should be visible under the assistant subtitle", version);
            assertTrue("version label should follow the assistant subtitle", version.getTop() > subtitle.getTop());
            assertTrue("MA title should be lowered clear of the camera/status area", title.getTop() >= 24);
            assertNotNull("held microphone control should be visible", microphone);
            assertNotNull("small taxi shortcut should be visible", taxi);

            instrumentation.runOnMainSync(() -> {
                long downTime = SystemClock.uptimeMillis();
                MotionEvent down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN,
                        microphone.getWidth() / 2f, microphone.getHeight() / 2f, 0);
                microphone.dispatchTouchEvent(down);
                down.recycle();
            });
            instrumentation.waitForIdleSync();
            String status = conversationStatus(activity);
            assertTrue("pressing the microphone without API keys should enter setup instead of recording; status="
                            + status + ", savedCredentialFlags=" + preferences.contains(credentialKeys[0]) + "/"
                            + preferences.contains(credentialKeys[1]) + "/" + preferences.contains(credentialKeys[2]),
                    status.contains("NAVER API HUB 장소 검색 키를 입력해 주세요."));
        } finally {
            if (activity != null) activity.finish();
            SharedPreferences.Editor restore = preferences.edit();
            for (int i = 0; i < credentialKeys.length; i++) {
                if (hadSavedValues[i]) restore.putString(credentialKeys[i], savedValues[i]);
                else restore.remove(credentialKeys[i]);
            }
            assertTrue("test must restore the user's original encrypted credentials", restore.commit());
        }
    }

    @Test public void fingerUpEndsTheHeldMicSessionAndReturnsTheControlToReadyState() throws Exception {
        android.app.Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
        android.content.Context context = instrumentation.getTargetContext();
        SharedPreferences preferences = context.getSharedPreferences("mobile_basic_settings", Activity.MODE_PRIVATE);
        String[] credentialKeys = {
                "ma_clova_studio_api_key_gcm",
                "ma_naver_api_key_id_gcm",
                "ma_naver_api_key_gcm"
        };
        String[] savedValues = new String[credentialKeys.length];
        boolean[] hadSavedValues = new boolean[credentialKeys.length];
        for (int i = 0; i < credentialKeys.length; i++) {
            hadSavedValues[i] = preferences.contains(credentialKeys[i]);
            savedValues[i] = preferences.getString(credentialKeys[i], null);
        }
        instrumentation.getUiAutomation().grantRuntimePermission(context.getPackageName(),
                Manifest.permission.RECORD_AUDIO);
        Activity activity = null;
        try {
            new SecureSettings(context, AppIdentity.APP_ID)
                    .saveAssistant("fake-test-key", "fake-client-id", "fake-client-secret");
            Intent launch = context.getPackageManager().getLaunchIntentForPackage(context.getPackageName());
            assertNotNull("MA launch activity must be registered", launch);
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            activity = instrumentation.startActivitySync(launch);
            instrumentation.waitForIdleSync();

            TextView microphone = findText(activity.getWindow().getDecorView(), "말하기");
            assertNotNull("held microphone control should be visible", microphone);
            dispatchTouch(instrumentation, microphone, MotionEvent.ACTION_DOWN);
            SystemClock.sleep(700L); // A senior speaker keeps the button pressed for a full short phrase.
            instrumentation.waitForIdleSync();

            assertEquals("microphone should visibly enter its held-recording state", "듣는 중…",
                    microphone.getText().toString());
            String status = conversationStatus(activity);
            assertTrue("the held button should continue listening until finger-up; status=" + status,
                    status.contains("듣고 있어요") || status.contains("음성이 들어오고 있어요"));

            dispatchTouch(instrumentation, microphone, MotionEvent.ACTION_UP);
            instrumentation.waitForIdleSync();
            assertEquals("finger-up should leave the button ready for the next utterance", "말하기",
                    microphone.getText().toString());
            assertTrue("release should leave listening state and move to processing or a clear input error",
                    !conversationStatus(activity).contains("누른 채 가까이 말씀해 주세요."));

            waitForMicFinalization(activity, 3000L);
            dispatchTouch(instrumentation, microphone, MotionEvent.ACTION_DOWN);
            instrumentation.waitForIdleSync();
            assertEquals("a short or silent first press must not prevent the next attempt", "듣는 중…",
                    microphone.getText().toString());
            dispatchTouch(instrumentation, microphone, MotionEvent.ACTION_CANCEL);
            instrumentation.waitForIdleSync();
        } finally {
            if (activity != null) activity.finish();
            SharedPreferences.Editor restore = preferences.edit();
            for (int i = 0; i < credentialKeys.length; i++) {
                if (hadSavedValues[i]) restore.putString(credentialKeys[i], savedValues[i]);
                else restore.remove(credentialKeys[i]);
            }
            assertTrue("instrumentation must restore the original API settings", restore.commit());
        }
    }

    @Test public void aNewHeldPressCancelsASlowPreviousAiRequestAndStartsRecording() throws Exception {
        android.app.Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
        android.content.Context context = instrumentation.getTargetContext();
        SharedPreferences preferences = context.getSharedPreferences("mobile_basic_settings", Activity.MODE_PRIVATE);
        String[] credentialKeys = {
                "ma_clova_studio_api_key_gcm",
                "ma_naver_api_key_id_gcm",
                "ma_naver_api_key_gcm"
        };
        String[] savedValues = new String[credentialKeys.length];
        boolean[] hadSavedValues = new boolean[credentialKeys.length];
        for (int i = 0; i < credentialKeys.length; i++) {
            hadSavedValues[i] = preferences.contains(credentialKeys[i]);
            savedValues[i] = preferences.getString(credentialKeys[i], null);
        }
        instrumentation.getUiAutomation().grantRuntimePermission(context.getPackageName(),
                Manifest.permission.RECORD_AUDIO);
        Activity activity = null;
        try {
            new SecureSettings(context, AppIdentity.APP_ID)
                    .saveAssistant("fake-test-key", "fake-client-id", "fake-client-secret");
            Intent launch = context.getPackageManager().getLaunchIntentForPackage(context.getPackageName());
            assertNotNull("MA launch activity must be registered", launch);
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            activity = instrumentation.startActivitySync(launch);
            instrumentation.waitForIdleSync();

            Field activeClientField = MainActivity.class.getDeclaredField("activeAssistantClient");
            activeClientField.setAccessible(true);
            @SuppressWarnings("unchecked")
            AtomicReference<GeminiAssistantClient> activeClient =
                    (AtomicReference<GeminiAssistantClient>) activeClientField.get(activity);
            activeClient.set(new GeminiAssistantClient("simulated-slow-request"));

            TextView microphone = findText(activity.getWindow().getDecorView(), "말하기");
            assertNotNull("held microphone control should be visible", microphone);
            dispatchTouch(instrumentation, microphone, MotionEvent.ACTION_DOWN);
            instrumentation.waitForIdleSync();

            assertEquals("a slow previous AI response must not block a new held recording", "듣는 중…",
                    microphone.getText().toString());
            assertTrue("the newer request should show that it is listening",
                    conversationStatus(activity).contains("듣고 있어요"));

            dispatchTouch(instrumentation, microphone, MotionEvent.ACTION_CANCEL);
            instrumentation.waitForIdleSync();
            assertTrue("a system-cancelled touch must be treated as finger-up, not silently dropped",
                    !conversationStatus(activity).contains("음성 입력을 취소했어요."));
            assertTrue("the forced finger-up should leave the recording state",
                    !microphone.getText().toString().contains("듣는 중"));
        } finally {
            if (activity != null) activity.finish();
            SharedPreferences.Editor restore = preferences.edit();
            for (int i = 0; i < credentialKeys.length; i++) {
                if (hadSavedValues[i]) restore.putString(credentialKeys[i], savedValues[i]);
                else restore.remove(credentialKeys[i]);
            }
            assertTrue("instrumentation must restore the original API settings", restore.commit());
        }
    }

    @Test public void aQuickRetapDuringMicrophoneCleanupShowsFeedbackThenRecovers() throws Exception {
        android.app.Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
        android.content.Context context = instrumentation.getTargetContext();
        SharedPreferences preferences = context.getSharedPreferences("mobile_basic_settings", Activity.MODE_PRIVATE);
        String[] credentialKeys = {
                "ma_clova_studio_api_key_gcm",
                "ma_naver_api_key_id_gcm",
                "ma_naver_api_key_gcm"
        };
        String[] savedValues = new String[credentialKeys.length];
        boolean[] hadSavedValues = new boolean[credentialKeys.length];
        for (int i = 0; i < credentialKeys.length; i++) {
            hadSavedValues[i] = preferences.contains(credentialKeys[i]);
            savedValues[i] = preferences.getString(credentialKeys[i], null);
        }
        instrumentation.getUiAutomation().grantRuntimePermission(context.getPackageName(),
                Manifest.permission.RECORD_AUDIO);
        Activity activity = null;
        try {
            new SecureSettings(context, AppIdentity.APP_ID)
                    .saveAssistant("fake-test-key", "fake-client-id", "fake-client-secret");
            Intent launch = context.getPackageManager().getLaunchIntentForPackage(context.getPackageName());
            assertNotNull("MA launch activity must be registered", launch);
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            activity = instrumentation.startActivitySync(launch);
            instrumentation.waitForIdleSync();

            Field finalizingField = MainActivity.class.getDeclaredField("finishingRecording");
            finalizingField.setAccessible(true);
            java.util.concurrent.atomic.AtomicBoolean finalizing =
                    (java.util.concurrent.atomic.AtomicBoolean) finalizingField.get(activity);
            finalizing.set(true); // Simulate a second tap while a slow AudioRecord cleanup is still running.

            TextView microphone = findText(activity.getWindow().getDecorView(), "말하기");
            assertNotNull("held microphone control should be visible", microphone);
            dispatchTouch(instrumentation, microphone, MotionEvent.ACTION_DOWN);
            instrumentation.waitForIdleSync();
            assertEquals("a quick retap should explain that the microphone is still preparing", "준비 중…",
                    microphone.getText().toString());
            assertTrue("the user should get feedback instead of a silent ignored tap",
                    conversationStatus(activity).contains("마이크를 정리하고 있어요"));
            dispatchTouch(instrumentation, microphone, MotionEvent.ACTION_UP);

            finalizing.set(false);
            instrumentation.runOnMainSync(() -> microphone.setText("말하기"));
            dispatchTouch(instrumentation, microphone, MotionEvent.ACTION_DOWN);
            instrumentation.waitForIdleSync();
            assertEquals("the next press should recover as soon as cleanup finishes", "듣는 중…",
                    microphone.getText().toString());
            dispatchTouch(instrumentation, microphone, MotionEvent.ACTION_CANCEL);
            waitForMicFinalization(activity, 3000L);
        } finally {
            if (activity != null) activity.finish();
            SharedPreferences.Editor restore = preferences.edit();
            for (int i = 0; i < credentialKeys.length; i++) {
                if (hadSavedValues[i]) restore.putString(credentialKeys[i], savedValues[i]);
                else restore.remove(credentialKeys[i]);
            }
            assertTrue("instrumentation must restore the user's original API settings", restore.commit());
        }
    }

    @Test public void backgroundInterruptionDuringHoldReleasesTheMicForTheNextAttempt() throws Exception {
        android.app.Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
        android.content.Context context = instrumentation.getTargetContext();
        SharedPreferences preferences = context.getSharedPreferences("mobile_basic_settings", Activity.MODE_PRIVATE);
        String[] credentialKeys = {
                "ma_clova_studio_api_key_gcm",
                "ma_naver_api_key_id_gcm",
                "ma_naver_api_key_gcm"
        };
        String[] savedValues = new String[credentialKeys.length];
        boolean[] hadSavedValues = new boolean[credentialKeys.length];
        for (int i = 0; i < credentialKeys.length; i++) {
            hadSavedValues[i] = preferences.contains(credentialKeys[i]);
            savedValues[i] = preferences.getString(credentialKeys[i], null);
        }
        instrumentation.getUiAutomation().grantRuntimePermission(context.getPackageName(),
                Manifest.permission.RECORD_AUDIO);
        Activity activity = null;
        try {
            new SecureSettings(context, AppIdentity.APP_ID)
                    .saveAssistant("fake-test-key", "fake-client-id", "fake-client-secret");
            Intent launch = context.getPackageManager().getLaunchIntentForPackage(context.getPackageName());
            assertNotNull("MA launch activity must be registered", launch);
            launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            activity = instrumentation.startActivitySync(launch);
            instrumentation.waitForIdleSync();

            TextView microphone = findText(activity.getWindow().getDecorView(), "말하기");
            assertNotNull("held microphone control should be visible", microphone);
            dispatchTouch(instrumentation, microphone, MotionEvent.ACTION_DOWN);
            SystemClock.sleep(350L);
            Activity runningActivity = activity;
            instrumentation.runOnMainSync(() -> instrumentation.callActivityOnPause(runningActivity));
            waitForMicFinalization(activity, 3000L);
            assertEquals("leaving the app mid-utterance must release the hold control", "말하기",
                    microphone.getText().toString());

            instrumentation.runOnMainSync(() -> instrumentation.callActivityOnResume(runningActivity));
            instrumentation.waitForIdleSync();
            dispatchTouch(instrumentation, microphone, MotionEvent.ACTION_DOWN);
            instrumentation.waitForIdleSync();
            assertEquals("the user should be able to begin again after returning", "듣는 중…",
                    microphone.getText().toString());
            dispatchTouch(instrumentation, microphone, MotionEvent.ACTION_CANCEL);
            waitForMicFinalization(activity, 3000L);
        } finally {
            if (activity != null) activity.finish();
            SharedPreferences.Editor restore = preferences.edit();
            for (int i = 0; i < credentialKeys.length; i++) {
                if (hadSavedValues[i]) restore.putString(credentialKeys[i], savedValues[i]);
                else restore.remove(credentialKeys[i]);
            }
            assertTrue("instrumentation must restore the user's original API settings", restore.commit());
        }
    }

    private static void dispatchTouch(android.app.Instrumentation instrumentation, View view, int action) {
        instrumentation.runOnMainSync(() -> {
            long now = SystemClock.uptimeMillis();
            MotionEvent event = MotionEvent.obtain(now, now, action,
                    view.getWidth() / 2f, view.getHeight() / 2f, 0);
            view.dispatchTouchEvent(event);
            event.recycle();
        });
    }

    private static TextView findText(View view, String value) {
        if (view instanceof TextView && value.contentEquals(((TextView) view).getText()))
            return (TextView) view;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                TextView found = findText(group.getChildAt(i), value);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static String conversationStatus(Activity activity) {
        try {
            Field field = MainActivity.class.getDeclaredField("conversationStatus");
            field.setAccessible(true);
            TextView status = (TextView) field.get(activity);
            return status == null ? "" : status.getText().toString();
        } catch (ReflectiveOperationException e) {
            throw new AssertionError("conversation status should be available to the product flow test", e);
        }
    }

    private static void waitForMicFinalization(Activity activity, long timeoutMillis) throws Exception {
        Field field = MainActivity.class.getDeclaredField("finishingRecording");
        field.setAccessible(true);
        java.util.concurrent.atomic.AtomicBoolean finalizing =
                (java.util.concurrent.atomic.AtomicBoolean) field.get(activity);
        long deadline = SystemClock.uptimeMillis() + timeoutMillis;
        while (finalizing.get() && SystemClock.uptimeMillis() < deadline) SystemClock.sleep(25L);
        assertTrue("microphone cleanup should finish independently of a slow Gemini response", !finalizing.get());
    }
}
