package com.siny.mobilebasic.assistant;

import static org.junit.Assert.assertEquals;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

public final class ClovaStudioContextTest {
    @Test public void aiReceivesPreviousDestinationAndNewSpeechAsSeparateTurns() throws Exception {
        JSONObject input = ClovaStudioClient.interpretationInput(
                "부산 금정구 서동 피부과", "전문의 있는 곳으로 찾아줘");
        assertEquals("부산 금정구 서동 피부과", input.getString("previous_request"));
        assertEquals("전문의 있는 곳으로 찾아줘", input.getString("latest_user_utterance"));
    }

    @Test public void aiReceivesAnEmptyPreviousTurnForANewConversation() throws Exception {
        JSONObject input = ClovaStudioClient.interpretationInput(null, "서동 피부과");
        assertEquals("", input.getString("previous_request"));
        assertEquals("서동 피부과", input.getString("latest_user_utterance"));
    }

    @Test public void aiReceivesPriorAssistantClarificationBeforeTheCurrentReply() throws Exception {
        AssistantDialogueMemory memory = new AssistantDialogueMemory();
        memory.addUser("피부과 찾아줘");
        memory.addAssistant("어느 동네에서 찾을까요?");
        memory.addUser("부산 금정구 서동이야");
        JSONObject current = ClovaStudioClient.interpretationInput(
                "피부과 찾아줘", "부산 금정구 서동이야");

        JSONArray messages = ClovaStudioClient.messagesFor(
                "assistant role", current.toString(), memory.snapshotBeforeLatestUser());
        assertEquals(4, messages.length());
        assertEquals("system", messages.getJSONObject(0).getString("role"));
        assertEquals("user", messages.getJSONObject(1).getString("role"));
        assertEquals("피부과 찾아줘", messages.getJSONObject(1).getString("content"));
        assertEquals("assistant", messages.getJSONObject(2).getString("role"));
        assertEquals("어느 동네에서 찾을까요?", messages.getJSONObject(2).getString("content"));
        assertEquals("부산 금정구 서동이야", new JSONObject(
                messages.getJSONObject(3).getString("content")).getString("latest_user_utterance"));
    }
}
