package com.siny.mobilebasic.assistant;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.assertThrows;

import org.json.JSONObject;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

public final class GeminiUnavailableRetryTest {
    private static final String SUCCESS = "{\"candidates\":[{\"content\":{" +
            "\"parts\":[{\"text\":\"OK\"}]}}]}";
    private static final String UNAVAILABLE =
            "{\"error\":{\"status\":\"UNAVAILABLE\",\"message\":\"temporarily overloaded\"}}";

    @Test public void switchesToTheAudioCapableFallbackAfterPrimaryModelRemainsUnavailable() throws Exception {
        List<Integer> statuses = Arrays.asList(503, 503, 200);
        AtomicInteger requestCount = new AtomicInteger();
        List<Long> waits = new ArrayList<>();
        List<String> requestedModels = new ArrayList<>();
        GeminiAssistantClient client = new GeminiAssistantClient("unit-test-key", url -> {
            requestedModels.add(url.getPath());
            int index = requestCount.getAndIncrement();
            int status = statuses.get(index);
            return new FakeConnection(url, status, status == 200 ? SUCCESS : UNAVAILABLE);
        }, waits::add);

        assertEquals("OK", client.generate(new JSONObject()));
        assertEquals(3, requestCount.get());
        assertEquals(1, waits.size());
        assertTrue(waits.get(0) >= 900L);
        assertTrue(requestedModels.get(0).contains("gemini-3.8-flash:generateContent"));
        assertTrue(requestedModels.get(2).contains("gemini-3.6-flash:generateContent"));
    }

    @Test public void recordedAudioStillProducesAParsedTurnAfterPrimaryModel503() throws Exception {
        AtomicInteger requestCount = new AtomicInteger();
        List<String> requestedModels = new ArrayList<>();
        List<byte[]> requestBodies = new ArrayList<>();
        String structuredTurn = "{\"transcript\":\"부산 금정구 서동 피부과\","
                + "\"kind\":\"search\",\"requestAction\":\"new\","
                + "\"resolvedRequest\":\"부산 금정구 서동 피부과\","
                + "\"searchQuery\":\"부산 금정구 서동 피부과\",\"reply\":\"피부과를 찾아볼게요.\"}";
        String voiceResponse = "{\"candidates\":[{\"content\":{\"parts\":[{\"text\":"
                + JSONObject.quote(structuredTurn) + "}]}}]}";
        GeminiAssistantClient client = new GeminiAssistantClient("unit-test-key", url -> {
            requestedModels.add(url.getPath());
            int attempt = requestCount.getAndIncrement();
            return new FakeConnection(url, attempt < 2 ? 503 : 200,
                    attempt < 2 ? UNAVAILABLE : voiceResponse, null, requestBodies);
        }, ignored -> { });

        GeminiAssistantClient.VoiceUnderstanding result = client.understandAudio(
                "", null, new byte[44], java.util.Collections.emptyList());

        assertEquals("부산 금정구 서동 피부과", result.transcript);
        assertEquals("부산 금정구 서동 피부과", result.interpretation.searchQuery);
        assertEquals(3, requestCount.get());
        assertTrue(requestedModels.get(2).contains("gemini-3.6-flash:generateContent"));
        String fallbackRequest = new String(requestBodies.get(2), StandardCharsets.UTF_8);
        assertTrue(fallbackRequest.contains("\"inline_data\""));
        assertTrue(fallbackRequest.contains("audio/wav"));
    }

    @Test public void reportsServiceBusyAfterTheBoundedRetryLimit() {
        AtomicInteger requestCount = new AtomicInteger();
        List<Long> waits = new ArrayList<>();
        GeminiAssistantClient client = new GeminiAssistantClient("unit-test-key", url -> {
            requestCount.incrementAndGet();
            return new FakeConnection(url, 503, UNAVAILABLE);
        }, waits::add);

        IOException error = assertThrows(IOException.class, () -> client.generate(new JSONObject()));

        assertTrue(error.getMessage().contains("응답이 지연되어"));
        assertTrue(error.getMessage().contains("대체 AI"));
        assertEquals(4, requestCount.get());
        assertEquals(2, waits.size());
    }

    @Test public void doesNotRetryAuthenticationErrors() {
        AtomicInteger requestCount = new AtomicInteger();
        List<Long> waits = new ArrayList<>();
        GeminiAssistantClient client = new GeminiAssistantClient("unit-test-key", url -> {
            requestCount.incrementAndGet();
            return new FakeConnection(url, 403, "{\"error\":{\"status\":\"PERMISSION_DENIED\"}}");
        }, waits::add);

        IOException error = assertThrows(IOException.class, () -> client.generate(new JSONObject()));

        assertEquals("Gemini API 키 권한을 확인해 주세요.", error.getMessage());
        assertEquals(1, requestCount.get());
        assertTrue(waits.isEmpty());
    }

    @Test public void switchesToFallbackOnAudioTimeoutWithoutRepeatingTheSlowPrimaryRequest() throws Exception {
        AtomicInteger requestCount = new AtomicInteger();
        List<Long> waits = new ArrayList<>();
        List<FakeConnection> connections = new ArrayList<>();
        GeminiAssistantClient client = new GeminiAssistantClient("unit-test-key", url -> {
            FakeConnection connection;
            if (requestCount.getAndIncrement() == 0) {
                connection = new FakeConnection(url, 200, SUCCESS,
                        new SocketTimeoutException("simulated response timeout"));
            } else {
                connection = new FakeConnection(url, 200, SUCCESS);
            }
            connections.add(connection);
            return connection;
        }, waits::add);

        assertEquals("OK", client.generate(new JSONObject(), GeminiAssistantClient.AUDIO_READ_TIMEOUT_MS));

        assertEquals(2, requestCount.get());
        assertTrue(waits.isEmpty());
        assertEquals(30000, connections.get(0).getReadTimeout());
        assertEquals(30000, connections.get(1).getReadTimeout());
        assertTrue(connections.get(1).getURL().getPath().contains("gemini-3.6-flash"));
    }

    @Test public void reportsTimeoutAfterThePrimaryAndFallbackAudioDeadlines() {
        AtomicInteger requestCount = new AtomicInteger();
        GeminiAssistantClient client = new GeminiAssistantClient("unit-test-key", url -> {
            requestCount.incrementAndGet();
            return new FakeConnection(url, 200, SUCCESS,
                    new SocketTimeoutException("simulated response timeout"));
        }, ignored -> { });

        IOException error = assertThrows(IOException.class,
                () -> client.generate(new JSONObject(), GeminiAssistantClient.AUDIO_READ_TIMEOUT_MS));

        assertTrue(error.getMessage().contains("대체 AI까지 시도"));
        assertEquals(2, requestCount.get());
    }

    @Test public void cancellationDisconnectsAnInFlightRequestSoANewUtteranceCanTakePriority() throws Exception {
        CountDownLatch responseStarted = new CountDownLatch(1);
        CountDownLatch disconnected = new CountDownLatch(1);
        AtomicReference<IOException> failure = new AtomicReference<>();
        GeminiAssistantClient client = new GeminiAssistantClient("unit-test-key", url ->
                new HttpURLConnection(url) {
                    @Override public void connect() { }
                    @Override public boolean usingProxy() { return false; }
                    @Override public void disconnect() { disconnected.countDown(); }
                    @Override public OutputStream getOutputStream() { return new ByteArrayOutputStream(); }
                    @Override public int getResponseCode() throws IOException {
                        responseStarted.countDown();
                        try {
                            if (!disconnected.await(3, TimeUnit.SECONDS)) return 200;
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            throw new IOException("interrupted", e);
                        }
                        throw new IOException("disconnected for a newer voice request");
                    }
                    @Override public InputStream getInputStream() { return new ByteArrayInputStream(SUCCESS.getBytes(StandardCharsets.UTF_8)); }
                }, ignored -> { });

        Thread oldRequest = new Thread(() -> {
            try { client.generate(new JSONObject()); }
            catch (IOException e) { failure.set(e); }
        }, "simulated-old-voice-request");
        oldRequest.start();
        assertTrue("the simulated user request should reach the network wait", responseStarted.await(1, TimeUnit.SECONDS));

        client.cancel();
        oldRequest.join(1000L);

        assertTrue("cancelling should release the old network request", !oldRequest.isAlive());
        assertTrue("the active HTTP connection should be disconnected", disconnected.getCount() == 0L);
        assertTrue("the interrupted old request should not produce a valid AI answer", failure.get() != null);
    }

    @Test public void aRequestCancelledBeforeItStartsDoesNotOpenTheNetwork() {
        AtomicInteger requestCount = new AtomicInteger();
        GeminiAssistantClient client = new GeminiAssistantClient("unit-test-key", url -> {
            requestCount.incrementAndGet();
            return new FakeConnection(url, 200, SUCCESS);
        }, ignored -> { });
        client.cancel();

        IOException error = assertThrows(IOException.class, () -> client.generate(new JSONObject()));

        assertTrue(error.getMessage().contains("취소"));
        assertEquals(0, requestCount.get());
    }

    private static final class FakeConnection extends HttpURLConnection {
        private final int status;
        private final byte[] body;
        private final ByteArrayOutputStream request = new ByteArrayOutputStream();
        private final IOException responseFailure;
        private final List<byte[]> requestBodies;

        FakeConnection(URL url, int status, String body) {
            this(url, status, body, null, null);
        }

        FakeConnection(URL url, int status, String body, IOException responseFailure) {
            this(url, status, body, responseFailure, null);
        }

        FakeConnection(URL url, int status, String body, IOException responseFailure,
                       List<byte[]> requestBodies) {
            super(url);
            this.status = status;
            this.body = body.getBytes(StandardCharsets.UTF_8);
            this.responseFailure = responseFailure;
            this.requestBodies = requestBodies;
        }

        @Override public void connect() { }
        @Override public void disconnect() { }
        @Override public boolean usingProxy() { return false; }
        @Override public OutputStream getOutputStream() {
            return new OutputStream() {
                @Override public void write(int value) { request.write(value); }
                @Override public void write(byte[] value, int offset, int length) {
                    request.write(value, offset, length);
                }
                @Override public void close() {
                    if (requestBodies != null) requestBodies.add(request.toByteArray());
                }
            };
        }
        @Override public int getResponseCode() throws IOException {
            if (responseFailure != null) throw responseFailure;
            return status;
        }
        @Override public InputStream getInputStream() { return new ByteArrayInputStream(body); }
        @Override public InputStream getErrorStream() { return new ByteArrayInputStream(body); }
    }
}
