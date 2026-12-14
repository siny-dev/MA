package com.siny.mobilebasic.assistant;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

public final class NaverPlaceRelevanceTest {
    @Test public void medicalSearchVariantsKeepTheSameAreaAndCategory() {
        assertEquals(Arrays.asList("서동 피부과", "피부과 서동", "서동 피부과 의원"),
                NaverPlaceRelevance.searchQueryVariants("서동 피부과", "서동 피부과"));
        assertEquals(Arrays.asList("부산 금정구 서동 피부과", "피부과 부산 금정구 서동",
                        "부산 금정구 서동 피부과 의원"),
                NaverPlaceRelevance.searchQueryVariants("부산 금정구 서동 피부과",
                        "부산 금정구 서동 피부과"));
    }

    private PlaceCandidate candidate(String name, String category, String address, String roadAddress) {
        return new PlaceCandidate(name, category, address, roadAddress, 35.2134, 129.1056);
    }

    @Test public void requiresBothRequestedDongAndMedicalCategoryBeforeModelCanConfirm() {
        PlaceCandidate correct = candidate("이종호피부과", "병원 > 피부과", "부산광역시 금정구 서동 123", "부산광역시 금정구 서동로 10");
        PlaceCandidate wrongCategory = candidate("서동내과", "병원 > 내과", "부산광역시 금정구 서동 456", "부산광역시 금정구 서동로 20");
        PlaceCandidate wrongArea = candidate("다른동피부과", "병원 > 피부과", "부산광역시 금정구 장전동 123", "부산광역시 금정구 장전로 10");

        NaverPlaceRelevance.Result result = NaverPlaceRelevance.filter(
                "부산 금정구 서동에 있는 피부과", "부산 금정구 서동 피부과",
                Arrays.asList(wrongCategory, wrongArea, correct));

        assertTrue(result.accepted());
        assertEquals(Collections.singletonList(2), result.indexes);
    }

    @Test public void everydayKoreanAreaPhrasingsKeepTheClinicAndRejectLookalikes() {
        String[] requests = {
                "부산 금정구 서동 피부과",
                "부산시 금정구 서동에 피부과",
                "부산광역시 금정구 서동에 있는 피부과",
                "부산에 있는 서동 피부과",
                "부산에서 서동 피부과 찾아줘",
                "금정구 서동 피부과 찾아줘"
        };
        PlaceCandidate wrongCategory = candidate("서동내과", "병원 > 내과",
                "부산광역시 금정구 서동 456", "부산광역시 금정구 서동로 20");
        PlaceCandidate wrongNeighborhood = candidate("다른동피부과", "병원 > 피부과",
                "부산광역시 금정구 장전동 123", "부산광역시 금정구 장전로 10");
        PlaceCandidate sameNameWrongCity = candidate("이종호피부과", "병원 > 피부과",
                "대구광역시 동구 서동 123", "대구광역시 동구 서동로 10");
        PlaceCandidate correct = candidate("이종호피부과", "병원 > 피부과",
                "부산광역시 금정구", "부산광역시 금정구 서동로 10");

        for (String request : requests) {
            String query = NaverPlaceRelevance.resolveSearchQuery(
                    "", request, request, "서동 피부과");
            assertEquals("Intent preflight failed for: " + request, "",
                    NaverPlaceRelevance.preflight(request, query, request));
            NaverPlaceRelevance.Result result = NaverPlaceRelevance.filter(request, query, request,
                    Arrays.asList(wrongCategory, wrongNeighborhood, sameNameWrongCity, correct));
            assertTrue("No verified candidate for: " + request + " / " + result.rejectionReason,
                    result.accepted());
            assertEquals("A category or area lookalike passed for: " + request,
                    Collections.singletonList(3), result.indexes);
        }
    }

    @Test public void typedSearchSurfacesSameDongInDifferentCitiesSoTheUserCanChooseByAddress() {
        PlaceCandidate busan = candidate("서동피부과", "병원 > 피부과",
                "부산광역시 금정구 서동 123", "부산광역시 금정구 서동로 10");
        PlaceCandidate daegu = candidate("서동의원", "병원 > 의원",
                "대구광역시 동구 서동 456", "대구광역시 동구 서동로 20");
        PlaceCandidate wrongSpecialty = candidate("서동내과", "병원 > 내과",
                "부산광역시 금정구 서동 789", "부산광역시 금정구 서동로 30");

        NaverPlaceRelevance.Result result = NaverPlaceRelevance.filterForTypedConfirmation(
                "서동 피부과", Arrays.asList(busan, daegu, wrongSpecialty));

        assertTrue(result.rejectionReason, result.accepted());
        assertEquals(Arrays.asList(0, 1), result.indexes);
    }

    @Test public void typedSearchCanSurfaceGenericClinicOnlyForExplicitUserConfirmation() {
        PlaceCandidate genericClinic = candidate("서동우리의원", "의료,건강 > 병원 > 의원",
                "부산광역시 금정구 서동 123", "부산광역시 금정구 서동로 10");
        PlaceCandidate wrongSpecialty = candidate("서동내과", "병원 > 내과",
                "부산광역시 금정구 서동 456", "부산광역시 금정구 서동로 20");

        NaverPlaceRelevance.Result result = NaverPlaceRelevance.filterForTypedConfirmation(
                "서동 피부과", Arrays.asList(genericClinic, wrongSpecialty));

        assertTrue(result.rejectionReason, result.accepted());
        assertEquals(Collections.singletonList(0), result.indexes);
    }

    @Test public void typedSearchStillRejectsAClinicFromTheWrongNeighborhood() {
        PlaceCandidate wrongNeighborhood = candidate("서동피부과", "병원 > 피부과",
                "부산광역시 금정구 장전동 123", "부산광역시 금정구 장전로 10");

        NaverPlaceRelevance.Result result = NaverPlaceRelevance.filterForTypedConfirmation(
                "서동 피부과", Collections.singletonList(wrongNeighborhood));

        assertFalse(result.accepted());
        assertEquals("area-not-matched", result.rejectionReason);
    }

    @Test public void cannotConfirmDoctorCredentialsFromPlaceCategoryAlone() {
        PlaceCandidate clinic = candidate("이종호피부과", "병원 > 피부과",
                "부산광역시 금정구 서동 123", "부산광역시 금정구 서동로 10");
        NaverPlaceRelevance.Result result = NaverPlaceRelevance.filter(
                "부산 금정구 서동의 피부과 전문의", "부산 금정구 서동 피부과 전문의", Collections.singletonList(clinic));
        assertFalse(result.accepted());
        assertEquals("qualification-unverified", result.rejectionReason);
        assertEquals("qualification-unverified", NaverPlaceRelevance.preflight(
                "서동 피부과 전문의", "서동 피부과 전문의"));
    }

    @Test public void asksForARealAreaBeforeSearchingGenericOrNearbyMedicalDestinations() {
        assertEquals("area-required", NaverPlaceRelevance.preflight("피부과", "피부과"));
        assertEquals("area-required", NaverPlaceRelevance.preflight("근처 피부과", "주변 피부과"));
        assertEquals("", NaverPlaceRelevance.preflight("부산 금정구 서동 피부과", "부산 금정구 서동 피부과"));
    }

    @Test public void audioInterpretationCanPreservePlaceTypeWhenTranscriptOnlyCapturedTheNeighborhood() {
        // Gemini hears the raw audio and returns a clinic intent even if the transcript is short.
        // The local gate should use that structured intent, then verify actual search results.
        assertEquals("", NaverPlaceRelevance.preflight(
                "서동 피부과", "서동 피부과", "서동", ""));
        assertEquals("destination-required", NaverPlaceRelevance.preflight(
                "부산 금정구 서동", "부산 금정구 서동", "부산 금정구 서동으로 가자", ""));
        assertEquals("destination-required", NaverPlaceRelevance.preflight(
                "서동", "서동", "서동", ""));
    }

    @Test public void shortAreaAnswerIsAcceptedWhenItAnswersAnExistingClarification() {
        // Preserve the requested clinic category when “서동” answers the assistant's area question.
        assertEquals("", NaverPlaceRelevance.preflight(
                "부산 금정구 서동 피부과", "부산 금정구 서동 피부과",
                "부산 금정구 서동", "부산 피부과"));
    }

    @Test public void modelInferredAreaCannotReplaceAnAreaTheUserDidNotSay() {
        String resolved = NaverPlaceRelevance.resolveActiveRequest("", "피부과", "부산 금정구 피부과");
        String query = NaverPlaceRelevance.resolveSearchQuery("", "피부과", resolved,
                "부산 금정구 피부과");

        assertEquals("피부과", resolved);
        assertEquals("피부과", query);
        assertEquals("area-required", NaverPlaceRelevance.preflight(resolved, query, "피부과"));
    }

    @Test public void modelCannotDropSpokenNeighborhoodOrPlaceTypeFromNaverQuery() {
        assertEquals("부산 금정구 서동 피부과",
                NaverPlaceRelevance.preserveRequiredSearchTerms(
                        "부산 금정구 서동에 있는 피부과", "서동"));
    }

    @Test public void keepsBusinessNameAfterRestoringMissingAreaAndCategory() {
        assertEquals("부산 금정구 서동 피부과 이종호",
                NaverPlaceRelevance.preserveRequiredSearchTerms(
                        "부산 금정구 서동 피부과", "이종호 피부과 서동"));
    }

    @Test public void preservesExistingAreaAndCategoryWithoutDuplicatingThem() {
        assertEquals("부산 금정구 서동 피부과",
                NaverPlaceRelevance.preserveRequiredSearchTerms(
                        "부산 금정구 서동에 있는 피부과", "부산 금정구 서동 피부과"));
    }

    @Test public void shortAreaAnswerAfterClarificationKeepsTheMedicalCondition() {
        assertEquals("부산 금정구 서동 피부과", NaverPlaceRelevance.resolveActiveRequest(
                "피부과", "부산 금정구 서동", "부산 금정구 서동"));
    }

    @Test public void districtAndNeighborhoodClarificationKeepsThePreviouslyNamedCity() {
        assertEquals("부산 금정구 서동 피부과", NaverPlaceRelevance.resolveActiveRequest(
                "부산 피부과", "금정구 서동", "금정구 서동 피부과"));
    }

    @Test public void newDistrictReplacesOldDistrictAndNeighborhoodButKeepsCity() {
        assertEquals("부산 해운대구 피부과", NaverPlaceRelevance.resolveActiveRequest(
                "부산 금정구 서동 피부과", "해운대구 피부과", "부산 금정구 서동 피부과"));
    }

    @Test public void explicitCityReplacementDropsAllOldAdministrativeChildren() {
        assertEquals("대구 중구 피부과", NaverPlaceRelevance.resolveActiveRequest(
                "부산 금정구 서동 피부과", "부산 말고 대구 중구 피부과",
                "부산 금정구 서동 피부과"));
    }

    @Test public void cityExclusionFollowedByNarrowerDistrictRequiresClarification() {
        assertEquals("area-clarification-required", NaverPlaceRelevance.preflight(
                "동래구 피부과", "동래구 피부과", "부산 말고 동래구"));
        assertEquals("", NaverPlaceRelevance.preflight(
                "부산 서동 피부과", "부산 서동 피부과", "금정구 말고 서동"));
    }

    @Test public void explicitReplacementCategoryWinsOverPreviousCondition() {
        assertEquals("부산 금정구 서동 약국", NaverPlaceRelevance.resolveActiveRequest(
                "부산 금정구 서동 피부과", "피부과 말고 약국", "부산 금정구 서동 피부과"));
    }

    @Test public void rejectedNeighborhoodWithoutReplacementIsRemovedAndRequestsAnArea() {
        String previous = "부산 금정구 서동 피부과";
        String utterance = "서동 말고 피부과";
        String resolved = NaverPlaceRelevance.resolveActiveRequest(
                previous, utterance, "부산 금정구 서동 피부과");
        String query = NaverPlaceRelevance.resolveSearchQuery(
                previous, utterance, resolved, "부산 금정구 서동 피부과");

        assertEquals("피부과", resolved);
        assertEquals("피부과", query);
        assertEquals("area-required", NaverPlaceRelevance.preflight(resolved, query, utterance));
    }

    @Test public void rejectedNeighborhoodDoesNotLeakIntoTheQueryWhenThereWasNoPriorRequest() {
        String utterance = "서동 말고 피부과";
        String resolved = NaverPlaceRelevance.resolveActiveRequest(
                "", utterance, "서동 피부과");
        String query = NaverPlaceRelevance.resolveSearchQuery("", utterance,
                resolved, "서동 피부과");

        assertEquals("피부과", resolved);
        assertEquals("피부과", query);
        assertEquals("area-required", NaverPlaceRelevance.preflight(resolved, query, utterance));
    }

    @Test public void explicitAreaReplacementDropsTheOldDistrictAndNeighborhood() {
        String previous = "부산 금정구 서동 피부과";
        String utterance = "서동 말고 부산 해운대구 피부과";
        String resolved = NaverPlaceRelevance.resolveActiveRequest(
                previous, utterance, previous);
        String query = NaverPlaceRelevance.resolveSearchQuery(
                previous, utterance, resolved, previous);

        assertEquals("부산 해운대구 피부과", resolved);
        assertEquals("부산 해운대구 피부과", query);
    }

    @Test public void nearbyRequestDoesNotSilentlyReuseOldAreaWithoutLocationSupport() {
        String previous = "부산 금정구 서동 피부과";
        String utterance = "그냥 가까운 데";
        String resolved = NaverPlaceRelevance.resolveActiveRequest(
                previous, utterance, "부산 금정구 서동 피부과");
        String query = NaverPlaceRelevance.resolveSearchQuery(
                previous, utterance, resolved, "부산 금정구 서동 피부과");

        assertEquals("피부과", resolved);
        assertEquals("피부과", query);
        assertEquals("area-required", NaverPlaceRelevance.preflight(resolved, query, utterance));
    }

    @Test public void explicitNonMedicalDestinationDoesNotInheritMedicalCondition() {
        assertEquals("부산역", NaverPlaceRelevance.resolveActiveRequest(
                "부산 금정구 서동 피부과", "부산역으로 가자", "부산역"));
    }

    @Test public void newStationDestinationCannotInheritOldClinicOrNeighborhoodFromModel() {
        String resolved = NaverPlaceRelevance.resolveActiveRequest("", "아니 부산역으로 가자",
                "부산 금정구 서동 피부과 부산역");
        String query = NaverPlaceRelevance.resolveSearchQuery("", "아니 부산역으로 가자",
                resolved, "피부과 부산역");

        assertEquals("부산역", resolved);
        assertEquals("부산역", query);
    }

    @Test public void nonMedicalReplacementAfterMedicalPlaceTypeDropsTheOldCategory() {
        assertEquals("부산역", NaverPlaceRelevance.resolveActiveRequest(
                "부산 금정구 서동 피부과", "피부과 말고 부산역으로 가자",
                "부산 금정구 서동 피부과 부산역"));
    }

    @Test public void shortCityStationNameIsNotReducedToTheCityToken() {
        assertEquals("부산역", NaverPlaceRelevance.preserveRequiredSearchTerms("부산역", "부산역"));
        assertEquals("부산역", NaverPlaceRelevance.preserveRequiredSearchTerms("부산역", "역"));
        assertEquals("부산역", NaverPlaceRelevance.preserveRequiredSearchTerms(
                "부산역으로 가자", "역"));
        assertEquals("부산역 카페", NaverPlaceRelevance.preserveRequiredSearchTerms(
                "부산역 근처 카페", "카페"));
    }

    @Test public void namedUniversityHospitalIsPreservedAndVerifiedWithoutExtraCityPrompt() {
        String query = NaverPlaceRelevance.preserveRequiredSearchTerms("부산대병원으로 가자", "병원");
        PlaceCandidate namedHospital = candidate("부산대학교병원", "병원 > 종합병원",
                "부산광역시 서구 아미동", "부산광역시 서구 구덕로 179");
        PlaceCandidate unrelatedHospital = candidate("양산부산대학교병원", "병원 > 종합병원",
                "경상남도 양산시 물금읍 범어리", "경상남도 양산시 물금읍 금오로 20");

        assertEquals("부산대병원", query);
        assertEquals("부산대학교병원", NaverPlaceRelevance.preserveRequiredSearchTerms(
                "부산대학교병원으로 가자", "병원"));
        assertEquals("", NaverPlaceRelevance.preflight("부산대병원", query));
        NaverPlaceRelevance.Result result = NaverPlaceRelevance.filter(
                "부산대병원", query, Arrays.asList(namedHospital, unrelatedHospital));
        assertTrue(result.rejectionReason, result.accepted());
        assertEquals(Collections.singletonList(0), result.indexes);
    }

    @Test public void stationDestinationDoesNotAcceptAnUnrelatedPlaceInTheSameCity() {
        PlaceCandidate station = candidate("부산역", "교통시설 > 기차역",
                "부산광역시 동구 초량동", "부산광역시 동구 중앙대로 206");
        PlaceCandidate unrelated = candidate("부산동물병원", "동물병원",
                "부산광역시 동구 초량동", "부산광역시 동구 중앙대로 206");

        assertEquals(Collections.singletonList(1), NaverPlaceRelevance.filter(
                "부산역", "부산역", Arrays.asList(unrelated, station)).indexes);
    }

    @Test public void citylessStationDestinationStillRequiresTheNamedStation() {
        PlaceCandidate unrelatedStation = candidate("용산역", "교통시설 > 기차역",
                "서울특별시 용산구 한강로", "서울특별시 용산구 한강대로 23");
        PlaceCandidate station = candidate("서울역", "교통시설 > 기차역",
                "서울특별시 중구 봉래동", "서울특별시 중구 한강대로 405");

        assertEquals(Collections.singletonList(1), NaverPlaceRelevance.filter(
                "서울역", "서울역", Arrays.asList(unrelatedStation, station)).indexes);
    }

    @Test public void nearbyCafeDoesNotNeedStationNameInItsOwnMetadata() {
        PlaceCandidate cafe = candidate("초량 커피", "음식점 > 카페,디저트",
                "부산광역시 동구 초량동 123", "부산광역시 동구 중앙대로 45");

        NaverPlaceRelevance.Result result = NaverPlaceRelevance.filter(
                "부산역 카페", "부산역 카페", "부산역 근처 카페", Collections.singletonList(cafe));

        assertTrue(result.accepted());
    }

    @Test public void nearbyCafeStillRejectsCandidatesOfAnotherPlaceType() {
        PlaceCandidate restaurant = candidate("초량 식당", "음식점 > 한식",
                "부산광역시 동구 초량동 123", "부산광역시 동구 중앙대로 45");

        NaverPlaceRelevance.Result result = NaverPlaceRelevance.filter(
                "부산역 카페", "부산역 카페", "부산역 근처 카페", Collections.singletonList(restaurant));

        assertFalse(result.accepted());
    }

    @Test public void neighborhoodMayMatchVerifiedRoadAddressSuffix() {
        PlaceCandidate clinic = candidate("이종호피부과", "병원 > 피부과",
                "부산광역시 금정구", "부산광역시 금정구 서동로 10");
        PlaceCandidate sameNeighborhoodWrongCity = candidate("이종호피부과", "병원 > 피부과",
                "대구광역시 동구 서동", "대구광역시 동구 서동로 10");
        List<PlaceCandidate> places = Arrays.asList(clinic, sameNeighborhoodWrongCity);
        NaverPlaceRelevance.Result result = NaverPlaceRelevance.filter(
                "부산 금정구 서동 피부과", "부산 금정구 서동 피부과", places);
        assertTrue(result.rejectionReason, result.accepted());
        assertEquals(Collections.singletonList(0), result.indexes);
    }

    @Test public void emptyOrMismatchedResultsCannotBecomeModelCandidates() {
        PlaceCandidate clinic = candidate("이종호피부과", "병원 > 피부과",
                "부산광역시 금정구 서동 123", "부산광역시 금정구 서동로 10");
        NaverPlaceRelevance.Result result = NaverPlaceRelevance.filter(
                "부산 금정구 장전동 피부과", "부산 금정구 장전동 피부과", Collections.singletonList(clinic));
        assertFalse(result.accepted());
        assertEquals("area-not-matched", result.rejectionReason);
    }

    @Test public void cityMatchUsesAdministrativeAddressTokensInsteadOfSubstring() {
        PlaceCandidate busanClinic = candidate("해운대피부과", "병원 > 피부과",
                "부산광역시 해운대구 우동 123", "부산광역시 해운대구 해운대로 10");
        PlaceCandidate daeguClinic = candidate("대구피부과", "병원 > 피부과",
                "대구광역시 중구 동성로 123", "대구광역시 중구 동성로 10");

        NaverPlaceRelevance.Result falseSubstringMatch = NaverPlaceRelevance.filter(
                "대구 피부과", "대구 피부과", Collections.singletonList(busanClinic));
        NaverPlaceRelevance.Result exactAdministrativeMatch = NaverPlaceRelevance.filter(
                "대구 피부과", "대구 피부과", Collections.singletonList(daeguClinic));

        assertFalse(falseSubstringMatch.accepted());
        assertEquals("area-not-matched", falseSubstringMatch.rejectionReason);
        assertTrue(exactAdministrativeMatch.accepted());
    }
}
