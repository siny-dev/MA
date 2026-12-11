package com.siny.mobilebasic.assistant;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

public final class GeminiLiveProtocolTest {
    @Test public void setupUsesNativeAudioAndOneConversationalLiveSession() throws Exception {
        JSONObject setup = GeminiLiveProtocol.setupMessage().getJSONObject("setup");

        assertEquals("models/gemini-3.1-flash-live-preview", setup.getString("model"));
        assertEquals("AUDIO", setup.getJSONObject("generationConfig")
                .getJSONArray("responseModalities").getString(0));
        assertTrue(setup.has("inputAudioTranscription"));
        assertTrue(setup.has("outputAudioTranscription"));
        String systemPrompt = setup.getJSONObject("systemInstruction")
                .getJSONArray("parts").getJSONObject(0).getString("text");
        assertTrue(systemPrompt.contains("사용자의 음성을 직접 듣고 한국어로 바로 대화"));
    }

    @Test public void liveToolsPreservePlaceSearchSelectionAndExplicitConfirmation() throws Exception {
        JSONArray tools = GeminiLiveProtocol.setupMessage().getJSONObject("setup").getJSONArray("tools");
        JSONArray functions = tools.getJSONObject(0).getJSONArray("functionDeclarations");
        assertEquals("search_places", functions.getJSONObject(0).getString("name"));
        assertEquals("confirm_destination", functions.getJSONObject(1).getString("name"));
        assertEquals("new", functions.getJSONObject(0).getJSONObject("parameters")
                .getJSONObject("properties").getJSONObject("scope").getJSONArray("enum").getString(0));
        assertEquals(2, functions.length());
    }

    @Test public void microphoneActivityIsExplicitlyStartedAndEnded() throws Exception {
        JSONObject start = GeminiLiveProtocol.activityMessage(true).getJSONObject("realtimeInput");
        JSONObject end = GeminiLiveProtocol.activityMessage(false).getJSONObject("realtimeInput");
        assertTrue(start.has("activityStart"));
        assertTrue(end.has("activityEnd"));
        assertFalse(start.has("activityEnd"));
        assertFalse(end.has("activityStart"));
    }

    @Test public void toolResponseUsesLiveFunctionResponseEnvelope() throws Exception {
        JSONObject response = GeminiLiveProtocol.toolResponse("call-1", "search_places",
                new JSONObject().put("ok", true));
        JSONObject function = response.getJSONObject("toolResponse")
                .getJSONArray("functionResponses").getJSONObject(0);
        assertEquals("call-1", function.getString("id"));
        assertEquals("search_places", function.getString("name"));
        assertTrue(function.getJSONObject("response").getBoolean("ok"));
    }
}
