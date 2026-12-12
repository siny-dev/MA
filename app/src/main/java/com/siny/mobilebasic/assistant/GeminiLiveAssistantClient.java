package com.siny.mobilebasic.assistant;

import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.util.Base64;

import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;
import okio.ByteString;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.Closeable;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/** Streams microphone audio to Gemini and plays its native voice response as it arrives. */
public final class GeminiLiveAssistantClient implements Closeable {
    // OkHttp upgrades the HTTPS request to a secure WebSocket. HttpUrl only accepts HTTP(S).
    private static final String ENDPOINT = "https://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent";
    private static final long MAX_QUEUED_BYTES = 2 * 1024 * 1024;
    private final Object lock = new Object();
    private final OkHttpClient http = new OkHttpClient.Builder()
            .pingInterval(20, TimeUnit.SECONDS)
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .build();
    private final Listener listener;
    private final String apiKey;
    private final ArrayDeque<JSONObject> pending = new ArrayDeque<>();
    private final ExecutorService audioPlayback = Executors.newSingleThreadExecutor(r -> {
        Thread thread = new Thread(r, "ma-live-audio-playback");
        thread.setDaemon(true);
        return thread;
    });
    private final AtomicLong playbackGeneration = new AtomicLong();
    private WebSocket socket;
    private boolean setupComplete;
    private boolean closed;
    private long pendingBytes;
    private AudioTrack audioTrack;
    private final StringBuilder inputTranscript = new StringBuilder();
    private final StringBuilder outputTranscript = new StringBuilder();

    public interface Listener {
        void onReady();
        void onInputTranscription(String text);
        void onOutputTranscription(String text);
        void onFunctionCall(String id, String name, JSONObject args);
        void onTurnComplete();
        void onError(String message);
    }

    public GeminiLiveAssistantClient(String apiKey, Listener listener) {
        if (apiKey == null || apiKey.trim().isEmpty()) throw new IllegalArgumentException("Gemini API key is required");
        if (listener == null) throw new IllegalArgumentException("Listener is required");
        this.apiKey = apiKey.trim();
        this.listener = listener;
    }

    public void connect() {
        synchronized (lock) {
            if (closed || socket != null) return;
            HttpUrl url = HttpUrl.parse(ENDPOINT).newBuilder().addQueryParameter("key", apiKey).build();
            socket = http.newWebSocket(new Request.Builder().url(url).build(), new WebSocketListener() {
                @Override public void onOpen(WebSocket webSocket, Response response) {
                    try {
                        if (!webSocket.send(GeminiLiveProtocol.setupMessage().toString()))
                            fail(webSocket, "Gemini 실시간 대화 설정을 보내지 못했습니다.");
                    } catch (JSONException e) {
                        fail(webSocket, "Gemini 실시간 대화 설정을 만들지 못했습니다.");
                    }
                }

                @Override public void onMessage(WebSocket webSocket, String text) {
                    receive(text);
                }

                @Override public void onMessage(WebSocket webSocket, ByteString bytes) {
                    receive(bytes.utf8());
                }

                @Override public void onFailure(WebSocket webSocket, Throwable error, Response response) {
                    int status = response == null ? 0 : response.code();
                    String message = status == 401 || status == 403
                            ? "Gemini API 키의 Live 음성 권한을 확인해 주세요."
                            : status == 429
                            ? "Gemini 실시간 음성 사용 한도에 도달했습니다."
                            : status == 503 || status == 1011
                            ? "Gemini 실시간 음성이 잠시 바쁩니다. 잠깐 뒤 다시 말씀해 주세요."
                            : status > 0 ? "Gemini 실시간 대화에 연결하지 못했습니다 (HTTP " + status + ")."
                            : "Gemini 실시간 대화 연결이 끊겼습니다. 인터넷 연결을 확인해 주세요.";
                    fail(webSocket, message);
                }

                @Override public void onClosed(WebSocket webSocket, int code, String reason) {
                    if (!closed)
                        fail(webSocket, code == 1000
                                ? "Gemini 실시간 대화 연결이 끝났습니다. 다시 눌러 주세요."
                                : "Gemini 실시간 대화가 종료되었습니다. 다시 눌러 주세요.");
                }
            });
        }
    }

    public void startUserTurn() {
        synchronized (lock) {
            inputTranscript.setLength(0);
            outputTranscript.setLength(0);
        }
        interruptOutput();
        connect();
        try { send(GeminiLiveProtocol.activityMessage(true)); }
        catch (JSONException e) { fail("Gemini 음성 대화를 시작하지 못했습니다."); }
    }

    public void sendPcmChunk(byte[] pcm) {
        if (pcm == null || pcm.length == 0) return;
        try { send(GeminiLiveProtocol.audioMessage(pcm)); }
        catch (JSONException e) { fail("마이크 음성을 실시간으로 보내지 못했습니다."); }
    }

    public void endUserTurn() {
        try { send(GeminiLiveProtocol.activityMessage(false)); }
        catch (JSONException e) { fail("음성 입력을 끝내지 못했습니다."); }
    }

    public String latestInputTranscript() {
        synchronized (lock) { return inputTranscript.toString().trim(); }
    }

    public String latestOutputTranscript() {
        synchronized (lock) { return outputTranscript.toString().trim(); }
    }

    public void sendToolResponse(String id, String name, JSONObject response) {
        try { send(GeminiLiveProtocol.toolResponse(id, name, response)); }
        catch (JSONException e) { fail("MA 검색 결과를 AI에 돌려보내지 못했습니다."); }
    }

    public void interruptOutput() {
        playbackGeneration.incrementAndGet();
        AudioTrack active = audioTrack;
        if (active != null) {
            try { active.pause(); active.flush(); active.play(); }
            catch (IllegalStateException ignored) { }
        }
    }

    private void send(JSONObject message) {
        synchronized (lock) {
            if (closed) return;
            if (setupComplete && socket != null) {
                if (!socket.send(message.toString())) fail("Gemini 실시간 연결로 음성을 보내지 못했습니다.");
                return;
            }
            long size = message.toString().length() * 2L;
            if (pendingBytes + size > MAX_QUEUED_BYTES) {
                fail("Gemini 연결 대기 중 음성 입력이 너무 길어졌습니다. 다시 눌러 짧게 말씀해 주세요.");
                return;
            }
            pending.addLast(message);
            pendingBytes += size;
        }
    }

    private void receive(String raw) {
        try {
            JSONObject message = new JSONObject(raw);
            if (message.has("setupComplete")) {
                synchronized (lock) {
                    setupComplete = true;
                    while (!pending.isEmpty() && socket != null && !closed) {
                        JSONObject queued = pending.removeFirst();
                        pendingBytes -= queued.toString().length() * 2L;
                        if (!socket.send(queued.toString())) throw new IOException("WebSocket send failed");
                    }
                }
                listener.onReady();
            }
            JSONObject server = message.optJSONObject("serverContent");
            if (server != null) {
                JSONObject input = server.optJSONObject("inputTranscription");
                if (input != null) appendTranscript(inputTranscript, input.optString("text", ""), true);
                JSONObject output = server.optJSONObject("outputTranscription");
                if (output != null) appendTranscript(outputTranscript, output.optString("text", ""), false);
                JSONObject modelTurn = server.optJSONObject("modelTurn");
                JSONArray parts = modelTurn == null ? null : modelTurn.optJSONArray("parts");
                if (parts != null) for (int i = 0; i < parts.length(); i++) {
                    JSONObject part = parts.optJSONObject(i);
                    JSONObject inline = part == null ? null : part.optJSONObject("inlineData");
                    if (inline != null && inline.has("data")) playAudio(Base64.decode(inline.optString("data"), Base64.DEFAULT));
                }
                if (server.optBoolean("interrupted", false)) interruptOutput();
                if (server.optBoolean("turnComplete", false)) listener.onTurnComplete();
            }
            JSONObject toolCall = message.optJSONObject("toolCall");
            JSONArray calls = toolCall == null ? null : toolCall.optJSONArray("functionCalls");
            if (calls != null) for (int i = 0; i < calls.length(); i++) {
                JSONObject call = calls.optJSONObject(i);
                if (call == null) continue;
                listener.onFunctionCall(call.optString("id", ""), call.optString("name", ""),
                        call.optJSONObject("args") == null ? new JSONObject() : call.optJSONObject("args"));
            }
            JSONObject error = message.optJSONObject("error");
            if (error != null) fail("Gemini 실시간 음성 오류: " + error.optString("message", "요청을 처리하지 못했습니다."));
        } catch (Exception e) {
            fail("Gemini 실시간 응답을 읽지 못했습니다.");
        }
    }

    private void appendTranscript(StringBuilder target, String chunk, boolean input) {
        if (chunk == null || chunk.trim().isEmpty()) return;
        String text;
        synchronized (lock) {
            String previous = target.toString();
            String next = chunk.trim();
            if (next.startsWith(previous)) target.setLength(0);
            else if (previous.endsWith(next)) return;
            else if (!previous.isEmpty()) target.append(' ');
            target.append(next);
            text = target.toString().trim();
        }
        if (input) listener.onInputTranscription(text);
        else listener.onOutputTranscription(text);
    }

    private void playAudio(byte[] pcm) {
        if (pcm == null || pcm.length == 0) return;
        long generation = playbackGeneration.get();
        try {
            audioPlayback.execute(() -> {
                AudioTrack active;
                synchronized (lock) {
                    if (closed || generation != playbackGeneration.get()) return;
                    if (audioTrack == null) {
                        int minimum = AudioTrack.getMinBufferSize(24000, AudioFormat.CHANNEL_OUT_MONO,
                                AudioFormat.ENCODING_PCM_16BIT);
                        int size = Math.max(minimum, 48000);
                        audioTrack = new AudioTrack.Builder()
                                .setAudioAttributes(new AudioAttributes.Builder()
                                        .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
                                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                                .setAudioFormat(new AudioFormat.Builder().setSampleRate(24000)
                                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                                .setBufferSizeInBytes(size)
                                .setTransferMode(AudioTrack.MODE_STREAM).build();
                    }
                    active = audioTrack;
                    if (active.getPlayState() != AudioTrack.PLAYSTATE_PLAYING) active.play();
                }
                int offset = 0;
                try {
                    while (offset < pcm.length && generation == playbackGeneration.get()) {
                        int written = active.write(pcm, offset, pcm.length - offset, AudioTrack.WRITE_BLOCKING);
                        if (written <= 0) break;
                        offset += written;
                    }
                } catch (IllegalStateException ignored) {
                    // Interruption or activity teardown may release the track during a write.
                }
            });
        } catch (RuntimeException ignored) {
            // A response arriving while the screen is closing must not crash the app.
        }
    }

    private void fail(String message) {
        fail(null, message);
    }

    private void fail(WebSocket failedSocket, String message) {
        WebSocket toCancel;
        synchronized (lock) {
            if (closed) return;
            if (failedSocket != null && socket != failedSocket) return;
            pending.clear();
            pendingBytes = 0;
            setupComplete = false;
            toCancel = socket;
            socket = null;
        }
        if (toCancel != null) toCancel.cancel();
        listener.onError(message);
    }

    @Override public void close() {
        WebSocket active;
        synchronized (lock) {
            if (closed) return;
            closed = true;
            pending.clear();
            pendingBytes = 0;
            active = socket;
            socket = null;
            setupComplete = false;
            if (audioTrack != null) {
                try { audioTrack.pause(); audioTrack.flush(); audioTrack.release(); }
                catch (IllegalStateException ignored) { }
                audioTrack = null;
            }
        }
        playbackGeneration.incrementAndGet();
        audioPlayback.shutdownNow();
        if (active != null) active.close(1000, "MA closed");
        http.dispatcher().cancelAll();
        http.connectionPool().evictAll();
    }
}
