package com.siny.mobilebasic.assistant;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;

public final class ClovaVoiceClientTest {
    @Test public void postsKoreanTextWithGatewayCredentialsAndReturnsMp3() throws Exception {
        byte[] mp3 = {(byte) 0xff, (byte) 0xfb, (byte) 0x90, 0x64, 1, 2, 3, 4};
        AtomicReference<String> headers = new AtomicReference<>("");
        AtomicReference<String> body = new AtomicReference<>("");
        try (ServerSocket server = new ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"))) {
            Thread listener = new Thread(() -> serveOnce(server, mp3, headers, body), "clova-voice-test-server");
            listener.setDaemon(true);
            listener.start();
            byte[] result = new ClovaVoiceClient("test-id", "test-secret",
                    "http://127.0.0.1:" + server.getLocalPort() + "/tts")
                    .synthesize("부산 금정구 서동 피부과");
            listener.join(3000);
            assertArrayEquals(mp3, result);
            assertTrue(headers.get().toLowerCase(java.util.Locale.ROOT).contains("x-ncp-apigw-api-key-id: test-id"));
            assertTrue(headers.get().toLowerCase(java.util.Locale.ROOT).contains("x-ncp-apigw-api-key: test-secret"));
            assertTrue(body.get().contains("speaker=nara"));
            assertTrue(body.get().contains("speed=2"));
            assertTrue(body.get().contains("%EB%B6%80%EC%82%B0"));
        }
    }

    @Test public void rejectsInvalidTextBeforeNetworkRequest() throws Exception {
        ClovaVoiceClient client = new ClovaVoiceClient("id", "key", "http://127.0.0.1:1/tts");
        try {
            client.synthesize(" ");
            fail("empty speech should be rejected");
        } catch (IOException expected) {
            assertTrue(expected.getMessage().contains("읽을 내용"));
        }
        try {
            client.synthesize("말씀".repeat(ClovaVoiceClient.MAX_TEXT_LENGTH + 1));
            fail("oversized speech should be rejected");
        } catch (IOException expected) {
            assertTrue(expected.getMessage().contains("너무 깁니다"));
        }
    }

    private static void serveOnce(ServerSocket server, byte[] audio, AtomicReference<String> headers,
                                  AtomicReference<String> body) {
        try (Socket socket = server.accept()) {
            socket.setSoTimeout(3000);
            InputStream input = socket.getInputStream();
            ByteArrayOutputStream requestHeaders = new ByteArrayOutputStream();
            int matched = 0;
            while (matched < 4) {
                int value = input.read();
                if (value < 0) throw new IOException("request ended before headers");
                requestHeaders.write(value);
                matched = value == new int[]{13, 10, 13, 10}[matched] ? matched + 1 : value == 13 ? 1 : 0;
            }
            String text = requestHeaders.toString(StandardCharsets.ISO_8859_1.name());
            headers.set(text);
            int length = contentLength(text);
            byte[] payload = new byte[length];
            int offset = 0;
            while (offset < length) {
                int count = input.read(payload, offset, length - offset);
                if (count < 0) throw new IOException("request body ended early");
                offset += count;
            }
            body.set(new String(payload, StandardCharsets.UTF_8));
            OutputStream output = socket.getOutputStream();
            output.write(("HTTP/1.1 200 OK\r\nContent-Type: audio/mpeg\r\nContent-Length: "
                    + audio.length + "\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.ISO_8859_1));
            output.write(audio);
            output.flush();
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    private static int contentLength(String headers) throws IOException {
        for (String line : headers.split("\\r?\\n")) {
            if (line.toLowerCase(java.util.Locale.ROOT).startsWith("content-length:")) {
                return Integer.parseInt(line.substring(line.indexOf(':') + 1).trim());
            }
        }
        throw new IOException("Content-Length is missing");
    }
}
