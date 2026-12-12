package com.siny.mobilebasic;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.os.SystemClock;
import android.os.Build;
import android.view.accessibility.AccessibilityNodeInfo;

import androidx.test.platform.app.InstrumentationRegistry;

import org.junit.Test;

/** The current MA home flow is text-first; voice-capture UI tests belong to the retired screen. */
public final class MainActivityProductFlowTest {
    @Test public void homeShowsTextSearchAndBrandWithoutMicrophoneControl() throws Exception {
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        var context = instrumentation.getTargetContext();
        var launch = new Intent(context, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        context.startActivity(launch);
        var ui = instrumentation.getUiAutomation();

        assertNotNull("MA brand should be visible", waitFor(ui, "MA", false, 5000));
        assertNotNull("English product name should be visible", waitFor(ui, "Mother’s Assistant", false, 3000));
        String versionName = context.getPackageManager().getPackageInfo(context.getPackageName(), 0).versionName;
        assertNotNull("installed version should be visible",
                waitFor(ui, "버전 " + versionName, false, 3000));
        AccessibilityNodeInfo placeField = waitFor(ui, "장소 검색어", true, 3000);
        assertNotNull("typed place query should be visible", placeField);
        if (Build.VERSION.SDK_INT >= 26) {
            assertTrue("Search hint should model a fully qualified area and place type",
                    placeField.getHintText() != null
                            && placeField.getHintText().toString().contains("부산 금정구 서동 피부과"));
        }
        assertNotNull("place search action should be visible", waitFor(ui, "장소 검색", false, 3000));
        assertNotNull("small taxi shortcut should be visible", waitFor(ui, "택시 호출", true, 3000));
        assertNull("text-first MA should not show the retired microphone control",
                find(ui.getRootInActiveWindow(), "말하기", false));
    }

    @Test public void missingNaverKeysOfferSettingsAndOriginalQueryMapSearch() throws Exception {
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        var context = instrumentation.getTargetContext();
        SharedPreferences preferences = context.getSharedPreferences("mobile_basic_settings", Activity.MODE_PRIVATE);
        String[] keys = {"ma_naver_api_key_id_gcm", "ma_naver_api_key_gcm"};
        String[] saved = new String[keys.length];
        boolean[] existed = new boolean[keys.length];
        for (int i = 0; i < keys.length; i++) {
            existed[i] = preferences.contains(keys[i]);
            saved[i] = preferences.getString(keys[i], null);
        }

        try {
            SharedPreferences.Editor clear = preferences.edit();
            for (String key : keys) clear.remove(key);
            assertTrue("test should isolate the missing-key case", clear.commit());

            context.startActivity(new Intent(context, MainActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP));
            var ui = instrumentation.getUiAutomation();
            AccessibilityNodeInfo input = waitFor(ui, "장소 검색어", true, 5000);
            assertNotNull("typed place field should be visible", input);
            Bundle text = new Bundle();
            text.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                    "부산 금정구 서동 피부과");
            assertTrue("should accept a Korean place query",
                    input.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, text));
            assertTrue("search button should be available",
                    waitFor(ui, "장소 검색", false, 3000)
                            .performAction(AccessibilityNodeInfo.ACTION_CLICK));

            assertNotNull("missing NAVER keys should produce a clear explanation",
                    waitFor(ui, "장소 검색을 완료하지 못했어요", false, 3000));
            assertNotNull("user should be able to open the original query in NAVER Maps",
                    waitFor(ui, "네이버 지도에서 검색", false, 3000));
            assertNotNull("user should be able to fix the NAVER API settings",
                    waitFor(ui, "API 설정", false, 3000));
            AccessibilityNodeInfo close = waitFor(ui, "닫기", false, 3000);
            if (close != null) close.performAction(AccessibilityNodeInfo.ACTION_CLICK);
        } finally {
            SharedPreferences.Editor restore = preferences.edit();
            for (int i = 0; i < keys.length; i++) {
                if (existed[i]) restore.putString(keys[i], saved[i]);
                else restore.remove(keys[i]);
            }
            assertTrue("test must restore encrypted NAVER settings", restore.commit());
        }
    }

    private static AccessibilityNodeInfo waitFor(android.app.UiAutomation ui,
                                                   String value, boolean description, long timeoutMillis) {
        long deadline = SystemClock.uptimeMillis() + timeoutMillis;
        do {
            AccessibilityNodeInfo found = find(ui.getRootInActiveWindow(), value, description);
            if (found != null) return found;
            SystemClock.sleep(100L);
        } while (SystemClock.uptimeMillis() < deadline);
        return null;
    }

    private static AccessibilityNodeInfo find(AccessibilityNodeInfo node, String value, boolean description) {
        if (node == null) return null;
        CharSequence actual = description ? node.getContentDescription() : node.getText();
        if (actual != null && (description ? value.contentEquals(actual) : actual.toString().contains(value))) return node;
        for (int i = 0; i < node.getChildCount(); i++) {
            AccessibilityNodeInfo found = find(node.getChild(i), value, description);
            if (found != null) return found;
        }
        return null;
    }
}
