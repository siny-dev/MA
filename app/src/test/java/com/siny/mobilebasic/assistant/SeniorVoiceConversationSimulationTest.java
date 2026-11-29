package com.siny.mobilebasic.assistant;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;

/** Conversational scenarios modelled from older users' spoken requests and likely recognition loss. */
public final class SeniorVoiceConversationSimulationTest {
    private PlaceCandidate clinic(String name, String address) {
        return new PlaceCandidate(name, "병원 > 피부과", address, address,
                35.2134, 129.1056);
    }

    @Test public void droppedClinicWordPromptsThenContinuesAfterTheUserSuppliesIt() {
        String firstTranscript = "서동"; // The user said “부산 금정구 서동 피부과”.
        assertEquals("destination-required", NaverPlaceRelevance.preflight(
                "부산 금정구 서동", "부산 금정구 서동", firstTranscript, ""));

        // The assistant asks what place the user meant; “피부과요” answers that question.
        String activeRequest = "부산 금정구 서동";
        String answerTranscript = "피부과요";
        String resolvedRequest = NaverPlaceRelevance.resolveActiveRequest(
                activeRequest, answerTranscript, "부산 금정구 서동 피부과");
        assertEquals("부산 금정구 서동 피부과", resolvedRequest);
        assertEquals("", NaverPlaceRelevance.preflight(
                resolvedRequest, resolvedRequest, answerTranscript, activeRequest));

        PlaceCandidate rightClinic = clinic("이종호피부과", "부산 금정구 서동로 10");
        PlaceCandidate wrongAreaClinic = clinic("이종호피부과", "부산 해운대구 우동 20");
        NaverPlaceRelevance.Result result = NaverPlaceRelevance.filter(
                resolvedRequest, "피부과", answerTranscript,
                Arrays.asList(wrongAreaClinic, rightClinic));
        assertTrue(result.rejectionReason, result.accepted());
        assertEquals(Collections.singletonList(1), result.indexes);

        DestinationConversation conversation = new DestinationConversation();
        conversation.confirm(rightClinic);
        assertEquals(DestinationConversation.Reply.YES,
                conversation.replyToConfirmation("맞아요"));
        conversation.markHandedOff();
        assertEquals(DestinationConversation.State.HANDED_OFF, conversation.state());
    }

    @Test public void directAudioUnderstandingCanKeepTheClinicEvenWhenTheReturnedTranscriptDropsIt() {
        String latestTranscript = "서동";
        String audioUnderstoodRequest = "부산 금정구 서동 피부과";

        assertEquals("", NaverPlaceRelevance.preflight(
                audioUnderstoodRequest, audioUnderstoodRequest, latestTranscript, ""));
        PlaceCandidate rightClinic = clinic("이종호피부과", "부산 금정구 서동로 10");
        PlaceCandidate wrongAreaClinic = clinic("이종호피부과", "부산 해운대구 우동 20");
        NaverPlaceRelevance.Result result = NaverPlaceRelevance.filter(
                audioUnderstoodRequest, "부산 금정구 서동 피부과", latestTranscript,
                Arrays.asList(wrongAreaClinic, rightClinic));

        assertTrue(result.rejectionReason, result.accepted());
        assertEquals(Collections.singletonList(1), result.indexes);
    }

    @Test public void plainNoEndsTheQuestionAndCannotOpenTheSameDestinationAgain() {
        DestinationConversation conversation = new DestinationConversation();
        PlaceCandidate rejected = clinic("서동이종호피부과", "부산 금정구 서동로 10");
        conversation.confirm(rejected);

        assertEquals(DestinationConversation.Reply.NO, conversation.replyToConfirmation("아니"));
        assertNull(conversation.candidate());
        assertEquals(DestinationConversation.State.IDLE, conversation.state());
        assertEquals(DestinationConversation.Reply.UNCLEAR,
                conversation.replyToConfirmation("네"));
    }

    @Test public void userCorrectionReplacesTheRejectedClinicInsteadOfRepeatingIt() {
        DestinationConversation conversation = new DestinationConversation();
        conversation.confirm(clinic("서동이종호피부과", "부산 금정구 서동로 10"));

        assertEquals(DestinationConversation.Reply.CORRECTION,
                conversation.replyToConfirmation("아니, 피부과 말고 약국"));
        assertNull(conversation.candidate());
        assertEquals(DestinationConversation.State.IDLE, conversation.state());

        String corrected = NaverPlaceRelevance.resolveActiveRequest(
                "부산 금정구 서동 피부과", "약국이요", "부산 금정구 서동 피부과");
        assertEquals("부산 금정구 서동 약국", corrected);
    }

    @Test public void twoUnclearAnswersEndTheTurnWithoutNavigation() {
        DestinationConversation conversation = new DestinationConversation();
        conversation.confirm(clinic("서동이종호피부과", "부산 금정구 서동로 10"));

        assertEquals(DestinationConversation.Reply.UNCLEAR,
                conversation.replyToConfirmation("그게 맞는지 잘 모르겠네"));
        assertEquals(DestinationConversation.Reply.ABORTED,
                conversation.replyToConfirmation("잠깐만, 뭐라고?"));
        assertNull(conversation.candidate());
        assertEquals(DestinationConversation.State.IDLE, conversation.state());
    }
}
