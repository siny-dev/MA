package com.siny.mobilebasic.assistant;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Deterministic guardrails around model ranking of NAVER Local Search results. */
public final class NaverPlaceRelevance {
    private static final Pattern ADMIN_AREA = Pattern.compile(
            "[가-힣0-9]+(?:특별자치시|특별시|광역시|자치시|특별자치도|자치도|도|시|군|구|읍|면|동|리)|[가-힣]+[0-9]+가");
    private static final Pattern ADMIN_TOKEN = Pattern.compile("[가-힣0-9]+");
    private static final List<String> SHORT_CITIES = Arrays.asList(
            "서울", "부산", "대구", "인천", "광주", "대전", "울산", "세종",
            "경기", "강원", "충북", "충남", "전북", "전남", "경북", "경남", "제주");
    private static final List<String> MEDICAL_CATEGORIES = Arrays.asList(
            "피부과", "정형외과", "이비인후과", "산부인과", "소아청소년과", "소아과",
            "치과", "안과", "내과", "비뇨기과", "신경외과", "정신건강의학과", "약국", "병원");

    private NaverPlaceRelevance() { }

    public static String preflight(String userRequest, String searchQuery) {
        return preflight(userRequest, searchQuery, "");
    }

    public static String preflight(String userRequest, String searchQuery, String latestUtterance) {
        return preflight(userRequest, searchQuery, latestUtterance, "");
    }

    public static String preflight(String userRequest, String searchQuery, String latestUtterance,
                                   String previousRequest) {
        String request = safe(userRequest) + " " + safe(searchQuery);
        String compactRequest = compact(request);
        if (compactRequest.contains("전문의")) return "qualification-unverified";
        if (hasAmbiguousAreaReplacement(latestUtterance)) return "area-clarification-required";
        boolean placeTypeUnderstood = !requiredMedicalCategory(compactRequest).isEmpty()
                || hasExplicitNamedMedicalPlace(compactRequest)
                || hasExplicitNonMedicalPlaceType(compactRequest);
        if (safe(previousRequest).trim().isEmpty() && isAreaOnlySpeech(latestUtterance)
                && !placeTypeUnderstood)
            return "destination-required";
        String category = requiredMedicalCategory(compactRequest);
        if (areaTokens(request).isEmpty() && !hasExplicitNamedMedicalPlace(compactRequest) && (!category.isEmpty()
                || compactRequest.contains("근처") || compactRequest.contains("주변")
                || compactRequest.contains("가까운") || compactRequest.contains("가까이")
                || hasNearbyIntent(latestUtterance)))
            return "area-required";
        return "";
    }

    private static boolean isAreaOnlySpeech(String utterance) {
        String residue = compact(utterance);
        List<String> areas = areaTokens(utterance);
        if (areas.isEmpty()) return false;
        for (String area : areas) residue = residue.replace(compact(area), "");
        residue = residue.replaceAll("(으로가자|로가자|가자|가고싶어요|가고싶어|갑시다|"
                + "로안내해주세요|으로안내해주세요|로안내해줘|으로안내해줘|안내해주세요|안내해줘|"
                + "데려다주세요|데려다줘|있는|목적지|)$", "");
        residue = residue.replaceAll("(으로|에서|에|로|가|은|는|이|의|을|를|도|만)+", "");
        return residue.isEmpty();
    }

    /** Do not let a model's stale query restore a removed region or imply an unavailable location. */
    public static String resolveSearchQuery(String previousRequest, String latestUtterance,
                                            String resolvedRequest, String modelSearchQuery) {
        if (mustAskForArea(latestUtterance))
            return safe(resolvedRequest).trim();
        String query = removeAreaTerms(modelSearchQuery,
                areasToRemove(previousRequest, latestUtterance));
        if (requiredMedicalCategory(compact(resolvedRequest)).isEmpty()
                && hasExplicitNonMedicalPlaceType(latestUtterance)) {
            for (String category : MEDICAL_CATEGORIES) query = query.replace(category, " ");
            query = query.replaceAll("\\s+", " ").trim();
        }
        List<String> allowedAreas = areaTokens(resolvedRequest);
        List<String> unsupportedAreas = new ArrayList<>();
        for (String area : areaTokens(query)) {
            if (!allowedAreas.contains(area)) unsupportedAreas.add(area);
        }
        query = removeAreaTerms(query, unsupportedAreas);
        return preserveRequiredSearchTerms(resolvedRequest, query);
    }

    /** Preserve explicit spoken geography and place type if the model shortens its query. */
    public static String preserveRequiredSearchTerms(String userRequest, String searchQuery) {
        String query = safe(searchQuery).trim();
        List<String> required = areaTokens(userRequest);
        List<String> explicitPlaces = explicitPlaceTerms(userRequest);
        required.removeIf(area -> SHORT_CITIES.contains(area)
                && explicitPlaces.stream().anyMatch(place -> place.startsWith(area)));
        String category = requiredMedicalCategory(compact(userRequest));
        boolean categoryContainedInNamedPlace = explicitPlaces.stream()
                .anyMatch(place -> compact(place).endsWith(compact(category)));
        if (required.isEmpty() && category.isEmpty() && explicitPlaces.isEmpty()) return query;
        if (!category.isEmpty() && !categoryContainedInNamedPlace) required.add(category);

        // Keep useful business names and descriptive search terms from the model, while
        // rebuilding explicit area/category terms in the user's original order.
        List<String> extra = new ArrayList<>();
        for (String token : query.split("\\s+")) {
            String normalized = compact(token);
            if (normalized.isEmpty()) continue;
            boolean compositeSuffix = false;
            for (String place : explicitPlaces) {
                if (compact(place).endsWith(normalized) && !compact(place).equals(normalized)) {
                    compositeSuffix = true;
                    break;
                }
            }
            if (compositeSuffix) continue;
            boolean alreadyRequired = false;
            for (String term : required) {
                String requiredTerm = compact(term);
                if (normalized.equals(requiredTerm)
                        || (SHORT_CITIES.contains(requiredTerm) && normalized.startsWith(requiredTerm))) {
                    alreadyRequired = true;
                    break;
                }
            }
            if (!alreadyRequired) extra.add(token);
        }
        for (String place : explicitPlaces) {
            boolean present = false;
            for (String token : query.split("\\s+")) {
                if (compact(token).equals(compact(place))) { present = true; break; }
            }
            if (!present) extra.add(0, place);
        }
        required.addAll(extra);
        return String.join(" ", required);
    }

    /** Search variants keep requested category and area; result acceptance still uses strict filtering. */
    public static List<String> searchQueryVariants(String userRequest, String searchQuery) {
        LinkedHashSet<String> variants = new LinkedHashSet<>();
        String primary = preserveRequiredSearchTerms(userRequest, searchQuery).replaceAll("\\s+", " ").trim();
        if (!primary.isEmpty()) variants.add(primary);

        String category = requiredMedicalCategory(compact(userRequest));
        List<String> areas = areaTokens(userRequest);
        List<String> explicitPlaces = explicitPlaceTerms(userRequest);
        areas.removeIf(area -> SHORT_CITIES.contains(area)
                && explicitPlaces.stream().anyMatch(place -> place.startsWith(area)));
        if (category.isEmpty() || areas.isEmpty()) return new ArrayList<>(variants);

        String areaTerms = String.join(" ", areas);
        String extraTerms = removeAreaTerms(primary, areas)
                .replaceAll("(?i)" + Pattern.quote(category), " ")
                .replaceAll("\\s+", " ").trim();
        variants.add((category + " " + areaTerms + " " + extraTerms).trim());
        variants.add((areaTerms + " " + category + " 의원 " + extraTerms).trim());
        return new ArrayList<>(variants);
    }

    /** Keeps an explicitly active medical condition when a short clarification answer supplies only an area. */
    public static String resolveActiveRequest(String previousRequest, String latestUtterance,
                                              String modelResolvedRequest) {
        String resolved = safe(modelResolvedRequest).trim();
        String latest = compact(latestUtterance);
        int marker = replacementMarkerIndex(safe(latestUtterance));
        String activeUtterance = marker < 0 ? latest
                : compact(safe(latestUtterance).substring(marker + replacementMarkerLength(
                        safe(latestUtterance), marker)));
        String explicitCategory = lastMedicalCategory(activeUtterance);
        if (!explicitCategory.isEmpty()) {
            String resolvedCategory = lastMedicalCategory(compact(resolved));
            if (!explicitCategory.equals(resolvedCategory)) {
                for (String category : MEDICAL_CATEGORIES) {
                    if (!category.equals(explicitCategory))
                        resolved = resolved.replace(category, " ");
                }
                resolved = resolved.replaceAll("\\s+", " ").trim();
                resolved = appendTerm(resolved, explicitCategory);
            }
        } else if (hasExplicitNonMedicalPlaceType(activeUtterance)) {
            for (String category : MEDICAL_CATEGORIES) resolved = resolved.replace(category, " ");
            resolved = resolved.replaceAll("\\s+", " ").trim();
        } else {
            String previousCategory = lastMedicalCategory(compact(previousRequest));
            if (!previousCategory.isEmpty() && lastMedicalCategory(compact(resolved)).isEmpty()
                    && !hasExplicitNonMedicalPlaceType(activeUtterance))
                resolved = appendTerm(resolved, previousCategory);
        }
        List<String> removedAreas = areasToRemove(previousRequest, latestUtterance);
        if (!removedAreas.isEmpty()) resolved = removeAreaTerms(resolved, removedAreas);
        if (mustAskForArea(latestUtterance)) {
            resolved = removeAreaTerms(resolved, areaTokens(resolved));
        } else {
            List<String> previousAreas = areaTokens(previousRequest);
            List<String> spokenAreas = marker < 0 ? areaTokens(latestUtterance)
                    : replacementAreas(latestUtterance);
            if (previousAreas.isEmpty()) {
                if (spokenAreas.isEmpty()) {
                    resolved = removeAreaTerms(resolved, areaTokens(resolved));
                } else {
                    List<String> modelOnlyAreas = new ArrayList<>();
                    for (String area : areaTokens(resolved)) {
                        if (!spokenAreas.contains(area)) modelOnlyAreas.add(area);
                    }
                    resolved = removeAreaTerms(resolved, modelOnlyAreas);
                }
            }
            List<String> requiredAreas = activeAreas(previousRequest, latestUtterance, removedAreas);
            for (String area : requiredAreas) {
                if (!areaTokens(resolved).contains(area))
                    resolved = insertAreaTermInOrder(resolved, area, requiredAreas);
            }
        }
        return removeRedundantCityBeforeComposite(resolved, shortCityPlaceTerms(latestUtterance));
    }

    private static String removeRedundantCityBeforeComposite(String request, List<String> places) {
        String result = safe(request);
        for (String place : places) {
            for (String city : SHORT_CITIES) {
                if (!place.startsWith(city) || place.length() == city.length()) continue;
                result = result.replaceAll("(?<![가-힣0-9])" + Pattern.quote(city)
                        + "\\s+(?=" + Pattern.quote(place) + "(?![가-힣0-9]))", " ");
            }
        }
        return result.replaceAll("\\s+", " ").trim();
    }

    private static boolean mustAskForArea(String latestUtterance) {
        String latest = safe(latestUtterance);
        String compactLatest = compact(latest);
        if (hasNearbyIntent(compactLatest) && areaTokens(latest).isEmpty()) return true;
        int replacement = replacementMarkerIndex(latest);
        if (replacement < 0) return false;
        String after = latest.substring(replacement + replacementMarkerLength(latest, replacement));
        return areaTokens(after).isEmpty() && !areaTokens(latest.substring(0, replacement)).isEmpty();
    }

    /** A narrower region after excluding its only named parent cannot safely be searched alone. */
    private static boolean hasAmbiguousAreaReplacement(String latestUtterance) {
        String latest = safe(latestUtterance);
        int marker = replacementMarkerIndex(latest);
        if (marker < 0) return false;
        List<String> excluded = areaTokens(latest.substring(0, marker));
        List<String> replacement = replacementAreas(latest);
        boolean excludedCity = false;
        boolean replacementNamesCity = false;
        for (String area : excluded) if (SHORT_CITIES.contains(area)) excludedCity = true;
        for (String area : replacement) if (SHORT_CITIES.contains(area)) replacementNamesCity = true;
        return excludedCity && !replacement.isEmpty() && !replacementNamesCity
                && broadestAreaLevel(replacement) > 0;
    }

    private static boolean hasExplicitNamedMedicalPlace(String request) {
        return !namedMedicalPlaces(request).isEmpty();
    }

    private static List<String> namedMedicalPlaces(String request) {
        List<String> places = new ArrayList<>();
        String particle = "(?:으로|에서|에|을|를|가|은|는|이|의|도|만|$|[\\s,·])";
        for (String city : SHORT_CITIES) {
            Pattern pattern = Pattern.compile("(?<![가-힣0-9])" + Pattern.quote(city)
                    + "(?:대학교|대학|대)병원(?=" + particle + ")");
            Matcher matcher = pattern.matcher(safe(request));
            while (matcher.find()) addArea(places, matcher.group());
        }
        return places;
    }

    private static List<String> explicitPlaceTerms(String request) {
        LinkedHashSet<String> places = new LinkedHashSet<>(shortCityPlaceTerms(request));
        places.addAll(namedMedicalPlaces(request));
        return new ArrayList<>(places);
    }

    private static List<String> areasToRemove(String previousRequest, String latestUtterance) {
        String latest = safe(latestUtterance);
        int marker = replacementMarkerIndex(latest);
        List<String> previous = areaTokens(previousRequest);
        List<String> excluded = marker < 0 ? Collections.emptyList()
                : areaTokens(latest.substring(0, marker));
        List<String> replacement = marker < 0 ? areaTokens(latest) : replacementAreas(latest);
        if (replacement.isEmpty()) {
            if (!excluded.isEmpty()) return previous.isEmpty() ? excluded : previous;
            return Collections.emptyList();
        }
        int replacementLevel = broadestAreaLevel(replacement);
        List<String> remove = new ArrayList<>();
        for (String previousArea : previous) {
            boolean explicitlyExcluded = excluded.contains(previousArea)
                    || isDescendantAreaOfAny(previousArea, excluded);
            boolean supersededByReplacement = !replacement.contains(previousArea)
                    && areaLevel(previousArea) >= replacementLevel;
            if (explicitlyExcluded || supersededByReplacement) remove.add(previousArea);
        }
        for (String area : excluded) {
            if (!replacement.contains(area) && !remove.contains(area)) remove.add(area);
        }
        return remove;
    }

    /** Keeps broader parent areas when the user narrows a city to a district or neighborhood. */
    private static List<String> activeAreas(String previousRequest, String latestUtterance,
                                            List<String> removedAreas) {
        List<String> active = new ArrayList<>();
        for (String previous : areaTokens(previousRequest)) {
            if (removedAreas == null || !removedAreas.contains(previous)) addArea(active, previous);
        }
        int marker = replacementMarkerIndex(safe(latestUtterance));
        List<String> spoken = marker < 0 ? areaTokens(latestUtterance) : replacementAreas(latestUtterance);
        for (String area : spoken) addArea(active, area);
        return active;
    }

    private static void addArea(List<String> areas, String area) {
        if (area != null && !area.trim().isEmpty() && !areas.contains(area)) areas.add(area);
    }

    private static boolean isDescendantAreaOfAny(String area, List<String> ancestors) {
        int level = areaLevel(area);
        if (level <= 0) return false;
        for (String ancestor : ancestors) {
            if (areaLevel(ancestor) < level) return true;
        }
        return false;
    }

    private static int broadestAreaLevel(List<String> areas) {
        int level = Integer.MAX_VALUE;
        for (String area : areas) level = Math.min(level, areaLevel(area));
        return level == Integer.MAX_VALUE ? 0 : level;
    }

    private static int areaLevel(String area) {
        if (SHORT_CITIES.contains(area)) return 0;
        if (area.endsWith("읍") || area.endsWith("면") || area.endsWith("동") || area.endsWith("리"))
            return 2;
        return 1;
    }

    private static String insertAreaTermInOrder(String request, String area, List<String> orderedAreas) {
        int areaIndex = orderedAreas.indexOf(area);
        int insertAt = -1;
        for (String existing : areaTokens(request)) {
            int existingIndex = orderedAreas.indexOf(existing);
            if (existingIndex > areaIndex) {
                insertAt = safe(request).indexOf(existing);
                if (insertAt >= 0) break;
            }
        }
        if (insertAt < 0) {
            String category = requiredMedicalCategory(compact(request));
            insertAt = category.isEmpty() ? safe(request).length() : safe(request).lastIndexOf(category);
        }
        String value = safe(request);
        String before = value.substring(0, Math.max(0, insertAt)).trim();
        String after = value.substring(Math.max(0, insertAt)).trim();
        return (before + " " + area + " " + after).trim().replaceAll("\\s+", " ");
    }

    private static List<String> replacementAreas(String latestUtterance) {
        String latest = safe(latestUtterance);
        int marker = replacementMarkerIndex(latest);
        if (marker < 0) return Collections.emptyList();
        int afterIndex = marker + replacementMarkerLength(latest, marker);
        return areaTokens(latest.substring(afterIndex));
    }

    private static boolean hasNearbyIntent(String value) {
        String compact = compact(value);
        return compact.contains("근처") || compact.contains("주변")
                || compact.contains("가까운") || compact.contains("가까이");
    }

    private static int replacementMarkerIndex(String value) {
        int index = -1;
        for (String marker : Arrays.asList("말고", "아니라", "대신")) {
            int found = value.indexOf(marker);
            if (found >= 0 && (index < 0 || found < index)) index = found;
        }
        return index;
    }

    private static int replacementMarkerLength(String value, int index) {
        for (String marker : Arrays.asList("말고", "아니라", "대신"))
            if (value.startsWith(marker, index)) return marker.length();
        return 0;
    }

    private static String removeAreaTerms(String request, List<String> areas) {
        if (areas == null || areas.isEmpty()) return safe(request).trim();
        Set<String> remove = new LinkedHashSet<>(areas);
        Matcher matcher = ADMIN_AREA.matcher(safe(request));
        StringBuffer output = new StringBuffer();
        while (matcher.find()) {
            String replacement = remove.contains(canonicalArea(matcher.group())) ? " " : matcher.group();
            matcher.appendReplacement(output, Matcher.quoteReplacement(replacement));
        }
        matcher.appendTail(output);
        String result = output.toString();
        for (String city : SHORT_CITIES) {
            if (remove.contains(city)) {
                result = result.replaceAll("(?<![가-힣0-9])" + Pattern.quote(city)
                        + "(?![가-힣0-9])", " ");
            }
        }
        return result.replaceAll("\\s+", " ").trim();
    }

    private static String lastMedicalCategory(String request) {
        String result = "";
        int lastIndex = -1;
        for (String category : MEDICAL_CATEGORIES) {
            int index = request.lastIndexOf(compact(category));
            if (index > lastIndex) {
                lastIndex = index;
                result = category;
            }
        }
        return result;
    }

    private static boolean hasExplicitNonMedicalPlaceType(String request) {
        for (String type : Arrays.asList("역", "공항", "시장", "마트", "편의점", "주민센터",
                "우체국", "은행", "카페", "식당", "학교", "교회", "집")) {
            if (request.contains(compact(type))) return true;
        }
        return false;
    }

    private static String appendTerm(String request, String term) {
        return request.isEmpty() ? term : request + " " + term;
    }

    /**
     * Candidate gate for typed searches. Exact category/address matches remain preferred; when
     * NAVER labels a real clinic only as a generic hospital/clinic, surface it for explicit user
     * confirmation instead of ending the flow with a false "no specialty" result.
     */
    public static Result filterForTypedConfirmation(String userRequest, List<PlaceCandidate> places) {
        String request = safe(userRequest).trim();
        if (request.isEmpty()) return Result.rejected("destination-required");
        String preflight = preflight(request, request);
        if ("qualification-unverified".equals(preflight)) return Result.rejected(preflight);
        List<String> requestedAreas = areaTokens(request);
        if (requestedAreas.isEmpty()) return Result.rejected("area-required");

        Result exact = filter(request, request, request, places);
        if (!exact.accepted() && !"category-not-verified".equals(exact.rejectionReason)) return exact;

        String requestedCategory = requiredMedicalCategory(compact(request));
        if (requestedCategory.isEmpty()) return exact;
        List<Integer> possible = new ArrayList<>();
        if (exact.accepted()) possible.addAll(exact.indexes);
        for (int i = 0; i < places.size(); i++) {
            if (possible.contains(i)) continue;
            PlaceCandidate place = places.get(i);
            if (!hasAllAreas(place, requestedAreas)) continue;
            if (hasMedicalCategory(place, requestedCategory)
                    || isGenericMedicalProvider(place, requestedCategory)) possible.add(i);
        }
        return possible.isEmpty() ? exact : Result.accepted(possible);
    }

    private static boolean isGenericMedicalProvider(PlaceCandidate place, String requestedCategory) {
        String metadata = compact(place.name + " " + place.category);
        for (String category : MEDICAL_CATEGORIES) {
            if (category.equals(requestedCategory) || category.equals("병원")) continue;
            if (metadata.contains(compact(category))) return false;
        }
        if (requestedCategory.equals("약국")) return false;
        return metadata.contains("병원") || metadata.contains("의원") || metadata.contains("의료")
                || metadata.contains("클리닉") || metadata.contains("clinic") || metadata.contains("hospital");
    }

    public static Result filter(String userRequest, String searchQuery, List<PlaceCandidate> places) {
        return filter(userRequest, searchQuery, userRequest, places);
    }

    /** Use the raw spoken phrase to distinguish a destination from a nearby-search anchor. */
    public static Result filter(String userRequest, String searchQuery, String latestUtterance,
                                List<PlaceCandidate> places) {
        String request = safe(userRequest) + " " + safe(searchQuery);
        String compactRequest = compact(request);

        // NAVER Local Search provides place/category/address data, not physician credential proof.
        String preflight = preflight(userRequest, searchQuery);
        if (!preflight.isEmpty()) return Result.rejected(preflight);

        String requiredMedicalCategory = requiredMedicalCategory(compactRequest);
        List<String> requiredAreas = areaTokens(request);
        requiredAreas.removeIf(area -> SHORT_CITIES.contains(area)
                && explicitPlaceTerms(userRequest).stream().anyMatch(place -> place.startsWith(area)));
        boolean latestUtteranceHasNearbyIntent = hasNearbyIntent(compact(latestUtterance));
        boolean nearbySearch = latestUtteranceHasNearbyIntent
                || hasNearbyIntent(compact(userRequest));
        List<String> requiredPlaceAnchors = nearbySearch
                ? Collections.emptyList() : explicitPlaceTerms(userRequest);
        String requiredNearbyPlaceType = nearbySearch ? requiredNearbyPlaceType(compactRequest) : "";
        List<Integer> eligible = new ArrayList<>();
        boolean categoryMatched = false;
        for (int i = 0; i < places.size(); i++) {
            PlaceCandidate place = places.get(i);
            if (!requiredMedicalCategory.isEmpty() && !hasMedicalCategory(place, requiredMedicalCategory)) continue;
            if (!requiredNearbyPlaceType.isEmpty() && !hasPlaceType(place, requiredNearbyPlaceType)) continue;
            categoryMatched = true;
            if (!hasAllAreas(place, requiredAreas)) continue;
            if (!hasAllPlaceAnchors(place, requiredPlaceAnchors)) continue;
            eligible.add(i);
        }
        if (eligible.isEmpty()) {
            if (!categoryMatched) return Result.rejected("category-not-verified");
            if (!requiredAreas.isEmpty()) return Result.rejected("area-not-matched");
            return Result.rejected("no-matching-place");
        }
        return Result.accepted(eligible);
    }

    private static String requiredNearbyPlaceType(String request) {
        String[][] aliases = {
                {"카페", "카페", "커피전문점"},
                {"식당", "식당", "음식점", "맛집", "밥집"},
                {"약국", "약국"},
                {"은행", "은행"},
                {"시장", "시장"},
                {"마트", "마트"},
                {"편의점", "편의점"}
        };
        for (String[] group : aliases) {
            for (String alias : group) {
                if (request.contains(compact(alias))) return group[0];
            }
        }
        return "";
    }

    private static boolean hasPlaceType(PlaceCandidate place, String requiredType) {
        String metadata = compact(place.name + " " + place.category);
        switch (requiredType) {
            case "카페": return metadata.contains("카페") || metadata.contains("커피전문점");
            case "식당": return metadata.contains("식당") || metadata.contains("음식점")
                    || metadata.contains("맛집") || metadata.contains("밥집");
            default: return metadata.contains(compact(requiredType));
        }
    }

    private static String requiredMedicalCategory(String request) {
        for (String category : MEDICAL_CATEGORIES) {
            if (request.contains(compact(category))) return category;
        }
        return "";
    }

    private static boolean hasMedicalCategory(PlaceCandidate place, String requested) {
        String metadata = compact(place.category + " " + place.name);
        if (requested.equals("소아과") || requested.equals("소아청소년과"))
            return metadata.contains("소아과") || metadata.contains("소아청소년과");
        if (requested.equals("병원")) return metadata.contains("병원") || metadata.contains("의원");
        return metadata.contains(compact(requested));
    }

    private static List<String> areaTokens(String request) {
        Set<String> areas = new LinkedHashSet<>();
        Matcher matcher = ADMIN_AREA.matcher(request);
        while (matcher.find()) addArea(areas, matcher.group());
        String text = safe(request);
        for (String city : SHORT_CITIES) {
            Pattern shortCity = Pattern.compile("(?<![가-힣0-9])" + Pattern.quote(city)
                    + "(?=역|대|에서|으로|에|은|는|이|의|로|$|[\\s,·])");
            if (shortCity.matcher(text).find()) addArea(areas, city);
        }
        List<String> result = new ArrayList<>(areas);
        result.sort((left, right) -> Integer.compare(safe(request).indexOf(left), safe(request).indexOf(right)));
        return result;
    }

    private static List<String> shortCityPlaceTerms(String request) {
        List<String> terms = new ArrayList<>();
        String particle = "(?:으로|에서|에|을|를|가|은|는|이|의|도|만|\\s+근처|\\s+주변|$|[\\s,·])";
        for (String city : SHORT_CITIES) {
            Pattern composite = Pattern.compile("(?<![가-힣0-9])" + Pattern.quote(city)
                    + "(?:역|대)(?=" + particle + ")");
            Matcher matcher = composite.matcher(safe(request));
            while (matcher.find()) addArea(terms, matcher.group());
        }
        return terms;
    }

    private static void addArea(Set<String> areas, String value) {
        String canonical = canonicalArea(value);
        if (!canonical.isEmpty()) areas.add(canonical);
    }

    private static String canonicalArea(String area) {
        for (String city : SHORT_CITIES) {
            if (area.equals(city) || area.startsWith(city + "특별시") || area.startsWith(city + "광역시")
                    || area.startsWith(city + "특별자치시") || area.startsWith(city + "특별자치도")
                    || area.equals(city + "시") || area.equals(city + "도")) return city;
        }
        if (area.equals("충청북도")) return "충북";
        if (area.equals("충청남도")) return "충남";
        if (area.equals("전라북도")) return "전북";
        if (area.equals("전라남도")) return "전남";
        if (area.equals("경상북도")) return "경북";
        if (area.equals("경상남도")) return "경남";
        return compact(area);
    }

    private static boolean hasAllAreas(PlaceCandidate place, List<String> areas) {
        if (areas.isEmpty()) return true;
        String address = place.address + " " + place.roadAddress;
        List<String> addressTokens = new ArrayList<>();
        Matcher matcher = ADMIN_TOKEN.matcher(address);
        while (matcher.find()) addressTokens.add(matcher.group());
        String compactAddress = compact(address);
        for (String required : areas) {
            if (SHORT_CITIES.contains(required)) {
                boolean cityMatched = false;
                for (String token : addressTokens) {
                    if (canonicalArea(compact(token)).equals(required)) {
                        cityMatched = true;
                        break;
                    }
                }
                if (!cityMatched) return false;
                continue;
            }
            boolean found = false;
            for (String token : addressTokens) {
                String normalized = compact(token);
                if (normalized.equals(required)) { found = true; break; }
                // Permit road names such as 서동로 when the requested neighborhood is 서동.
                if (required.endsWith("동") && normalized.equals(required + "로")) { found = true; break; }
            }
            if (!found) return false;
        }
        return true;
    }

    private static boolean hasAllPlaceAnchors(PlaceCandidate place, List<String> anchors) {
        if (anchors.isEmpty()) return true;
        String metadata = anchorComparable(place.name + " " + place.category + " "
                + place.address + " " + place.roadAddress);
        String normalizedName = anchorComparable(place.name);
        for (String anchor : anchors) {
            String normalizedAnchor = anchorComparable(anchor);
            if (hasExplicitNamedMedicalPlace(anchor)) {
                if (!normalizedName.startsWith(normalizedAnchor)) return false;
            } else if (!metadata.contains(normalizedAnchor)) {
                return false;
            }
        }
        return true;
    }

    private static String anchorComparable(String value) {
        return compact(value).replace("대학교", "대");
    }

    private static String compact(String value) {
        return safe(value).replaceAll("[^가-힣0-9]", "");
    }

    private static String safe(String value) { return value == null ? "" : value; }

    public static final class Result {
        public final List<Integer> indexes;
        public final String rejectionReason;

        private Result(List<Integer> indexes, String rejectionReason) {
            this.indexes = Collections.unmodifiableList(new ArrayList<>(indexes));
            this.rejectionReason = rejectionReason;
        }

        private static Result accepted(List<Integer> indexes) { return new Result(indexes, ""); }
        private static Result rejected(String reason) { return new Result(Collections.emptyList(), reason); }
        public boolean accepted() { return !indexes.isEmpty(); }
    }
}
