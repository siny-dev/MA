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
        assertEquals(3, requestCount.get());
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

    private static final class FakeConnection extends HttpURLConnection {
        private final int status;
        private final byte[] body;
        private final ByteArrayOutputStream request = new ByteArrayOutputStream();

        FakeConnection(URL url, int status, String body) {
            super(url);
            this.status = status;
            this.body = body.getBytes(StandardCharsets.UTF_8);
        }

        @Override public void connect() { }
        @Override public void disconnect() { }
        @Override public boolean usingProxy() { return false; }
        @Override public OutputStream getOutputStream() { return request; }
        @Override public int getResponseCode() { return status; }
        @Override public InputStream getInputStream() { return new ByteArrayInputStream(body); }
        @Override public InputStream getErrorStream() { return new ByteArrayInputStream(body); }
    }
}
