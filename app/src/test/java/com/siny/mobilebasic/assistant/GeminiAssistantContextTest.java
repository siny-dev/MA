package com.siny.mobilebasic.assistant;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;

public final class GeminiAssistantContextTest {
    @Test public void followUpKeepsTheCurrentDestinationSeparateFromNewSpeech() throws Exception {
        JSONObject input = GeminiAssistantClient.interpretationInput(
                "부산 금정구 서동 피부과", "전문의 있는 곳으로 찾아줘");

        assertEquals("부산 금정구 서동 피부과", input.getString("previous_request"));
        assertEquals("전문의 있는 곳으로 찾아줘", input.getString("latest_user_utterance"));
    }

    @Test public void aNewConversationDoesNotInheritAnOldDestination() throws Exception {
        JSONObject input = GeminiAssistantClient.interpretationInput(null, "부산 금정구 서동 피부과");

        assertEquals("", input.getString("previous_request"));
        assertEquals("부산 금정구 서동 피부과", input.getString("latest_user_utterance"));
    }

    @Test public void parsedSearchCarriesTheModelsCompleteCurrentRequest() throws Exception {
        JSONObject response = new JSONObject()
                .put("kind", "search")
                .put("requestAction", "new")
                .put("resolvedRequest", "부산역")
                .put("searchQuery", "부산역")
                .put("reply", "");

        GeminiAssistantClient.Interpretation result = GeminiAssistantClient.parseInterpretation(response);

        assertEquals("부산역", result.resolvedRequest);
        assertEquals("부산역", result.searchQuery);
        assertEquals("new", result.requestAction);
    }

    @Test public void olderInterpretationPayloadDefaultsToContinue() throws Exception {
        JSONObject response = new JSONObject()
                .put("kind", "search")
                .put("resolvedRequest", "부산역")
                .put("searchQuery", "부산역");

        assertEquals("continue", GeminiAssistantClient.parseInterpretation(response).requestAction);
    }

    @Test public void invalidRequestActionFailsIntoSafeContinueDefault() throws Exception {
        JSONObject response = new JSONObject()
                .put("kind", "search")
                .put("requestAction", "delete-everything")
                .put("resolvedRequest", "부산역")
                .put("searchQuery", "부산역");

        assertEquals("continue", GeminiAssistantClient.parseInterpretation(response).requestAction);
    }

    @Test public void aSearchWithoutResolvedConditionsFailsClosed() throws Exception {
        JSONObject response = new JSONObject()
                .put("kind", "search")
                .put("searchQuery", "부산역 피부과");

        assertThrows(java.io.IOException.class,
                () -> GeminiAssistantClient.parseInterpretation(response));
    }

    @Test public void typedSearchSendsActualNaverAddressesAndRejectsInventedCandidateIndexes() throws Exception {
        PlaceCandidate busan = new PlaceCandidate("서동피부과", "병원 > 피부과",
                "부산광역시 금정구 서동 123", "부산광역시 금정구 서동로 10", 35.2134, 129.1056);
        PlaceCandidate daegu = new PlaceCandidate("서동의원", "병원 > 의원",
                "대구광역시 동구 서동 456", "대구광역시 동구 서동로 20", 35.2134, 129.1056);
        JSONObject input = GeminiAssistantClient.typedPlaceRankingInput(
                "서동 피부과", Arrays.asList(busan, daegu), Arrays.asList(0, 1));

        assertEquals("서동 피부과", input.getString("user_request"));
        assertEquals("부산광역시 금정구 서동로 10",
                input.getJSONArray("naver_results").getJSONObject(0).getString("address"));
        assertEquals("대구광역시 동구 서동로 20",
                input.getJSONArray("naver_results").getJSONObject(1).getString("address"));
        assertEquals(Arrays.asList(1), GeminiAssistantClient.parseTypedCandidateIndexes(
                new JSONObject().put("indexes", new JSONArray().put(1).put(99).put(1)),
                Arrays.asList(0, 1), 2));
    }

    @Test public void destinationAudioIsSentAsAudioAndInterpretedInOneStructuredTurn() throws Exception {
        byte[] wav = new byte[44];
        JSONObject body = GeminiAssistantClient.audioUnderstandingBody(
                "부산 금정구 서동 피부과", null, wav, Collections.emptyList());

        JSONArray contents = body.getJSONArray("contents");
        JSONObject userTurn = contents.getJSONObject(contents.length() - 1);
        JSONArray parts = userTurn.getJSONArray("parts");
        assertTrue(parts.getJSONObject(1).has("inline_data"));
        assertEquals("audio/wav", parts.getJSONObject(1).getJSONObject("inline_data").getString("mime_type"));
        assertTrue(parts.getJSONObject(0).getString("text").contains("부산 금정구 서동 피부과"));
        assertEquals("application/json", body.getJSONObject("generationConfig").getString("responseMimeType"));
        assertEquals("LOW", body.getJSONObject("generationConfig").getJSONObject("thinkingConfig")
                .getString("thinkingLevel"));
    }

    @Test public void audioResponseCarriesTranscriptAndDestinationIntentTogether() throws Exception {
        JSONObject response = new JSONObject()
                .put("transcript", "부산 금정구 서동 피부과")
                .put("kind", "search")
                .put("requestAction", "new")
                .put("resolvedRequest", "부산 금정구 서동 피부과")
                .put("searchQuery", "부산 금정구 서동 피부과")
                .put("reply", "피부과를 찾아볼게요.");

        GeminiAssistantClient.VoiceUnderstanding turn =
                GeminiAssistantClient.parseVoiceUnderstanding(response, false);

        assertEquals("부산 금정구 서동 피부과", turn.transcript);
        assertEquals("부산 금정구 서동 피부과", turn.interpretation.searchQuery);
        assertEquals("search", turn.interpretation.kind);
    }

    @Test public void confirmationAudioProducesIntentWithoutTurningSpeechIntoAnAcceptanceByDefault() throws Exception {
        JSONObject response = new JSONObject()
                .put("transcript", "잘 모르겠는데")
                .put("mode", "confirmation")
                .put("intent", "unclear");

        GeminiAssistantClient.VoiceUnderstanding turn =
                GeminiAssistantClient.parseVoiceUnderstanding(response, true);

        assertEquals("잘 모르겠는데", turn.transcript);
        assertEquals("unclear", turn.confirmationIntent);
        assertEquals(null, turn.interpretation);
    }
}
