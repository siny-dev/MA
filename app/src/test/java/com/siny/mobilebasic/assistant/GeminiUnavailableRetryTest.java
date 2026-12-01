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

public final class GeminiUnavailableRetryTest {
    private static final String SUCCESS = "{\"candidates\":[{\"content\":{" +
            "\"parts\":[{\"text\":\"OK\"}]}}]}";
    private static final String UNAVAILABLE =
            "{\"error\":{\"status\":\"UNAVAILABLE\",\"message\":\"temporarily overloaded\"}}";

    @Test public void retriesTwo503ResponsesWithIncreasingWaitsThenReturnsTheActualResponse() throws Exception {
        List<Integer> statuses = Arrays.asList(503, 503, 200);
        AtomicInteger requestCount = new AtomicInteger();
        List<Long> waits = new ArrayList<>();
        GeminiAssistantClient client = new GeminiAssistantClient("unit-test-key", url -> {
            int index = requestCount.getAndIncrement();
            int status = statuses.get(index);
            return new FakeConnection(url, status, status == 200 ? SUCCESS : UNAVAILABLE);
        }, waits::add);

        assertEquals("OK", client.generate(new JSONObject()));
        assertEquals(3, requestCount.get());
        assertEquals(2, waits.size());
        assertTrue(waits.get(0) >= 900L);
        assertTrue(waits.get(1) >= 1700L);
        assertTrue(waits.get(1) > waits.get(0));
    }

    @Test public void reportsServiceBusyAfterTheBoundedRetryLimit() {
        AtomicInteger requestCount = new AtomicInteger();
        List<Long> waits = new ArrayList<>();
        GeminiAssistantClient client = new GeminiAssistantClient("unit-test-key", url -> {
            requestCount.incrementAndGet();
            return new FakeConnection(url, 503, UNAVAILABLE);
        }, waits::add);

        IOException error = assertThrows(IOException.class, () -> client.generate(new JSONObject()));

        assertTrue(error.getMessage().contains("일시적으로 혼잡"));
        assertTrue(error.getMessage().contains("HTTP 503"));
        assertEquals(4, requestCount.get());
        assertEquals(3, waits.size());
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

    @Test public void retriesOneSocketTimeoutAndUsesTheLongerAudioDeadline() throws Exception {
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
        assertEquals(1, waits.size());
        assertTrue(waits.get(0) >= 900L);
        assertEquals(60000, connections.get(0).getReadTimeout());
        assertEquals(60000, connections.get(1).getReadTimeout());
    }

    @Test public void reportsTimeoutInPlainKoreanAfterItsSingleRetry() {
        AtomicInteger requestCount = new AtomicInteger();
        GeminiAssistantClient client = new GeminiAssistantClient("unit-test-key", url -> {
            requestCount.incrementAndGet();
            return new FakeConnection(url, 200, SUCCESS,
                    new SocketTimeoutException("simulated response timeout"));
        }, ignored -> { });

        IOException error = assertThrows(IOException.class,
                () -> client.generate(new JSONObject(), GeminiAssistantClient.AUDIO_READ_TIMEOUT_MS));

        assertTrue(error.getMessage().contains("응답이 늦어졌어요"));
        assertEquals(2, requestCount.get());
    }

    private static final class FakeConnection extends HttpURLConnection {
        private final int status;
        private final byte[] body;
        private final ByteArrayOutputStream request = new ByteArrayOutputStream();
        private final IOException responseFailure;

        FakeConnection(URL url, int status, String body) {
            this(url, status, body, null);
        }

        FakeConnection(URL url, int status, String body, IOException responseFailure) {
            super(url);
            this.status = status;
            this.body = body.getBytes(StandardCharsets.UTF_8);
            this.responseFailure = responseFailure;
        }

        @Override public void connect() { }
        @Override public void disconnect() { }
        @Override public boolean usingProxy() { return false; }
        @Override public OutputStream getOutputStream() { return request; }
        @Override public int getResponseCode() throws IOException {
            if (responseFailure != null) throw responseFailure;
            return status;
        }
        @Override public InputStream getInputStream() { return new ByteArrayInputStream(body); }
        @Override public InputStream getErrorStream() { return new ByteArrayInputStream(body); }
    }
}
