package com.siny.mobilebasic.assistant;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;

public final class RejectedPlaceRegistryTest {
    private PlaceCandidate clinic(String name, double longitude) {
        return new PlaceCandidate(name, "병원 > 피부과", "부산 금정구 서동 123", "부산 금정구 서동로 10",
                35.2134, longitude);
    }

    @Test public void rejectedCandidateIsExcludedOnSameLogicalRequestRetry() {
        RejectedPlaceRegistry registry = new RejectedPlaceRegistry();
        PlaceCandidate rejected = clinic("이종호피부과", 129.1056);
        PlaceCandidate alternative = clinic("서동맑은피부과", 129.1066);
        registry.reject(7L, "부산 금정구 서동 피부과", rejected);

        assertEquals(Collections.singletonList(alternative), registry.exclude(
                7L, "부산 금정구 서동 피부과", Arrays.asList(rejected, alternative)));
        assertEquals(Collections.emptyList(), registry.exclude(
                7L, "부산 부산진구 서면 피부과", Collections.singletonList(rejected)));
    }

    @Test public void rejectionSurvivesAddingAreaDetailWithinTheSameLogicalRequest() {
        RejectedPlaceRegistry registry = new RejectedPlaceRegistry();
        PlaceCandidate rejected = clinic("이종호피부과", 129.1056);
        registry.reject(12L, "부산 피부과", rejected);

        assertEquals(Collections.emptyList(), registry.exclude(12L, "부산 금정구 서동 피부과",
                Collections.singletonList(rejected)));
        assertEquals(Collections.singletonList(rejected), registry.exclude(13L, "부산 금정구 서동 피부과",
                Collections.singletonList(rejected)));
    }

    @Test public void newLogicalRequestDoesNotInheritOldCandidateRejectionEvenWithSameConditions() {
        RejectedPlaceRegistry registry = new RejectedPlaceRegistry();
        PlaceCandidate candidate = clinic("이종호피부과", 129.1056);
        registry.reject(12L, "부산 금정구 서동 피부과", candidate);

        assertEquals(Collections.singletonList(candidate), registry.exclude(
                13L, "부산 금정구 서동 피부과", Collections.singletonList(candidate)));
    }

    @Test public void minorCoordinateChangesDoNotMakeARejectedPlaceAppearNew() {
        RejectedPlaceRegistry registry = new RejectedPlaceRegistry();
        PlaceCandidate original = clinic("이종호피부과", 129.1056);
        PlaceCandidate samePlace = clinic("이종호피부과", 129.1058);
        registry.reject(3L, "부산 금정구 서동 피부과", original);

        assertEquals(0, registry.exclude(3L, "부산 금정구 서동 피부과",
                Collections.singletonList(samePlace)).size());
    }

    @Test public void sameNameAtDifferentAddressesRemainsASeparateBranch() {
        RejectedPlaceRegistry registry = new RejectedPlaceRegistry();
        PlaceCandidate rejected = clinic("한마음피부과", 129.1056);
        PlaceCandidate otherBranch = new PlaceCandidate("한마음피부과", "병원 > 피부과",
                "부산 금정구 장전동 456", "부산 금정구 장전로 20", 35.2134, 129.1056);
        registry.reject(4L, "부산 피부과", rejected);

        assertEquals(Collections.singletonList(otherBranch), registry.exclude(
                4L, "부산 피부과", Collections.singletonList(otherBranch)));
    }
}
