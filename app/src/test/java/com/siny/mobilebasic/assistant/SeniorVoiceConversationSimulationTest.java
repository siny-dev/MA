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

    @Test public void humanCorrectionsAndNegatedAnswersNeverBecomeNavigationApproval() {
        String[] likelyOlderSpeakerReplies = {
                "아니요", "아니 그게 아니고", "그 병원 말고 약국", "틀렸어 다시",
                "거기는 잘못 들었어", "그곳은 아니야", "아니라고 했잖아", "다른 피부과로"
        };

        for (String reply : likelyOlderSpeakerReplies) {
            DestinationConversation conversation = new DestinationConversation();
            conversation.confirm(clinic("서동이종호피부과", "부산 금정구 서동로 10"));
            DestinationConversation.Reply firstPass = conversation.replyToConfirmation(reply);
            DestinationConversation.Reply finalPass = firstPass == DestinationConversation.Reply.UNCLEAR
                    ? conversation.applyAssistantConfirmation("yes", reply) : firstPass;

            assertTrue("a plausible speech-model mistake must not approve the spoken correction: " + reply,
                    finalPass != DestinationConversation.Reply.YES);
            assertTrue("a correction must clear the old candidate: " + reply,
                    conversation.candidate() == null || finalPass == DestinationConversation.Reply.UNCLEAR);
        }
    }

    @Test public void spokenQuestionsAboutTheCandidateCannotBeMistakenForYes() {
        String[] likelyOlderSpeakerQuestions = {
                "맞아요?", "그곳이 맞나요", "거기가 맞는 곳이에요?", "그 장소 맞습니까?",
                "이종호피부과 맞아요?", "여기가 맞는지 모르겠어요",
                // ASR often drops punctuation, so test spoken question endings without '?' too.
                "서동 피부과 맞지", "이종호 피부과 맞는 거죠", "거기가 맞는건가",
                "그 병원 맞을까요", "거기가 맞는지", "서동 맞나요",
                "그곳으로 할까요", "이 병원이 좋을까요", "거기로 해도 되나요", "그대로 하면 될까요"
        };
        for (String question : likelyOlderSpeakerQuestions) {
            DestinationConversation conversation = new DestinationConversation();
            conversation.confirm(clinic("서동이종호피부과", "부산 금정구 서동로 10"));
            DestinationConversation.Reply firstPass = conversation.replyToConfirmation(question);
            DestinationConversation.Reply modelSaysYes = firstPass == DestinationConversation.Reply.UNCLEAR
                    ? conversation.applyAssistantConfirmation("yes", question) : firstPass;

            assertTrue("a question must not start navigation even if speech intent is misclassified as yes: "
                    + question, modelSaysYes != DestinationConversation.Reply.YES);
            assertTrue("the candidate must remain available for a clearer answer: " + question,
                    conversation.candidate() != null);
            assertEquals("the same user should be able to approve after a clear yes",
                    DestinationConversation.Reply.YES, conversation.replyToConfirmation("네"));
        }
    }

    @Test public void fiveHundredHumanConfirmationTurnsNeverApproveAnExplicitQuestionOrCorrection() {
        String[] hesitantOrQuestioningReplies = {
                "글쎄", "잠깐만", "잘 모르겠어", "그런가", "서동 피부과 맞지",
                "이종호 피부과 맞는 거죠", "거기가 맞는건가", "그 병원 맞을까요",
                "거기가 맞는지", "서동 맞나요", "맞아요?", "그곳이 맞나요",
                "그곳으로 할까요", "이 병원이 좋을까요", "거기로 해도 되나요", "그대로 하면 될까요"
        };
        String[] corrections = {
                "아니", "아니요", "아니라고 했잖아", "그 병원 말고 약국", "다른 피부과",
                "거긴 틀렸어", "주소가 잘못됐어", "아니 부산역으로 가자", "그곳은 아니야",
                "서동 말고 장전동"
        };

        for (int turn = 0; turn < 500; turn++) {
            String utterance;
            boolean correction = turn % 5 == 0;
            if (correction) utterance = corrections[(turn / 5) % corrections.length];
            else utterance = hesitantOrQuestioningReplies[turn % hesitantOrQuestioningReplies.length];

            DestinationConversation conversation = new DestinationConversation();
            conversation.confirm(clinic("서동이종호피부과", "부산 금정구 서동로 10"));
            DestinationConversation.Reply deterministic = conversation.replyToConfirmation(utterance);
            DestinationConversation.Reply modelSaysYes = deterministic == DestinationConversation.Reply.UNCLEAR
                    ? conversation.applyAssistantConfirmation("yes", utterance) : deterministic;

            assertTrue("human ambiguity must never authorize navigation; trial=" + turn
                            + ", utterance=" + utterance,
                    modelSaysYes != DestinationConversation.Reply.YES);
            if (correction) {
                assertTrue("a correction must not leave the rejected destination active; trial=" + turn,
                        conversation.candidate() == null || modelSaysYes == DestinationConversation.Reply.UNCLEAR);
            }
        }
    }

    @Test public void questioningThenHesitationExitsInsteadOfRepeatingTheSameDestinationForever() {
        DestinationConversation conversation = new DestinationConversation();
        conversation.confirm(clinic("서동이종호피부과", "부산 금정구 서동로 10"));

        assertEquals(DestinationConversation.Reply.UNCLEAR,
                conversation.replyToConfirmation("그곳으로 할까요"));
        assertEquals(DestinationConversation.Reply.UNCLEAR,
                conversation.applyAssistantConfirmation("yes", "그곳으로 할까요"));
        assertEquals(DestinationConversation.Reply.ABORTED,
                conversation.replyToConfirmation("잘 모르겠어요"));
        assertEquals(DestinationConversation.State.IDLE, conversation.state());
        assertNull(conversation.candidate());
    }

    @Test public void olderSpeakerCanChooseAResultWithNaturalOrdinalPhrasing() {
        PlaceCandidate first = clinic("서동이종호피부과", "부산 금정구 서동로 10");
        PlaceCandidate second = clinic("서동새봄피부과", "부산 금정구 서동로 20");
        PlaceCandidate third = clinic("서동미소피부과", "부산 금정구 서동로 30");
        String[] phrases = {
                "첫 번째요", "첫째요", "1번이요", "1번으로요", "첫 번째 병원으로",
                "두 번째요", "둘째 병원", "2번으로요", "두 번째 거요",
                "세 번째", "셋째요", "3번이요", "세번째 병원"
        };
        PlaceCandidate[] expected = {
                first, first, first, first, first,
                second, second, second, second,
                third, third, third, third
        };

        for (int i = 0; i < phrases.length; i++) {
            DestinationConversation conversation = new DestinationConversation();
            conversation.offerChoices(Arrays.asList(first, second, third));
            String confirmation = conversation.selectByVoice(phrases[i]);

            assertTrue("older speaker ordinal should select the intended result: " + phrases[i],
                    confirmation != null);
            assertEquals("ordinal selection must not drift to another clinic: " + phrases[i],
                    expected[i].name, conversation.candidate().name);
            assertEquals("choosing a result should still require a separate destination confirmation",
                    DestinationConversation.State.AWAITING_CONFIRMATION, conversation.state());
        }
    }

    @Test public void ambiguousOrContradictoryOrdinalSpeechDoesNotGuessAResult() {
        PlaceCandidate first = clinic("서동이종호피부과", "부산 금정구 서동로 10");
        PlaceCandidate second = clinic("서동새봄피부과", "부산 금정구 서동로 20");
        PlaceCandidate third = clinic("서동미소피부과", "부산 금정구 서동로 30");
        String[] ambiguousPhrases = {
                "첫 번째 말고 두 번째", "1번인지 2번인지 모르겠어", "2번하고 3번", "다른 병원", "그거"
        };

        for (String phrase : ambiguousPhrases) {
            DestinationConversation conversation = new DestinationConversation();
            conversation.offerChoices(Arrays.asList(first, second, third));

            assertNull("ambiguous human speech must trigger a clarification instead of a guessed route: " + phrase,
                    conversation.selectByVoice(phrase));
            assertEquals(DestinationConversation.State.AWAITING_SELECTION, conversation.state());
            assertNull(conversation.candidate());
        }
    }

    @Test public void incompleteOrNoisyLocationPhrasesAskForMissingMeaningInsteadOfInventingIt() {
        String[] incompletePhrases = {"부산", "금정구 서동", "피부과", "저번에 말한 병원", "서동에 있는"};
        for (String phrase : incompletePhrases) {
            String issue = NaverPlaceRelevance.preflight(phrase, phrase, phrase, "");
            assertTrue("incomplete human speech should not be sent as a verified destination: " + phrase,
                    !issue.isEmpty());
        }
    }
}
