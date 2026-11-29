package com.siny.mobilebasic.assistant;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

/** Synthesizes short Korean assistant replies with NAVER CLOVA Voice. */
public final class ClovaVoiceClient {
    static final String ENDPOINT = "https://naveropenapi.apigw.ntruss.com/tts-premium/v1/tts";
    static final int MAX_TEXT_LENGTH = 2000;
    private static final int MAX_AUDIO_BYTES = 8 * 1024 * 1024;
    private final String keyId;
    private final String key;
    private final String endpoint;

    public ClovaVoiceClient(String keyId, String key) {
        this(keyId, key, ENDPOINT);
    }

    ClovaVoiceClient(String keyId, String key, String endpoint) {
        if (empty(keyId) || empty(key)) throw new IllegalArgumentException("NAVER API credentials are required");
        if (empty(endpoint)) throw new IllegalArgumentException("CLOVA Voice endpoint is required");
        this.keyId = keyId.trim();
        this.key = key.trim();
        this.endpoint = endpoint;
    }

    public byte[] synthesize(String text) throws IOException {
        if (text == null || text.trim().isEmpty()) throw new IOException("음성으로 읽을 내용이 없습니다.");
        String normalized = text.trim();
        if (normalized.length() > MAX_TEXT_LENGTH) throw new IOException("음성 안내가 너무 깁니다.");

        byte[] body = requestBody(normalized).getBytes(StandardCharsets.UTF_8);
        HttpURLConnection connection = (HttpURLConnection) new URL(endpoint).openConnection();
        try {
            connection.setRequestMethod("POST");
            connection.setDoOutput(true);
            connection.setConnectTimeout(7000);
            connection.setReadTimeout(12000);
            connection.setRequestProperty("X-NCP-APIGW-API-KEY-ID", keyId);
            connection.setRequestProperty("X-NCP-APIGW-API-KEY", key);
            connection.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8");
            connection.setRequestProperty("Accept", "audio/mpeg");
            connection.setFixedLengthStreamingMode(body.length);
            try (OutputStream output = connection.getOutputStream()) { output.write(body); }

            int status = connection.getResponseCode();
            String contentType = connection.getContentType();
            if (status < 200 || status >= 300) {
                String detail = readText(connection.getErrorStream());
                throw new IOException("CLOVA 음성 합성 연결에 실패했습니다 (HTTP " + status + ")."
                        + (detail.isEmpty() ? "" : " " + detail));
            }
            if (contentType == null || !contentType.toLowerCase(java.util.Locale.ROOT).startsWith("audio/"))
                throw new IOException("CLOVA 음성 합성 응답이 오디오 형식이 아닙니다.");
            byte[] audio = readBytes(connection.getInputStream());
            if (!looksLikeMpeg(audio)) throw new IOException("CLOVA 음성 파일이 비어 있거나 올바르지 않습니다.");
            return audio;
        } finally {
            connection.disconnect();
        }
    }

    static String requestBody(String text) throws IOException {
        return "speaker=nara&volume=0&speed=2&pitch=0&format=mp3&text=" + encode(text);
    }

    private static String encode(String value) throws IOException {
        try { return URLEncoder.encode(value, StandardCharsets.UTF_8.name()); }
        catch (java.io.UnsupportedEncodingException impossible) { throw new IOException("UTF-8 encoding failed", impossible); }
    }

    private static byte[] readBytes(InputStream input) throws IOException {
        try (InputStream in = input; ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int count;
            while ((count = in.read(buffer)) != -1) {
                if (out.size() + count > MAX_AUDIO_BYTES) throw new IOException("CLOVA 음성 파일이 너무 큽니다.");
                out.write(buffer, 0, count);
            }
            return out.toByteArray();
        }
    }

    private static String readText(InputStream input) throws IOException {
        if (input == null) return "";
        try (InputStream in = input; ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[1024];
            int count;
            while ((count = in.read(buffer)) != -1) {
                if (out.size() + count > 16 * 1024) break;
                out.write(buffer, 0, count);
            }
            return out.toString(StandardCharsets.UTF_8.name()).replaceAll("\\s+", " ").trim();
        }
    }

    private static boolean looksLikeMpeg(byte[] bytes) {
        if (bytes == null || bytes.length < 4) return false;
        if (bytes[0] == 'I' && bytes[1] == 'D' && bytes[2] == '3') return true;
        return (bytes[0] & 0xff) == 0xff && (bytes[1] & 0xe0) == 0xe0;
    }

    private static boolean empty(String value) { return value == null || value.trim().isEmpty(); }
}
