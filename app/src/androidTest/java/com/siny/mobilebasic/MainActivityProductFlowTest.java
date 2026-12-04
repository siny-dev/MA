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

import org.junit.Test;
import org.junit.runner.RunWith;

import java.lang.reflect.Field;

@RunWith(AndroidJUnit4.class)
public final class MainActivityProductFlowTest {
    @Test public void homeRendersApprovedControlsAndMicPressOpensConfigurationWhenKeysAreMissing() {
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
            TextView microphone = findText(activity.getWindow().getDecorView(), "말하기");
            TextView taxi = findText(activity.getWindow().getDecorView(), "🚕");
            assertNotNull("MA brand should be visible", title);
            assertNotNull("assistant subtitle should be visible", subtitle);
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
            instrumentation.waitForIdleSync();

            assertEquals("microphone should visibly enter its held-recording state", "듣는 중…",
                    microphone.getText().toString());
            String status = conversationStatus(activity);
            assertTrue("held microphone should not look inactive; status=" + status,
                    status.contains("듣고 있어요") || status.contains("음성이 들어오고 있어요"));

            dispatchTouch(instrumentation, microphone, MotionEvent.ACTION_UP);
            instrumentation.waitForIdleSync();
            assertEquals("finger-up should leave the button ready for the next utterance", "말하기",
                    microphone.getText().toString());
            assertTrue("release should leave listening state and move to processing or a clear input error",
                    !conversationStatus(activity).contains("누른 채 가까이 말씀해 주세요."));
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
}
