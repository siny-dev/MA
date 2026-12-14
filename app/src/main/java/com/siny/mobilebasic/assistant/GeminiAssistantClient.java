package com.siny.mobilebasic.assistant;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.net.URL;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicReference;

/** Uses Google's Gemini free tier for Korean intent, place ranking, and audio transcription. */
public final class GeminiAssistantClient {
    private static final String ENDPOINT_PREFIX = "https://generativelanguage.googleapis.com/v1beta/models/";
    private static final String MODELS_ENDPOINT = "https://generativelanguage.googleapis.com/v1beta/models?pageSize=1";
    private static final String PRIMARY_MODEL = "gemini-3.8-flash";
    // A service outage on the preferred model should not strand a spoken request.
    // Gemini 3.6 Flash also accepts audio input and structured text output.
    private static final String FALLBACK_MODEL = "gemini-3.6-flash";
    private static final int MAX_UNAVAILABLE_RETRIES_PER_MODEL = 1;
    private static final int MAX_TIMEOUT_RETRIES = 1;
    private static final long INITIAL_RETRY_DELAY_MS = 800L;
    static final int DEFAULT_READ_TIMEOUT_MS = 30000;
    static final int AUDIO_READ_TIMEOUT_MS = 30000;
    private final String apiKey;
    private final ConnectionFactory connectionFactory;
    private final RetryWaiter retryWaiter;
    private final AtomicReference<HttpURLConnection> activeConnection = new AtomicReference<>();
    private volatile boolean cancelled;

    public GeminiAssistantClient(String apiKey) {
        this(apiKey, url -> (HttpURLConnection) url.openConnection(), Thread::sleep);
    }

    /** Checks whether Gemini accepts the key without generating content or consuming model tokens. */
    public void checkConnection() throws IOException {
        HttpURLConnection connection = connectionFactory.open(new URL(MODELS_ENDPOINT));
        try {
            connection.setRequestMethod("GET");
            connection.setConnectTimeout(10000);
            connection.setReadTimeout(15000);
            connection.setRequestProperty("x-goog-api-key", apiKey);
            connection.setRequestProperty("Accept", "application/json");
            int status = connection.getResponseCode();
            if (status < 200 || status >= 300) throw userFacingError(status);
        } finally {
            connection.disconnect();
        }
    }

    GeminiAssistantClient(String apiKey, ConnectionFactory connectionFactory, RetryWaiter retryWaiter) {
        if (apiKey == null || apiKey.trim().isEmpty()) throw new IllegalArgumentException("Gemini API key is required");
        this.apiKey = apiKey.trim();
        if (connectionFactory == null || retryWaiter == null)
            throw new IllegalArgumentException("Gemini request dependencies are required");
        this.connectionFactory = connectionFactory;
        this.retryWaiter = retryWaiter;
    }

    interface ConnectionFactory { HttpURLConnection open(URL url) throws IOException; }
    interface RetryWaiter { void sleep(long milliseconds) throws InterruptedException; }

    /** Stops an obsolete voice request when the user starts speaking a newer request. */
    public void cancel() {
        cancelled = true;
        HttpURLConnection connection = activeConnection.getAndSet(null);
        if (connection != null) connection.disconnect();
    }

    /** Understands the captured speech as one AI turn, rather than transcribing and interpreting it in separate calls. */
    public VoiceUnderstanding understandAudio(String previousRequest, PlaceCandidate pendingCandidate,
                                              byte[] wav, List<AssistantDialogueMemory.Turn> history)
            throws IOException {
        if (wav == null || wav.length < 44) throw new IOException("녹음된 음성이 없습니다.");
        if (wav.length > 8 * 1024 * 1024) throw new IOException("녹음이 너무 깁니다. 짧게 나누어 말씀해 주세요.");
        try {
            JSONObject body = audioUnderstandingBody(previousRequest, pendingCandidate, wav, history);
            return parseVoiceUnderstanding(parseJsonObject(generate(body, AUDIO_READ_TIMEOUT_MS)), pendingCandidate != null);
        } catch (JSONException e) {
            throw new IOException("음성 대화 요청을 만들지 못했습니다.", e);
        }
    }

    static JSONObject audioUnderstandingBody(String previousRequest, PlaceCandidate pendingCandidate,
                                             byte[] wav, List<AssistantDialogueMemory.Turn> history)
            throws JSONException {
        boolean confirmation = pendingCandidate != null;
        String instructions = confirmation
                ? "사용자는 70대 이상 한국어 사용자입니다. 첨부된 음성을 직접 듣고, transcript에는 실제 들린 말만 한국어로 적으세요. "
                    + "직전 질문은 특정 목적지가 맞는지 확인하는 질문입니다. 뜻을 intent=yes|no|correction|cancel|unclear로 분류하세요. "
                    + "명시적으로 수락한 말만 yes, 후보 거부는 no, 목적지·조건 수정은 correction, 대화 끝내기는 cancel입니다. "
                    + "망설임·질문·침묵은 unclear이며 수락으로 추측하지 마세요. JSON만 반환: "
                    + "{\"mode\":\"confirmation\",\"transcript\":\"\",\"intent\":\"yes|no|correction|cancel|unclear\"}."
                : interpretationPrompt().replace("음성 인식 결과에서", "사용자의 발화에서")
                    + "\n이번 요청은 녹음된 음성 자체입니다. 별도 음성인식 결과를 입력으로 받았다고 가정하지 말고, "
                    + "음성을 직접 듣고 맥락을 이해하세요. transcript에는 들린 발화만 적고, 같은 응답에서 그 발화의 의도와 목적지를 해석하세요. "
                    + "JSON 응답에 transcript 필드를 추가하세요: {\"transcript\":\"실제로 들린 말\",\"kind\":\"search|clarify|conversation\","
                    + "\"requestAction\":\"new|update|continue|none\",\"resolvedRequest\":\"\",\"searchQuery\":\"\",\"reply\":\"짧은 한국어 안내\"}.";
        JSONObject context = new JSONObject();
        context.put("previous_request", previousRequest == null ? "" : previousRequest.trim());
        if (confirmation) {
            JSONObject candidate = new JSONObject();
            candidate.put("name", pendingCandidate.name);
            candidate.put("address", pendingCandidate.displayAddress());
            context.put("pending_candidate", candidate);
        }
        JSONArray contents = new JSONArray();
        if (history != null) {
            int first = Math.max(0, history.size() - AssistantDialogueMemory.MAX_TURNS);
            for (int i = first; i < history.size(); i++) {
                AssistantDialogueMemory.Turn turn = history.get(i);
                if (turn == null || (!"user".equals(turn.role) && !"assistant".equals(turn.role))) continue;
                contents.put(new JSONObject().put("role", "assistant".equals(turn.role) ? "model" : "user")
                        .put("parts", new JSONArray().put(new JSONObject().put("text", turn.content))));
            }
        }
        JSONObject audio = new JSONObject()
                .put("mime_type", "audio/wav")
                .put("data", android.util.Base64.encodeToString(wav, android.util.Base64.NO_WRAP));
        JSONArray parts = new JSONArray()
                .put(new JSONObject().put("text", "대화 맥락(JSON): " + context))
                .put(new JSONObject().put("inline_data", audio));
        contents.put(new JSONObject().put("role", "user").put("parts", parts));

        JSONObject body = new JSONObject();
        body.put("systemInstruction", new JSONObject().put("parts",
                new JSONArray().put(new JSONObject().put("text", instructions))));
        body.put("contents", contents);
        body.put("generationConfig", new JSONObject()
                .put("temperature", 0.1)
                .put("maxOutputTokens", 1024)
                .put("thinkingConfig", new JSONObject().put("thinkingLevel", "LOW"))
                .put("responseMimeType", "application/json"));
        return body;
    }

    static VoiceUnderstanding parseVoiceUnderstanding(JSONObject value, boolean confirmation)
            throws IOException {
        String transcript = value.optString("transcript", "").trim();
        if (transcript.isEmpty()) throw new IOException("말씀을 알아듣지 못했어요. 마이크를 누른 채 다시 말씀해 주세요.");
        if (transcript.length() > 1000) throw new IOException("음성이 너무 깁니다. 짧게 나누어 말씀해 주세요.");
        if (confirmation) {
            String intent = value.optString("intent", "unclear").trim().toLowerCase();
            if (!intent.equals("yes") && !intent.equals("no") && !intent.equals("correction")
                    && !intent.equals("cancel")) intent = "unclear";
            return new VoiceUnderstanding(transcript, intent, null);
        }
        Interpretation interpretation = parseInterpretation(value);
        return new VoiceUnderstanding(transcript, "", interpretation);
    }

    private static String interpretationPrompt() {
        return "사용자는 70대 이상 한국어 사용자입니다. 음성 인식 결과에서 목적지 요청 의도를 이해하세요. "
                + "조사 생략, 말버릇, 반복, 일부 음성 인식 오타를 감안해 자연스러운 뜻을 이해하되, 피부과·전문의·지역 같은 명시 조건은 보존하세요. "
                + "주소나 장소를 만들어내지 말고, 목적지 검색이 가능할 때만 실제 검색어를 제안하세요. "
                + "JSON만 반환: {\"kind\":\"search|clarify|conversation\",\"requestAction\":\"new|update|continue|none\",\"resolvedRequest\":\"\",\"searchQuery\":\"\",\"reply\":\"짧은 한국어 안내\"}. "
                + "requestAction은 기존 목적지 대화가 없으면 new, 같은 목적지의 지역/업종 조건을 바꾸면 update, 되묻는 질문에 답하거나 같은 조건의 다른 후보를 찾으면 continue, 목적지와 무관한 대화면 none입니다. "
                + "resolvedRequest는 이전 요청에 최신 발화를 적용한 뒤 현재 유효한 조건만 담은 전체 목적지 요청입니다. "
                + "사용자가 목적지를 새로 바꾸면 이전 목적지·조건을 이어 붙이지 마세요. 조건 일부를 수정하면 취소된 조건만 빼고 나머지 유효 조건은 유지하세요. "
                + "kind=clarify일 때 resolvedRequest에는 지금까지의 새 목적지 조건만 담아 다음 대화에서 이어가고, kind=conversation이면 빈 문자열로 하세요. "
                + "searchQuery는 resolvedRequest의 조건을 모두 반영한 NAVER 검색어입니다. 제거된 이전 조건을 검색어에 넣지 마세요. "
                + "예: '부산 금정구 서동에 있는 피부과' -> kind search, resolvedRequest '부산 금정구 서동 피부과', searchQuery '부산 금정구 서동 피부과'. "
                + "행정구역만 말하고 업종/장소가 빠졌으면 반복 확인 대신 무엇을 찾는지 한 번 질문하세요. "
                + "이전 요청과 추가 발언이 함께 있으면 이전의 지역·장소 조건을 유지하고 새 조건을 더해 전체 검색어를 만드세요. "
                + "다만 사용자가 새 지역이나 새 목적지를 분명히 말하면 이전 목적지는 버리고 새 목적지로 바꾸세요. "
                + "사용자가 '그 조건은 빼고', '그냥 가까운 곳', '전문의 말고'처럼 조건을 분명히 완화하면 그 조건을 이전 요청에서 제거하세요. "
                + "조건이 서로 충돌하거나 지역·장소 종류가 여전히 모호하면 kind=clarify로 한 가지 핵심 질문만 하세요. "
                + "검색 결과가 실제 장소 확인 전이라면 정답인 것처럼 말하지 말고, 후보를 찾는 단계임을 짧게 안내하세요.";
    }

    /** Sends the recorded WAV directly to Gemini; Android does not perform speech recognition. */
    public String transcribe(byte[] wav) throws IOException {
        if (wav == null || wav.length < 44) throw new IOException("녹음된 음성이 없습니다.");
        if (wav.length > 8 * 1024 * 1024) throw new IOException("녹음이 너무 깁니다. 짧게 나누어 말씀해 주세요.");
        try {
            JSONObject audio = new JSONObject();
            audio.put("mime_type", "audio/wav");
            audio.put("data", android.util.Base64.encodeToString(wav, android.util.Base64.NO_WRAP));
            JSONObject audioPart = new JSONObject().put("inline_data", audio);
            JSONObject instruction = new JSONObject().put("text",
                    "Listen to this Korean recording and return only the words the user said, in Korean. "
                    + "Do not answer the request, translate it, summarize it, or add commentary. "
                    + "Preserve place names and business types such as dermatology clinic.");
            JSONObject body = new JSONObject();
            body.put("contents", new JSONArray().put(new JSONObject().put("parts",
                    new JSONArray().put(audioPart).put(instruction))));
            JSONObject generation = new JSONObject();
            generation.put("temperature", 0.0);
            generation.put("maxOutputTokens", 256);
            body.put("generationConfig", generation);
            String transcript = generate(body).trim();
            if (transcript.isEmpty()) throw new IOException("말씀을 알아듣지 못했어요. 마이크를 누른 채 다시 말씀해 주세요.");
            return transcript;
        } catch (JSONException e) {
            throw new IOException("음성을 Gemini에 전달하지 못했습니다.", e);
        }
    }

    public Interpretation interpret(String transcript) throws IOException {
        return interpret("", transcript);
    }

    /** Reinterprets a follow-up using the active request instead of treating it as a new destination. */
    public Interpretation interpret(String previousRequest, String transcript) throws IOException {
        return interpret(previousRequest, transcript, Collections.emptyList());
    }

    /** Includes only the bounded, in-memory turns from the active destination task. */
    public Interpretation interpret(String previousRequest, String transcript,
                                    List<AssistantDialogueMemory.Turn> history) throws IOException {
        String prompt = "사용자는 70대 이상 한국어 사용자입니다. 음성 인식 결과에서 목적지 요청 의도를 이해하세요. "
                + "조사 생략, 말버릇, 반복, 일부 음성 인식 오타를 감안해 자연스러운 뜻을 이해하되, 피부과·전문의·지역 같은 명시 조건은 보존하세요. "
                + "주소나 장소를 만들어내지 말고, 목적지 검색이 가능할 때만 실제 검색어를 제안하세요. "
                + "JSON만 반환: {\"kind\":\"search|clarify|conversation\",\"requestAction\":\"new|update|continue|none\",\"resolvedRequest\":\"\",\"searchQuery\":\"\",\"reply\":\"짧은 한국어 안내\"}. "
                + "requestAction은 기존 목적지 대화가 없으면 new, 같은 목적지의 지역/업종 조건을 바꾸면 update, 되묻는 질문에 답하거나 같은 조건의 다른 후보를 찾으면 continue, 목적지와 무관한 대화면 none입니다. "
                + "사용자가 새 목적지를 분명히 말하면 requestAction=new로 하여 이전 후보 거부 기록을 새 요청에 적용하지 않게 하세요. '다른 곳', '다른 후보'는 같은 목적지 요청에서 계속 찾는 것이므로 continue입니다. "
                + "resolvedRequest는 이전 요청에 최신 발화를 적용한 뒤 현재 유효한 조건만 담은 전체 목적지 요청입니다. "
                + "사용자가 목적지를 새로 바꾸면 이전 목적지·조건을 이어 붙이지 마세요. 조건 일부를 수정하면 취소된 조건만 빼고 나머지 유효 조건은 유지하세요. "
                + "kind=clarify일 때 resolvedRequest에는 지금까지의 새 목적지 조건만 담아 다음 대화에서 이어가고, kind=conversation이면 빈 문자열로 하세요. "
                + "searchQuery는 resolvedRequest의 조건을 모두 반영한 NAVER 검색어입니다. 제거된 이전 조건을 검색어에 넣지 마세요. "
                + "예: '부산 금정구 서동에 있는 피부과' -> kind search, resolvedRequest '부산 금정구 서동 피부과', searchQuery '부산 금정구 서동 피부과'. "
                + "행정구역만 말하고 업종/장소가 빠졌으면 반복 확인 대신 무엇을 찾는지 한 번 질문하세요. "
                + "이전 요청과 추가 발언이 함께 있으면 이전의 지역·장소 조건을 유지하고 새 조건을 더해 전체 검색어를 만드세요. "
                + "다만 사용자가 새 지역이나 새 목적지를 분명히 말하면 이전 목적지는 버리고 새 목적지로 바꾸세요. "
                + "사용자가 '그 조건은 빼고', '그냥 가까운 곳', '전문의 말고'처럼 조건을 분명히 완화하면 그 조건을 이전 요청에서 제거하세요. "
                + "조건이 서로 충돌하거나 지역·장소 종류가 여전히 모호하면 kind=clarify로 한 가지 핵심 질문만 하세요. "
                + "검색 결과가 실제 장소 확인 전이라면 정답인 것처럼 말하지 말고, 후보를 찾는 단계임을 짧게 안내하세요.";
        JSONObject value = ask(prompt, interpretationInput(previousRequest, transcript).toString(), history);
        return parseInterpretation(value);
    }

    static Interpretation parseInterpretation(JSONObject value) throws IOException {
        String kind = value.optString("kind", "clarify").trim().toLowerCase();
        String requestAction = value.optString("requestAction", "continue").trim().toLowerCase();
        String resolvedRequest = value.optString("resolvedRequest", "").trim();
        String query = value.optString("searchQuery", "").trim();
        String reply = value.optString("reply", "").trim();
        if (!kind.equals("search") && !kind.equals("clarify") && !kind.equals("conversation"))
            throw new IOException("AI가 목적지 요청을 이해하지 못했습니다. 다시 말씀해 주세요.");
        if (!requestAction.equals("new") && !requestAction.equals("update")
                && !requestAction.equals("continue") && !requestAction.equals("none"))
            requestAction = "continue";
        if (query.length() > 160) throw new IOException("AI 검색어가 허용 길이를 넘었습니다.");
        if (resolvedRequest.length() > 500) throw new IOException("AI 목적지 조건이 허용 길이를 넘었습니다.");
        if (kind.equals("search") && query.isEmpty())
            throw new IOException("AI가 찾을 장소를 정하지 못했습니다. 동네와 장소를 함께 말씀해 주세요.");
        if (kind.equals("search") && resolvedRequest.isEmpty())
            throw new IOException("AI가 현재 목적지 조건을 정리하지 못했습니다. 다시 말씀해 주세요.");
        return new Interpretation(kind, requestAction, resolvedRequest, query, reply);
    }

    static JSONObject interpretationInput(String previousRequest, String transcript) throws IOException {
        JSONObject input = new JSONObject();
        try {
            input.put("previous_request", previousRequest == null ? "" : previousRequest.trim());
            input.put("latest_user_utterance", transcript == null ? "" : transcript.trim());
            return input;
        } catch (JSONException impossible) {
            throw new IOException("대화 내용을 처리하지 못했습니다.", impossible);
        }
    }

    /**
     * Uses Gemini to interpret a typed destination against real NAVER results. The model can
     * shortlist candidates and disambiguate repeated neighborhood names, but cannot invent a
     * place or start navigation; the caller still asks the user to confirm.
     */
    public Ranking rankTypedSearch(String userRequest, List<PlaceCandidate> candidates) throws IOException {
        NaverPlaceRelevance.Result eligible = NaverPlaceRelevance.filterForTypedConfirmation(
                userRequest, candidates);
        if (!eligible.accepted())
            return new Ranking("none", -1, eligible.rejectionReason, eligible.indexes);
        JSONObject input = typedPlaceRankingInput(userRequest, candidates, eligible.indexes);
        String prompt = "사용자는 70대 이상 한국어 사용자입니다. 입력한 검색어의 뜻을 실제 NAVER 장소 결과와 대조하세요. "
                + "사용자가 시/구를 생략하고 동네와 진료과만 입력했으면 주소에 나온 시·구·동으로 실제 후보를 구분하세요. "
                + "후보는 NAVER가 반환한 장소뿐입니다. 목록에 없는 주소나 장소를 만들지 마세요. "
                + "검색어와 지역·업종이 맞을 가능성이 있는 모든 후보의 index를 반환하세요. "
                + "동일한 동네가 여러 도시에 있으면 각 실제 후보를 남겨 사용자가 주소를 보고 고르게 하세요. "
                + "분류가 일반 의원/병원으로만 표시되면 특정 진료과라고 단정하지 말고, 사용자가 이름과 주소를 확인하도록 하세요. "
                + "JSON만 반환: {\"indexes\":[실제 목록 index, ...]}. 적합한 후보가 없으면 빈 배열입니다.";
        JSONObject response = ask(prompt, input.toString());
        List<Integer> selected = parseTypedCandidateIndexes(response, eligible.indexes, candidates.size());
        if (selected.isEmpty())
            return new Ranking("none", -1, "no-matching-place", eligible.indexes);
        return new Ranking("choose", -1, "", selected);
    }

    static JSONObject typedPlaceRankingInput(String userRequest, List<PlaceCandidate> candidates,
                                             List<Integer> eligibleIndexes) throws IOException {
        try {
            JSONObject input = new JSONObject().put("user_request", userRequest == null ? "" : userRequest.trim());
            JSONArray results = new JSONArray();
            for (int index : eligibleIndexes) {
                if (index < 0 || index >= candidates.size()) continue;
                PlaceCandidate item = candidates.get(index);
                results.put(new JSONObject().put("index", index).put("name", item.name)
                        .put("category", item.category).put("address", item.displayAddress()));
            }
            input.put("naver_results", results);
            return input;
        } catch (JSONException error) {
            throw new IOException("검색 결과를 AI에 전달하지 못했습니다.", error);
        }
    }

    static List<Integer> parseTypedCandidateIndexes(JSONObject response, List<Integer> eligibleIndexes,
                                                    int candidateCount) {
        JSONArray values = response == null ? null : response.optJSONArray("indexes");
        if (values == null || eligibleIndexes == null || candidateCount < 0)
            return Collections.emptyList();
        List<Integer> selected = new java.util.ArrayList<>();
        for (int i = 0; i < values.length() && selected.size() < 10; i++) {
            int index = values.optInt(i, -1);
            if (index >= 0 && index < candidateCount && eligibleIndexes.contains(index) && !selected.contains(index))
                selected.add(index);
        }
        return selected;
    }

    public Ranking rank(String transcript, String query, List<PlaceCandidate> candidates) throws IOException {
        return rank(transcript, query, transcript, candidates);
    }

    public Ranking rank(String transcript, String query, String latestUtterance,
                        List<PlaceCandidate> candidates) throws IOException {
        NaverPlaceRelevance.Result relevance = NaverPlaceRelevance.filter(
                transcript, query, latestUtterance, candidates);
        if (!relevance.accepted()) return new Ranking("none", -1, relevance.rejectionReason, relevance.indexes);
        JSONArray places = new JSONArray();
        for (int i : relevance.indexes) {
            PlaceCandidate item = candidates.get(i);
            JSONObject place = new JSONObject();
            try {
                place.put("index", i);
                place.put("name", item.name);
                place.put("category", item.category);
                place.put("address", item.displayAddress());
                places.put(place);
            } catch (JSONException impossible) {
                throw new IOException("검색 결과를 처리하지 못했습니다.", impossible);
            }
        }
        String prompt = "목적지 요청과 실제 NAVER 지역검색 결과를 비교해 고르세요. "
                + "목록에 없는 곳을 만들지 마세요. 지역과 업종 조건이 맞는 단 하나가 분명할 때만 action=confirm으로 0부터 시작하는 index를 반환하세요. "
                + "전문의·자격·진료 가능 여부는 이 장소 목록만으로 확인할 수 없으니 추정하지 마세요. "
                + "둘 이상이 그럴듯하면 action=choose, 결과가 목적과 맞지 않으면 action=none. "
                + "JSON만 반환: {\"action\":\"confirm|choose|none\",\"index\":-1}.";
        JSONObject input = new JSONObject();
        try {
            input.put("user_request", transcript);
            input.put("ai_search_query", query);
            input.put("naver_results", places);
        } catch (JSONException impossible) {
            throw new IOException("검색 결과를 처리하지 못했습니다.", impossible);
        }
        JSONObject value = ask(prompt, input.toString());
        String action = value.optString("action", "none").trim().toLowerCase();
        int index = value.optInt("index", -1);
        if (!action.equals("confirm") && !action.equals("choose") && !action.equals("none"))
            return new Ranking("none", -1, "no-matching-place", relevance.indexes);
        if (action.equals("confirm") && (index < 0 || index >= candidates.size()))
            return new Ranking("none", -1, "no-matching-place", relevance.indexes);
        if (action.equals("confirm") && !relevance.indexes.contains(index))
            return new Ranking("none", -1, "no-matching-place", relevance.indexes);
        if (action.equals("choose") && relevance.indexes.size() < 2)
            return new Ranking("none", -1, "no-matching-place", relevance.indexes);
        return new Ranking(action, index, action.equals("none") ? "no-matching-place" : "", relevance.indexes);
    }

    /** Lets Gemini understand natural spoken confirmation phrases without granting it navigation control. */
    public String classifyConfirmation(String request, PlaceCandidate place, String utterance) throws IOException {
        return classifyConfirmation(request, place, utterance, Collections.emptyList());
    }

    public String classifyConfirmation(String request, PlaceCandidate place, String utterance,
                                       List<AssistantDialogueMemory.Turn> history) throws IOException {
        if (place == null) throw new IOException("확인 중인 장소가 없습니다.");
        String prompt = "사용자는 70대 이상 한국어 사용자입니다. 직전 질문은 특정 목적지가 맞는지 확인하는 질문입니다. "
                + "최신 발화의 뜻만 분류하세요. 명시적으로 그 장소로 가겠다는 말이면 yes, 후보 거부면 no, 목적지/조건 수정이면 correction, 목적지 대화 전체를 끝내려는 말이면 cancel, 망설임·불명확이면 unclear입니다. "
                + "'네 거기로 가자', '거기로 부탁해요' 같은 자연스러운 수락은 yes입니다. '아니, 다른 곳'은 correction입니다. "
                + "질문, 침묵, 맞장구만으로 수락을 추측하지 마세요. '그만/취소'는 cancel입니다. JSON만 반환: {\"intent\":\"yes|no|correction|cancel|unclear\"}.";
        JSONObject input = new JSONObject();
        try {
            input.put("destination_request", request == null ? "" : request);
            JSONObject candidate = new JSONObject();
            candidate.put("name", place.name);
            candidate.put("address", place.displayAddress());
            input.put("confirmed_candidate", candidate);
            input.put("latest_user_utterance", utterance == null ? "" : utterance);
        } catch (JSONException impossible) {
            throw new IOException("대화 내용을 처리하지 못했습니다.", impossible);
        }
        String intent = ask(prompt, input.toString(), history).optString("intent", "unclear").trim().toLowerCase();
        if (!intent.equals("yes") && !intent.equals("no") && !intent.equals("correction")
                && !intent.equals("cancel")) return "unclear";
        return intent;
    }

    private JSONObject ask(String systemPrompt, String userText) throws IOException {
        return ask(systemPrompt, userText, Collections.emptyList());
    }

    private JSONObject ask(String systemPrompt, String userText,
                           List<AssistantDialogueMemory.Turn> history) throws IOException {
        try {
            JSONObject body = new JSONObject();
            JSONObject system = new JSONObject().put("parts",
                    new JSONArray().put(new JSONObject().put("text", systemPrompt)));
            body.put("systemInstruction", system);
            body.put("contents", contentsFor(userText, history));
            JSONObject generation = new JSONObject();
            generation.put("temperature", 0.1);
            generation.put("maxOutputTokens", 1024);
            generation.put("responseMimeType", "application/json");
            body.put("generationConfig", generation);
            return parseJsonObject(generate(body));
        } catch (JSONException e) {
            throw new IOException("Gemini 요청을 만들지 못했습니다.", e);
        }
    }

    String generate(JSONObject body) throws IOException {
        return generate(body, DEFAULT_READ_TIMEOUT_MS);
    }

    String generate(JSONObject body, int readTimeoutMillis) throws IOException {
        if (readTimeoutMillis <= 0) throw new IllegalArgumentException("read timeout must be positive");
        IOException lastTransientFailure = null;
        String[] models = {PRIMARY_MODEL, FALLBACK_MODEL};
        for (String model : models) {
            int unavailableRetries = 0;
            int timeoutRetries = 0;
            int allowedTimeoutRetries = readTimeoutMillis == AUDIO_READ_TIMEOUT_MS
                    ? 0 : MAX_TIMEOUT_RETRIES;
            while (true) {
                throwIfCancelled();
                try {
                    return generateOnce(body, readTimeoutMillis, model);
                } catch (GeminiHttpException error) {
                    if (error.statusCode != 503) throw userFacingError(error.statusCode);
                    lastTransientFailure = error;
                    if (unavailableRetries >= MAX_UNAVAILABLE_RETRIES_PER_MODEL) break;
                    waitBeforeRetry(unavailableRetries++);
                } catch (SocketTimeoutException timeout) {
                    lastTransientFailure = timeout;
                    if (timeoutRetries >= allowedTimeoutRetries) break;
                    waitBeforeRetry(timeoutRetries++);
                }
            }
        }
        if (lastTransientFailure instanceof GeminiHttpException)
            throw new IOException("AI 응답이 지연되어 대체 AI까지 시도했지만 연결되지 않았어요. 잠시 후 다시 말씀해 주세요.",
                    lastTransientFailure);
        throw new IOException("AI 응답이 늦어 대체 AI까지 시도했지만 연결되지 않았어요. 잠시 후 다시 말씀해 주세요.",
                lastTransientFailure);
    }

    private void throwIfCancelled() throws IOException {
        if (cancelled) throw new IOException("새 음성 입력을 받아 이전 AI 요청을 취소했어요.");
    }

    private void waitBeforeRetry(int attempt) throws IOException {
        long backoff = INITIAL_RETRY_DELAY_MS << attempt;
        long delay = backoff + ThreadLocalRandom.current().nextLong(100L, 401L);
        try {
            retryWaiter.sleep(delay);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException("Gemini 재시도가 중단됐어요. 다시 말씀해 주세요.", interrupted);
        }
    }

    private String generateOnce(JSONObject body, int readTimeoutMillis, String model) throws IOException {
        throwIfCancelled();
        HttpURLConnection connection = connectionFactory.open(
                new URL(ENDPOINT_PREFIX + model + ":generateContent"));
        activeConnection.set(connection);
        try {
            throwIfCancelled();
            connection.setRequestMethod("POST");
            connection.setDoOutput(true);
            connection.setConnectTimeout(10000);
            connection.setReadTimeout(readTimeoutMillis);
            connection.setRequestProperty("x-goog-api-key", apiKey);
            connection.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            connection.setRequestProperty("Accept", "application/json");
            try (OutputStream output = connection.getOutputStream()) {
                output.write(body.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
            int status = connection.getResponseCode();
            String response = read(status >= 200 && status < 300
                    ? connection.getInputStream() : connection.getErrorStream());
            if (status < 200 || status >= 300) {
                throw new GeminiHttpException(status, response);
            }
            JSONArray candidates = new JSONObject(response).optJSONArray("candidates");
            if (candidates == null || candidates.length() == 0) throw new IOException("Gemini가 답변을 반환하지 않았습니다.");
            JSONArray parts = candidates.getJSONObject(0).getJSONObject("content").optJSONArray("parts");
            if (parts == null) throw new IOException("Gemini 응답 내용이 비어 있습니다.");
            StringBuilder text = new StringBuilder();
            for (int i = 0; i < parts.length(); i++) {
                String partText = parts.optJSONObject(i) == null ? "" : parts.optJSONObject(i).optString("text", "");
                if (!partText.isEmpty()) text.append(partText);
            }
            if (text.length() == 0) throw new IOException("Gemini 응답 내용이 비어 있습니다.");
            return text.toString();
        } catch (JSONException e) {
            throw new IOException("Gemini 응답을 읽지 못했습니다.", e);
        } finally {
            activeConnection.compareAndSet(connection, null);
            connection.disconnect();
        }
    }

    private static IOException userFacingError(int statusCode) {
        if (statusCode == 429)
            return new IOException("Gemini 무료 사용 한도에 도달했습니다. 잠시 후 다시 시도해 주세요.");
        if (statusCode == 403) return new IOException("Gemini API 키 권한을 확인해 주세요.");
        if (statusCode == 404)
            return new IOException("Gemini 음성 모델을 사용할 수 없습니다. AI Studio에서 발급한 API 키인지 확인해 주세요.");
        if (statusCode == 503)
            return new IOException("Gemini 서버가 일시적으로 혼잡해 요청을 처리하지 못했어요. 잠시 후 다시 말씀해 주세요. (HTTP 503)");
        return new IOException("Gemini 연결에 실패했습니다 (HTTP " + statusCode + ").");
    }

    private static final class GeminiHttpException extends IOException {
        final int statusCode;
        GeminiHttpException(int statusCode, String responseBody) {
            super(responseBody == null ? "" : responseBody);
            this.statusCode = statusCode;
        }
    }

    private static JSONArray contentsFor(String userText,
                                         List<AssistantDialogueMemory.Turn> history) throws JSONException {
        JSONArray contents = new JSONArray();
        if (history != null) {
            int first = Math.max(0, history.size() - AssistantDialogueMemory.MAX_TURNS);
            for (int i = first; i < history.size(); i++) {
                AssistantDialogueMemory.Turn turn = history.get(i);
                if (turn == null || (!"user".equals(turn.role) && !"assistant".equals(turn.role))) continue;
                JSONObject part = new JSONObject().put("text", turn.content);
                JSONObject item = new JSONObject();
                item.put("role", "assistant".equals(turn.role) ? "model" : "user");
                item.put("parts", new JSONArray().put(part));
                contents.put(item);
            }
        }
        contents.put(new JSONObject().put("role", "user")
                .put("parts", new JSONArray().put(new JSONObject().put("text", userText))));
        return contents;
    }

    private static JSONObject parseJsonObject(String content) throws IOException {
        if (content == null) throw new IOException("Gemini 응답이 비어 있습니다.");
        String text = content.trim();
        int start = text.indexOf('{'), end = text.lastIndexOf('}');
        if (start < 0 || end <= start) throw new IOException("Gemini가 구조화된 답변을 반환하지 않았습니다.");
        try { return new JSONObject(text.substring(start, end + 1)); }
        catch (JSONException e) { throw new IOException("Gemini 답변 형식이 올바르지 않습니다.", e); }
    }

    private static String read(InputStream input) throws IOException {
        if (input == null) return "";
        try (InputStream in = input; ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int count;
            while ((count = in.read(buffer)) != -1) {
                if (out.size() + count > 1024 * 1024) throw new IOException("AI 응답이 너무 큽니다.");
                out.write(buffer, 0, count);
            }
            return out.toString(java.nio.charset.StandardCharsets.UTF_8.name());
        }
    }

    public static final class Interpretation {
        public final String kind, requestAction, resolvedRequest, searchQuery, reply;
        Interpretation(String kind, String requestAction, String resolvedRequest, String query, String reply) {
            this.kind = kind; this.requestAction = requestAction; this.resolvedRequest = resolvedRequest;
            this.searchQuery = query; this.reply = reply;
        }
    }

    public static final class VoiceUnderstanding {
        public final String transcript;
        public final String confirmationIntent;
        public final Interpretation interpretation;

        VoiceUnderstanding(String transcript, String confirmationIntent, Interpretation interpretation) {
            this.transcript = transcript;
            this.confirmationIntent = confirmationIntent;
            this.interpretation = interpretation;
        }
    }

    public static final class Ranking {
        public final String action;
        public final int index;
        public final String rejectionReason;
        public final List<Integer> eligibleIndexes;
        Ranking(String action, int index, String rejectionReason, List<Integer> eligibleIndexes) {
            this.action = action;
            this.index = index;
            this.rejectionReason = rejectionReason;
            this.eligibleIndexes = new java.util.ArrayList<>(eligibleIndexes);
        }
    }
}
