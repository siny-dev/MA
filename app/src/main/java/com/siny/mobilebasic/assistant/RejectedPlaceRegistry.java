package com.siny.mobilebasic.assistant;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Keeps explicitly rejected NAVER candidates out for the lifetime of one logical destination task. */
public final class RejectedPlaceRegistry {
    private static final int MAX_REQUESTS = 8;
    private static final int MAX_REJECTIONS_PER_REQUEST = 8;
    private final LinkedHashMap<String, Set<String>> rejected = new LinkedHashMap<>();

    public synchronized void reject(long requestId, String request, PlaceCandidate candidate) {
        String requestKey = requestKey(requestId, request);
        if (requestKey.isEmpty() || candidate == null) return;
        Set<String> places = rejected.computeIfAbsent(requestKey, key -> new LinkedHashSet<>());
        places.add(placeKey(candidate));
        while (places.size() > MAX_REJECTIONS_PER_REQUEST)
            places.remove(places.iterator().next());
        while (rejected.size() > MAX_REQUESTS)
            rejected.remove(rejected.keySet().iterator().next());
    }

    public synchronized List<PlaceCandidate> exclude(long requestId, String request,
                                                      List<PlaceCandidate> candidates) {
        if (candidates == null || candidates.isEmpty()) return new ArrayList<>();
        Set<String> places = rejected.get(requestKey(requestId, request));
        if (places == null || places.isEmpty()) return new ArrayList<>(candidates);
        List<PlaceCandidate> remaining = new ArrayList<>();
        for (PlaceCandidate candidate : candidates) {
            if (candidate != null && !places.contains(placeKey(candidate))) remaining.add(candidate);
        }
        return remaining;
    }

    public synchronized void clear() { rejected.clear(); }

    private static String placeKey(PlaceCandidate candidate) {
        String address = candidate.roadAddress.isEmpty() ? candidate.address
                : candidate.address + "|" + candidate.roadAddress;
        return normalize(candidate.name) + "|" + normalize(address) + "|" + normalize(candidate.category);
    }

    private static String requestKey(long requestId, String request) {
        // Conditions can be refined during a clarification. Keying by the full text would
        // let a rejected place return as soon as the user adds a district or neighborhood.
        return requestId <= 0L ? "" : Long.toString(requestId);
    }

    private static String normalize(String value) {
        if (value == null) return "";
        return Normalizer.normalize(value, Normalizer.Form.NFKC)
                .toLowerCase(Locale.ROOT)
                .replaceAll("[^가-힣a-z0-9]", "");
    }
}
