package com.siny.mobilebasic.assistant;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

public final class NaverPlaceSearchClientTest {
    @Test public void sendsKoreanQueryAndBothHubCredentialsAndParsesSelectableCandidates() throws Exception {
        String query = "부산 금정구 서동 피부과";
        String body = "{\"items\":["
                + "{\"title\":\"이종호피부과\",\"category\":\"병원 > 피부과\","
                + "\"address\":\"부산광역시 금정구 서동 123\","
                + "\"roadAddress\":\"부산광역시 금정구 서동로 10\","
                + "\"mapx\":\"1291056000\",\"mapy\":\"352134000\"},"
                + "{\"title\":\"서동내과\",\"category\":\"병원 > 내과\","
                + "\"address\":\"부산광역시 금정구 서동 456\","
                + "\"roadAddress\":\"부산광역시 금정구 서동로 20\","
                + "\"mapx\":\"1291066000\",\"mapy\":\"352134100\"}]}";
        AtomicReference<String> requestLine = new AtomicReference<>();
        AtomicReference<String> receivedHeaders = new AtomicReference<>("");
        AtomicReference<Throwable> serverFailure = new AtomicReference<>();

        try (ServerSocket server = new ServerSocket(0)) {
            Thread responder = new Thread(() -> {
                try (Socket socket = server.accept()) {
                    BufferedReader reader = new BufferedReader(new InputStreamReader(
                            socket.getInputStream(), StandardCharsets.US_ASCII));
                    requestLine.set(reader.readLine());
                    StringBuilder headers = new StringBuilder();
                    String line;
                    while ((line = reader.readLine()) != null && !line.isEmpty()) headers.append(line).append('\n');
                    receivedHeaders.set(headers.toString());
                    byte[] payload = body.getBytes(StandardCharsets.UTF_8);
                    OutputStream output = socket.getOutputStream();
                    output.write(("HTTP/1.1 200 OK\r\nContent-Type: application/json; charset=utf-8\r\n"
                            + "Content-Length: " + payload.length + "\r\nConnection: close\r\n\r\n")
                            .getBytes(StandardCharsets.US_ASCII));
                    output.write(payload);
                    output.flush();
                } catch (Throwable failure) {
                    serverFailure.set(failure);
                }
            }, "fake-naver-search");
            responder.start();

            List<PlaceCandidate> places = new NaverPlaceSearchClient(
                    "http://127.0.0.1:" + server.getLocalPort() + "/search/v1/local")
                    .search(query, "test-client-id", "test-client-secret");
            responder.join(3000L);

            assertTrue("Fake NAVER endpoint did not finish", !responder.isAlive());
            assertTrue("Fake NAVER endpoint failed: " + serverFailure.get(), serverFailure.get() == null);
            assertTrue(requestLine.get().contains("/search/v1/local?query="
                    + URLEncoder.encode(query, "UTF-8")));
            assertTrue(receivedHeaders.get().contains("X-NCP-APIGW-API-KEY-ID: test-client-id"));
            assertTrue(receivedHeaders.get().contains("X-NCP-APIGW-API-KEY: test-client-secret"));
            assertEquals(2, places.size());
            assertEquals(35.2134, places.get(0).latitude, 0.0000001);
            assertEquals(129.1056, places.get(0).longitude, 0.0000001);
            NaverPlaceRelevance.Result matching = NaverPlaceRelevance.filter(query, query, places);
            assertTrue(matching.rejectionReason, matching.accepted());
            assertEquals(Collections.singletonList(0), matching.indexes);
        }
    }

    @Test public void searchMatchingRetriesCategoryFirstAndStopsAfterVerifiedClinic() throws Exception {
        String wrongCategory = "{\"items\":[{\"title\":\"서동내과\",\"category\":\"병원 > 내과\","
                + "\"address\":\"부산광역시 금정구 서동 456\",\"roadAddress\":\"부산광역시 금정구 서동로 20\","
                + "\"mapx\":\"1291066000\",\"mapy\":\"352134100\"}]}";
        String clinic = "{\"items\":[{\"title\":\"이종호피부과\",\"category\":\"병원 > 피부과\","
                + "\"address\":\"부산광역시 금정구 서동 123\",\"roadAddress\":\"부산광역시 금정구 서동로 10\","
                + "\"mapx\":\"1291056000\",\"mapy\":\"352134000\"}]}";
        AtomicReference<String> firstRequest = new AtomicReference<>();
        AtomicReference<String> secondRequest = new AtomicReference<>();
        AtomicReference<Throwable> serverFailure = new AtomicReference<>();
        try (ServerSocket server = new ServerSocket(0)) {
            Thread responder = new Thread(() -> {
                try {
                    for (int index = 0; index < 2; index++) {
                        try (Socket socket = server.accept()) {
                            BufferedReader reader = new BufferedReader(new InputStreamReader(
                                    socket.getInputStream(), StandardCharsets.US_ASCII));
                            String request = reader.readLine();
                            String line;
                            while ((line = reader.readLine()) != null && !line.isEmpty()) { /* consume request */ }
                            if (index == 0) firstRequest.set(request); else secondRequest.set(request);
                            byte[] payload = (index == 0 ? wrongCategory : clinic).getBytes(StandardCharsets.UTF_8);
                            OutputStream output = socket.getOutputStream();
                            output.write(("HTTP/1.1 200 OK\r\nContent-Type: application/json; charset=utf-8\r\n"
                                    + "Content-Length: " + payload.length + "\r\nConnection: close\r\n\r\n")
                                    .getBytes(StandardCharsets.US_ASCII));
                            output.write(payload);
                            output.flush();
                        }
                    }
                } catch (Throwable failure) {
                    serverFailure.set(failure);
                }
            }, "fake-naver-search-fallback");
            responder.start();

            List<PlaceCandidate> places = new NaverPlaceSearchClient(
                    "http://127.0.0.1:" + server.getLocalPort() + "/search/v1/local")
                    .searchMatching("서동 피부과", "서동 피부과", "서동 피부과",
                            "test-client-id", "test-client-secret");
            responder.join(3000L);

            assertTrue("Fake NAVER endpoint did not finish", !responder.isAlive());
            assertTrue("Fake NAVER endpoint failed: " + serverFailure.get(), serverFailure.get() == null);
            assertTrue(firstRequest.get().contains("query=" + URLEncoder.encode("서동 피부과", "UTF-8")));
            assertTrue(secondRequest.get().contains("query=" + URLEncoder.encode("피부과 서동", "UTF-8")));
            NaverPlaceRelevance.Result matching = NaverPlaceRelevance.filter(
                    "서동 피부과", "서동 피부과", "서동 피부과", places);
            assertTrue(matching.rejectionReason, matching.accepted());
            assertEquals(1, matching.indexes.size());
            assertEquals("이종호피부과", places.get(matching.indexes.get(0)).name);
        }
    }


    @Test public void typedConfirmationCollectsAllSearchVariantsToFindRepeatedNeighborhoods() throws Exception {
        String body = "{\"items\":[{\"title\":\"서동피부과\",\"category\":\"병원 > 피부과\","
                + "\"address\":\"부산광역시 금정구 서동 123\",\"roadAddress\":\"부산광역시 금정구 서동로 10\","
                + "\"mapx\":\"1291056000\",\"mapy\":\"352134000\"}]}";
        List<String> requests = Collections.synchronizedList(new ArrayList<>());
        AtomicReference<Throwable> serverFailure = new AtomicReference<>();
        try (ServerSocket server = new ServerSocket(0)) {
            Thread responder = new Thread(() -> {
                try {
                    for (int i = 0; i < 3; i++) {
                        try (Socket socket = server.accept()) {
                            BufferedReader reader = new BufferedReader(new InputStreamReader(
                                    socket.getInputStream(), StandardCharsets.US_ASCII));
                            requests.add(reader.readLine());
                            String line;
                            while ((line = reader.readLine()) != null && !line.isEmpty()) { /* consume request */ }
                            byte[] payload = body.getBytes(StandardCharsets.UTF_8);
                            OutputStream output = socket.getOutputStream();
                            output.write(("HTTP/1.1 200 OK\r\nContent-Type: application/json; charset=utf-8\r\n"
                                    + "Content-Length: " + payload.length + "\r\nConnection: close\r\n\r\n")
                                    .getBytes(StandardCharsets.US_ASCII));
                            output.write(payload);
                            output.flush();
                        }
                    }
                } catch (Throwable failure) { serverFailure.set(failure); }
            }, "fake-naver-typed-search");
            responder.start();

            List<PlaceCandidate> places = new NaverPlaceSearchClient(
                    "http://127.0.0.1:" + server.getLocalPort() + "/search/v1/local")
                    .searchForTypedConfirmation("서동 피부과", "서동 피부과", "test-client-id", "test-client-secret");
            responder.join(3000L);

            assertTrue("Fake NAVER endpoint did not finish", !responder.isAlive());
            assertTrue("Fake NAVER endpoint failed: " + serverFailure.get(), serverFailure.get() == null);
            assertEquals(3, requests.size());
            assertTrue(requests.get(0).contains("query=" + URLEncoder.encode("서동 피부과", "UTF-8")));
            assertTrue(requests.get(1).contains("query=" + URLEncoder.encode("피부과 서동", "UTF-8")));
            assertTrue(requests.get(2).contains("query=" + URLEncoder.encode("서동 피부과 의원", "UTF-8")));
            assertEquals("duplicate responses are merged", 1, places.size());
        }
    }

    @Test public void http401RemainsAnAuthenticationFailureWhenJsonBodyContainsCode200() throws Exception {
        String body = "{\"errorCode\":\"200\",\"message\":\"not authorized\"}";
        AtomicReference<Throwable> serverFailure = new AtomicReference<>();
        try (ServerSocket server = new ServerSocket(0)) {
            Thread responder = new Thread(() -> {
                try (Socket socket = server.accept()) {
                    BufferedReader reader = new BufferedReader(new InputStreamReader(
                            socket.getInputStream(), StandardCharsets.US_ASCII));
                    String line;
                    while ((line = reader.readLine()) != null && !line.isEmpty()) { /* consume request */ }
                    byte[] payload = body.getBytes(StandardCharsets.UTF_8);
                    OutputStream output = socket.getOutputStream();
                    output.write(("HTTP/1.1 401 Unauthorized\r\nContent-Type: application/json; charset=utf-8\r\n"
                            + "Content-Length: " + payload.length + "\r\nConnection: close\r\n\r\n")
                            .getBytes(StandardCharsets.US_ASCII));
                    output.write(payload);
                    output.flush();
                } catch (Throwable failure) {
                    serverFailure.set(failure);
                }
            }, "fake-naver-unauthorized");
            responder.start();

            java.io.IOException failure = assertThrows(java.io.IOException.class,
                    () -> new NaverPlaceSearchClient("http://127.0.0.1:" + server.getLocalPort() + "/search/v1/local")
                            .search("부산 금정구 서동 피부과", "test-id", "test-secret"));
            responder.join(3000L);

            assertTrue("Fake NAVER endpoint did not finish", !responder.isAlive());
            assertTrue("Fake NAVER endpoint failed: " + serverFailure.get(), serverFailure.get() == null);
            assertTrue("The HTTP status must win over the body errorCode", failure.getMessage().contains("HTTP 401"));
        }
    }

    @Test public void searchHonorsOneTotalDeadlineBeforeRetryCanQueueBehindSlowResponse() throws Exception {
        try (ServerSocket server = new ServerSocket(0)) {
            Thread responder = new Thread(() -> {
                try (Socket socket = server.accept()) {
                    BufferedReader reader = new BufferedReader(new InputStreamReader(
                            socket.getInputStream(), StandardCharsets.US_ASCII));
                    String line;
                    while ((line = reader.readLine()) != null && !line.isEmpty()) { /* consume request */ }
                    Thread.sleep(900L);
                    OutputStream output = socket.getOutputStream();
                    byte[] payload = "{\"items\":[]}".getBytes(StandardCharsets.UTF_8);
                    output.write(("HTTP/1.1 200 OK\r\nContent-Type: application/json; charset=utf-8\r\n"
                            + "Content-Length: " + payload.length + "\r\nConnection: close\r\n\r\n")
                            .getBytes(StandardCharsets.US_ASCII));
                    output.write(payload);
                    output.flush();
                } catch (Exception expectedWhenClientTimesOut) {
                    // Closing the client socket after its deadline is expected.
                }
            }, "slow-naver-response");
            responder.start();

            long started = System.nanoTime();
            assertThrows(SocketTimeoutException.class,
                    () -> new NaverPlaceSearchClient(
                            "http://127.0.0.1:" + server.getLocalPort() + "/search/v1/local", 250)
                            .search("부산 금정구 서동 피부과", "test-id", "test-secret"));
            long elapsedMs = java.util.concurrent.TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
            responder.join(2000L);

            assertTrue("The slow fake server should finish cleanup", !responder.isAlive());
            assertTrue("Search exceeded its single request deadline: " + elapsedMs + "ms", elapsedMs < 750L);
        }
    }

    @Test public void givesAccurateAuthenticationRecoveryWithoutAssumingWhichPartFailed() {
        String message = NaverPlaceSearchClient.formatHttpFailure(401);

        assertTrue(message.contains("HTTP 401"));
        assertTrue(message.contains("Client ID와 Client Secret 한 쌍"));
        assertTrue(message.contains("요청 헤더"));
        assertTrue(message.contains("지역 검색 권한"));
    }

    @Test public void distinguishesGatewayAuthenticationInformationMissingFromInvalidAppCredentials() {
        String missing = "{\"error\":{\"errorCode\":\"200\",\"message\":\"Authentication Failed\","
                + "\"details\":\"Authentication information are missing.\"}}";
        String invalid = "{\"error\":{\"errorCode\":\"200\",\"message\":\"Authentication Failed\","
                + "\"details\":\"Invalid authentication information.\"}}";

        String missingMessage = NaverPlaceSearchClient.formatHttpFailure(401, missing);
        String invalidMessage = NaverPlaceSearchClient.formatHttpFailure(401, invalid);

        assertTrue(missingMessage.contains("이 요청의 인증 정보를 받지 못했습니다"));
        assertTrue(missingMessage.contains("NAVER API HUB의 ‘검색 > 지역’ 권한"));
        assertTrue(missingMessage.contains("CLOVA Voice"));
        assertTrue(invalidMessage.contains("NAVER API HUB의 ‘검색 > 지역’ 권한"));
        assertTrue(invalidMessage.contains("CLOVA Voice"));
    }

    @Test public void doesNotEchoUntrustedAuthenticationErrorBody() {
        String body = "{\"error\":{\"message\":\"Authentication Failed\","
                + "\"details\":\"Invalid key: do-not-display-this-secret\"}}";

        String message = NaverPlaceSearchClient.formatHttpFailure(401, body);

        assertTrue(message.contains("HTTP 401"));
        assertTrue(message.contains("같은 애플리케이션"));
        assertTrue(!message.contains("do-not-display-this-secret"));
    }

    @Test public void showsProviderStatusAndSafeCodeForForbiddenResponse() {
        String message = NaverPlaceSearchClient.formatHttpFailure(403);

        assertTrue(message.contains("HTTP 403"));
        assertTrue(message.contains("지역 검색 권한"));
    }
}
