package com.siny.mobilebasic;

import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;
import android.app.UiAutomation;
import android.content.Intent;
import android.os.Bundle;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import androidx.test.platform.app.InstrumentationRegistry;
import com.siny.mobilebasic.modules.SecureSettings;
import org.junit.Test;

public final class TypedPlaceDeviceTest {
    @Test public void missingApiSettingsExplainWhySearchCannotContinue() throws Exception {
        assumeTrue("Run explicitly on LDPlayer without NAVER keys",
                "1".equals(InstrumentationRegistry.getArguments().getString("typedSearchFallback")));
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        var context = instrumentation.getTargetContext();
        SecureSettings settings = new SecureSettings(context, AppIdentity.APP_ID);
        assumeTrue("This recovery test only applies when NAVER keys are absent",
                settings.naverApiKeyId().trim().isEmpty() || settings.naverApiKey().trim().isEmpty());
        context.startActivity(new Intent(context, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        UiAutomation ui = instrumentation.getUiAutomation();
        AccessibilityNodeInfo input = waitFor(ui, "장소 검색어", true, 8000);
        assertNotNull("Missing text field", input);
        Bundle text = new Bundle();
        text.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                "부산 금정구 서동 피부과");
        assertTrue("Could not enter Korean query", input.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, text));
        AccessibilityNodeInfo search = waitFor(ui, "장소 검색", false, 5000);
        assertNotNull("Missing search button", search);
        long started = SystemClock.elapsedRealtime();
        assertTrue("Could not click search", search.performAction(AccessibilityNodeInfo.ACTION_CLICK));
        assertNotNull("Missing explicit search failure dialog",
                waitFor(ui, "장소 검색을 완료하지 못했어요", false, 3000));
        assertNotNull("The dialog must identify the missing NAVER configuration",
                waitFor(ui, "NAVER 지역 검색 키가 설정되지 않았어요", false, 1000));
        assertNotNull("The user must be able to open API settings",
                waitFor(ui, "API 설정", false, 1000));
        AccessibilityNodeInfo mapSearch = waitFor(ui, "네이버 지도에서 검색", false, 1000);
        assertNotNull("The exact typed query must remain available for Maps fallback", mapSearch);
        assertTrue("Missing-key handling should be immediate",
                SystemClock.elapsedRealtime() - started < 5000L);
        AccessibilityNodeInfo close = waitFor(ui, "닫기", false, 1000);
        if (close != null) close.performAction(AccessibilityNodeInfo.ACTION_CLICK);
        Bundle outcome = new Bundle();
        outcome.putString("typedPlaceOutcome", "missing-credentials-fallback");
        outcome.putLong("typedPlaceElapsedMs", SystemClock.elapsedRealtime() - started);
        instrumentation.sendStatus(0, outcome);
    }

    @Test public void keyboardSearchActionSubmitsTheTypedQuery() throws Exception {
        assumeTrue("Run explicitly on an emulator without NAVER keys",
                "1".equals(InstrumentationRegistry.getArguments().getString("typedSearchFallback")));
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        var context = instrumentation.getTargetContext();
        SecureSettings settings = new SecureSettings(context, AppIdentity.APP_ID);
        assumeTrue("This keyboard test only applies when NAVER keys are absent",
                settings.naverApiKeyId().trim().isEmpty() || settings.naverApiKey().trim().isEmpty());
        context.startActivity(new Intent(context, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP));
        UiAutomation ui = instrumentation.getUiAutomation();
        AccessibilityNodeInfo input = waitFor(ui, "장소 검색어", true, 8000);
        assertNotNull("Missing text field", input);
        Bundle text = new Bundle();
        text.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE,
                "부산 금정구 서동 피부과");
        assertTrue("Could not enter Korean query", input.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, text));
        assertTrue("Could not focus the search field", input.performAction(AccessibilityNodeInfo.ACTION_FOCUS));
        long started = SystemClock.elapsedRealtime();
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_ENTER);
        assertNotNull("Keyboard Search should submit the same query as the button",
                waitFor(ui, "장소 검색을 완료하지 못했어요", false, 3000));
        assertNotNull("Keyboard Search must preserve a map fallback",
                waitFor(ui, "네이버 지도에서 검색", false, 1000));
        AccessibilityNodeInfo close = waitFor(ui, "닫기", false, 1000);
        if (close != null) close.performAction(AccessibilityNodeInfo.ACTION_CLICK);
        Bundle outcome = new Bundle();
        outcome.putString("typedPlaceOutcome", "ime-search-submitted");
        outcome.putLong("typedPlaceElapsedMs", SystemClock.elapsedRealtime() - started);
        instrumentation.sendStatus(0, outcome);
    }

    @Test public void searchesKoreanQueryAndShowsAddressCandidates() throws Exception {
        assumeTrue("Explicit live device test", "1".equals(InstrumentationRegistry.getArguments().getString("typedSearch")));
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        var context = instrumentation.getTargetContext();
        SecureSettings settings = new SecureSettings(context, AppIdentity.APP_ID);
        assertFalse("Live NAVER search was not run: Client ID is missing from LDPlayer settings",
                settings.naverApiKeyId().trim().isEmpty());
        assertFalse("Live NAVER search was not run: Client Secret is missing from LDPlayer settings",
                settings.naverApiKey().trim().isEmpty());
        String query = "부산 금정구 서동 피부과";
        context.startActivity(new Intent(context, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        UiAutomation ui = instrumentation.getUiAutomation();
        AccessibilityNodeInfo input = waitFor(ui, "장소 검색어", true, 8000);
        assertNotNull("Missing text field", input);
        Bundle text = new Bundle();
        text.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, query);
        assertTrue("Could not enter Korean query",
                input.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, text));
        AccessibilityNodeInfo button = waitFor(ui, "장소 검색", false, 5000);
        assertNotNull("Missing search button", button);
        long searchStarted = SystemClock.elapsedRealtime();
        assertTrue("Could not click search", button.performAction(AccessibilityNodeInfo.ACTION_CLICK));
        AccessibilityNodeInfo results = null;
        AccessibilityNodeInfo failureStatus = null;
        long deadline = SystemClock.uptimeMillis() + 30000L;
        do {
            AccessibilityNodeInfo root = ui.getRootInActiveWindow();
            results = find(root, "갈 장소를 선택해 주세요", false);
            if (results != null) break;
            for (String marker : new String[]{"NAVER API 인증 실패", "NAVER API 접근 거부",
                    "NAVER 장소 검색", "장소 검색을 완료하지 못했어요", "검색 결과가 없어요",
                    "설정에서 네이버"}) {
                failureStatus = find(root, marker, false);
                if (failureStatus != null) break;
            }
            if (failureStatus != null) break;
            SystemClock.sleep(100L);
        } while (SystemClock.uptimeMillis() < deadline);
        if (results == null) {
            String reason = failureStatus == null ? "no result or visible error" : failureStatus.getText().toString();
            AccessibilityNodeInfo close = waitFor(ui, "닫기", false, 1000);
            if (close != null) close.performAction(AccessibilityNodeInfo.ACTION_CLICK);
            fail("Live NAVER place search did not return selectable candidates for '" + query + "': " + reason);
        }
        Bundle outcome = new Bundle();
        outcome.putString("typedPlaceOutcome", "verified candidate results");
        outcome.putLong("typedPlaceElapsedMs", SystemClock.elapsedRealtime() - searchStarted);
        instrumentation.sendStatus(0, outcome);
        assertNotNull("No skin clinic shown in results", waitFor(ui, "피부과", false, 3000));
        assertNotNull("Candidates do not show the requested district",
                waitFor(ui, "금정구", false, 3000));
        assertNotNull("Candidates do not show the requested neighborhood",
                waitFor(ui, "서동", false, 3000));
    }

    private static AccessibilityNodeInfo waitFor(UiAutomation ui, String text, boolean description, long timeout) {
        long deadline = SystemClock.uptimeMillis() + timeout;
        do {
            AccessibilityNodeInfo result = find(ui.getRootInActiveWindow(), text, description);
            if (result != null) return result;
            SystemClock.sleep(150);
        } while (SystemClock.uptimeMillis() < deadline);
        return null;
    }

    private static AccessibilityNodeInfo find(AccessibilityNodeInfo node, String text, boolean description) {
        if (node == null) return null;
        CharSequence value = description ? node.getContentDescription() : node.getText();
        if (value != null && (description ? text.contentEquals(value) : value.toString().contains(text))) return node;
        for (int i = 0; i < node.getChildCount(); i++) {
            AccessibilityNodeInfo found = find(node.getChild(i), text, description);
            if (found != null) return found;
        }
        return null;
    }
}
