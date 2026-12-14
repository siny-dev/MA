package com.siny.mobilebasic.assistant;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/** NAVER API HUB local search. Only returned address and WGS84 coordinates become candidates. */
public final class NaverPlaceSearchClient {
    private static final String ENDPOINT = "https://naverapihub.apigw.ntruss.com/search/v1/local";
    private static final int CONNECT_TIMEOUT_MS = 6_000;
    private static final int SEARCH_TIMEOUT_MS = 10_000;
    private final String endpoint;
    private final int searchTimeoutMs;

    public NaverPlaceSearchClient() { this(ENDPOINT, SEARCH_TIMEOUT_MS); }

    NaverPlaceSearchClient(String endpoint) {
        this(endpoint, SEARCH_TIMEOUT_MS);
    }

    NaverPlaceSearchClient(String endpoint, int searchTimeoutMs) {
        if (endpoint == null || endpoint.trim().isEmpty()) throw new IllegalArgumentException("Search endpoint required");
        if (searchTimeoutMs <= 0) throw new IllegalArgumentException("Search timeout must be positive");
        this.endpoint = endpoint.trim();
        this.searchTimeoutMs = searchTimeoutMs;
    }

    public List<PlaceCandidate> search(String query, String keyId, String key) throws IOException {
        if (query == null || query.trim().isEmpty()) throw new IOException("검색할 목적지가 비어 있습니다.");
        if (empty(keyId) || empty(key)) throw new IOException("NAVER API HUB 설정이 필요합니다.");
        String url = endpoint + "?query=" + URLEncoder.encode(query.trim(), "UTF-8")
                + "&display=5&start=1&sort=random&format=json";
        long deadlineNanos = System.nanoTime() + java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(searchTimeoutMs);
        HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
        try {
            connection.setRequestMethod("GET");
            connection.setConnectTimeout(Math.min(CONNECT_TIMEOUT_MS, searchTimeoutMs));
            connection.setReadTimeout(searchTimeoutMs);
            connection.setRequestProperty("Accept", "application/json");
            connection.setRequestProperty("X-NCP-APIGW-API-KEY-ID", keyId.trim());
            connection.setRequestProperty("X-NCP-APIGW-API-KEY", key.trim());
            connection.connect();
            connection.setReadTimeout(remainingTimeoutMs(deadlineNanos));
            int status = connection.getResponseCode();
            InputStream bodyStream = status >= 200 && status < 300
                    ? connection.getInputStream() : connection.getErrorStream();
            String body = read(bodyStream, connection, deadlineNanos);
            if (status < 200 || status >= 300) throw new IOException(formatHttpFailure(status, body));
            JSONArray items;
            try { items = new JSONObject(body).optJSONArray("items"); }
            catch (JSONException e) { throw new IOException("NAVER 장소 검색 응답을 읽지 못했습니다.", e); }
            List<PlaceCandidate> candidates = new ArrayList<>();
            if (items == null) return candidates;
            for (int i = 0; i < items.length(); i++) {
                try {
                    PlaceCandidate candidate = PlaceCandidate.fromNaver(items.getJSONObject(i));
                    if (!containsEquivalent(candidates, candidate)) candidates.add(candidate);
                } catch (JSONException | RuntimeException ignored) {
                    // An incomplete result without a verified coordinate/address cannot be navigated to.
                }
            }
            return candidates;
        } finally {
            connection.disconnect();
        }
    }

    /** Retry narrow medical searches with alternate word order when the first result page has no verified match. */
    public List<PlaceCandidate> searchMatching(String userRequest, String searchQuery,
                                               String latestUtterance, String keyId, String key)
            throws IOException {
        List<PlaceCandidate> combined = new ArrayList<>();
        List<String> queries = NaverPlaceRelevance.searchQueryVariants(userRequest, searchQuery);
        for (String query : queries) {
            List<PlaceCandidate> response = search(query, keyId, key);
            for (PlaceCandidate candidate : response) {
                if (!containsEquivalent(combined, candidate)) combined.add(candidate);
            }
            if (NaverPlaceRelevance.filter(userRequest, searchQuery, latestUtterance, combined).accepted())
                break;
        }
        return combined;
    }

    /** Collects all query variants for typed place disambiguation, including repeated city/neighborhood names. */
    public List<PlaceCandidate> searchForTypedConfirmation(String userRequest, String searchQuery,
                                                           String keyId, String key) throws IOException {
        List<PlaceCandidate> combined = new ArrayList<>();
        for (String query : NaverPlaceRelevance.searchQueryVariants(userRequest, searchQuery)) {
            for (PlaceCandidate candidate : search(query, keyId, key)) {
                if (!containsEquivalent(combined, candidate)) combined.add(candidate);
            }
        }
        return combined;
    }

    private static boolean containsEquivalent(List<PlaceCandidate> items, PlaceCandidate candidate) {
        for (PlaceCandidate item : items) {
            if (item.name.equals(candidate.name) && item.displayAddress().equals(candidate.displayAddress())) return true;
        }
        return false;
    }

    private static String read(InputStream input, HttpURLConnection connection, long deadlineNanos) throws IOException {
        if (input == null) return "";
        try (InputStream in = input; ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int count;
            while (true) {
                connection.setReadTimeout(remainingTimeoutMs(deadlineNanos));
                count = in.read(buffer);
                if (count == -1) break;
                if (out.size() + count > 1024 * 1024) throw new IOException("NAVER 검색 응답이 너무 큽니다.");
                out.write(buffer, 0, count);
            }
            return out.toString(StandardCharsets.UTF_8.name());
        }
    }

    private static int remainingTimeoutMs(long deadlineNanos) throws java.net.SocketTimeoutException {
        long remainingNanos = deadlineNanos - System.nanoTime();
        if (remainingNanos <= 0L) throw new java.net.SocketTimeoutException("NAVER 장소 검색 시간 제한 초과");
        long remainingMs = java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(remainingNanos);
        return (int) Math.max(1L, Math.min(Integer.MAX_VALUE, remainingMs));
    }

    static String formatHttpFailure(int status) {
        // Do not expose the gateway's nested errorCode as an HTTP status. NAVER can return
        // errorCode=200 inside a body whose actual HTTP response is 401.
        if (status == 401) {
            return "NAVER API 인증 실패 (HTTP 401). NAVER API HUB에서 같은 앱의 Client ID와 Client Secret 한 쌍, "
                    + "요청 헤더, 지역 검색 권한을 확인해 주세요.";
        }
        if (status == 403) {
            return "NAVER API 접근 거부 (HTTP 403"
                    + "). NAVER API HUB 앱의 지역 검색 권한과 서비스 이용 상태를 확인해 주세요.";
        }
        if (status == 429) return "NAVER 장소 검색 호출 한도를 넘었습니다. 잠시 뒤 다시 검색해 주세요.";
        if (status >= 500) return "NAVER 장소 검색 서버가 응답하지 않습니다 (HTTP " + status + "). 잠시 뒤 다시 검색해 주세요.";
        return "NAVER 장소 검색에 실패했습니다 (HTTP " + status + "). 검색어와 API 권한을 확인해 주세요.";
    }

    /** Converts only known authentication-response categories into user-safe guidance. */
    static String formatHttpFailure(int status, String responseBody) {
        if (status != 401) return formatHttpFailure(status);
        String authText = authenticationText(responseBody);
        if (authText.contains("missing") || authText.contains("not provided")
                || authText.contains("not present")) {
            return "NAVER API HUB가 이 요청의 인증 정보를 받지 못했습니다 (HTTP 401). "
                    + "MA에는 ID와 Secret이 저장되어 요청했지만, NAVER API HUB의 ‘검색 > 지역’ 권한이 켜진 "
                    + "같은 애플리케이션에서 발급한 인증 정보인지 확인해야 합니다. "
                    + "AI·NAVER/CLOVA Voice 앱의 인증 정보는 지역 검색용이 아닙니다.";
        }
        if (authText.contains("invalid") || authText.contains("authentication failed")
                || authText.contains("unauthorized")) {
            return "NAVER API HUB가 인증을 거부했습니다 (HTTP 401). "
                    + "NAVER API HUB의 ‘검색 > 지역’ 권한이 켜진 같은 애플리케이션에서 발급한 Client ID·Secret인지 확인해야 합니다. "
                    + "AI·NAVER/CLOVA Voice 앱의 인증 정보는 지역 검색용이 아닙니다.";
        }
        return formatHttpFailure(status);
    }

    private static String authenticationText(String responseBody) {
        if (responseBody == null || responseBody.trim().isEmpty()) return "";
        try {
            JSONObject root = new JSONObject(responseBody);
            JSONObject error = root.optJSONObject("error");
            StringBuilder text = new StringBuilder();
            if (error != null) {
                text.append(error.optString("message", "")).append(' ')
                        .append(error.optString("details", ""));
            } else {
                text.append(root.optString("message", "")).append(' ')
                        .append(root.optString("details", ""))
                        .append(' ').append(root.optString("errorMessage", ""));
            }
            return text.toString().toLowerCase(java.util.Locale.ROOT);
        } catch (JSONException ignored) {
            return "";
        }
    }

    private static boolean empty(String value) { return value == null || value.trim().isEmpty(); }
}
