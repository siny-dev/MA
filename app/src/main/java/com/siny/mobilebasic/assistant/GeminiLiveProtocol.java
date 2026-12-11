package com.siny.mobilebasic.assistant;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import android.util.Base64;

/** JSON framing for Gemini Live's bidirectional audio protocol. */
public final class GeminiLiveProtocol {
    public static final String MODEL = "models/gemini-3.1-flash-live-preview";
    private GeminiLiveProtocol() { }

    public static JSONObject setupMessage() throws JSONException {
        JSONObject functionDeclarations = new JSONObject()
                .put("name", "search_places")
                .put("description", "Search the user's spoken destination using the verified NAVER place search. Call only when the destination type and area are clear.")
                .put("parameters", schema(new JSONObject()
                        .put("request", property("STRING", "Full destination request, preserving every spoken area and place condition."))
                        .put("query", property("STRING", "NAVER Local Search query. Include the requested area and place type."))
                        .put("scope", new JSONObject().put("type", "STRING")
                                .put("enum", new JSONArray().put("new").put("refine"))
                                .put("description", "Use new for a new destination; refine only when the user is correcting the current destination.")),
                        "request", "query", "scope"));
        JSONObject confirmDeclaration = new JSONObject()
                .put("name", "confirm_destination")
                .put("description", "Classify the user's response to the currently displayed candidate. The app itself checks the raw spoken words before it can open navigation.")
                .put("parameters", schema(new JSONObject()
                        .put("intent", new JSONObject().put("type", "STRING")
                                .put("enum", new JSONArray().put("yes").put("no").put("correction").put("cancel").put("unclear"))
                                .put("description", "Meaning of the latest utterance about the pending candidate.")), "intent"));

        JSONObject generation = new JSONObject()
                .put("responseModalities", new JSONArray().put("AUDIO"))
                .put("speechConfig", new JSONObject().put("voiceConfig",
                        new JSONObject().put("prebuiltVoiceConfig", new JSONObject().put("voiceName", "Kore"))))
                .put("temperature", 0.2);
        String instructions = "당신은 70대 이상 사용자를 위한 MA 음성 비서입니다. 사용자의 음성을 직접 듣고 한국어로 바로 대화하세요. "
                + "일상 대화, 인사, 설명과 일반 질문에 같은 대화의 앞뒤 맥락을 이어서 한국어 음성으로 답하세요. 사용자가 길을 찾거나 어디에 가고 싶다고 요청한 경우에만 장소 검색이나 길 안내 도구를 사용하세요. 장소 후보 확인 중에도 주제가 바뀌면 그 질문에 답하세요. "
                + "짧고 따뜻하게 한 번에 한 가지씩 말하고, 사용자가 목적지를 말하면 지역과 장소 종류를 모두 보존하세요. "
                + "예를 들어 '부산 금정구 서동에 있는 피부과'는 부산 금정구 서동의 피부과 검색입니다. 서동만 목적지로 바꾸지 마세요. "
                + "목적지 종류나 지역이 빠졌으면 그 빠진 조건 하나만 물어보고 반복해서 같은 확인을 하지 마세요. "
                + "검색이 필요할 때 search_places 도구를 사용하세요. 앱이 네이버 검색 결과 중 요청 조건을 만족하는 가장 높은 순위의 실제 장소 하나를 선택해 돌려줍니다. "
                + "그 장소가 맞는지 짧게 물어보세요. 사용자가 대답하기 전에는 다른 도구를 호출하지 말고, 분명히 동의한 경우에만 다음 발화에서 confirm_destination의 intent=yes를 호출하세요. "
                + "앱은 실제 발화도 검사하므로 질문, 망설임, 부정, 정정은 길찾기를 시작하지 않습니다. 사용자가 아니라고 하면 그 후보를 반복하지 말고 새 조건을 물어보세요. "
                + "목적지 확인만으로 길찾기를 자동 시작하지 말고, 사용자의 명시적인 동의를 기다리세요. 검색이나 앱 실행이 성공했다고 도구 결과가 오기 전에는 주장하지 마세요.";
        JSONObject setup = new JSONObject()
                .put("model", MODEL)
                .put("generationConfig", generation)
                .put("systemInstruction", new JSONObject().put("parts", new JSONArray().put(new JSONObject().put("text", instructions))))
                .put("inputAudioTranscription", new JSONObject())
                .put("outputAudioTranscription", new JSONObject())
                .put("realtimeInputConfig", new JSONObject().put("automaticActivityDetection",
                        new JSONObject().put("disabled", true)))
                .put("tools", new JSONArray().put(new JSONObject().put("functionDeclarations",
                        new JSONArray().put(functionDeclarations).put(confirmDeclaration))));
        return new JSONObject().put("setup", setup);
    }

    public static JSONObject activityMessage(boolean start) throws JSONException {
        return new JSONObject().put("realtimeInput", new JSONObject()
                .put(start ? "activityStart" : "activityEnd", new JSONObject()));
    }

    public static JSONObject audioMessage(byte[] pcm) throws JSONException {
        return new JSONObject().put("realtimeInput", new JSONObject().put("audio",
                new JSONObject().put("data", Base64.encodeToString(pcm, Base64.NO_WRAP))
                        .put("mimeType", "audio/pcm;rate=16000")));
    }

    public static JSONObject toolResponse(String id, String name, JSONObject response) throws JSONException {
        JSONObject function = new JSONObject().put("id", id).put("name", name).put("response", response);
        return new JSONObject().put("toolResponse", new JSONObject()
                .put("functionResponses", new JSONArray().put(function)));
    }

    private static JSONObject property(String type, String description) throws JSONException {
        return new JSONObject().put("type", type).put("description", description);
    }

    private static JSONObject schema(JSONObject properties, String... required) throws JSONException {
        JSONArray names = new JSONArray();
        for (String item : required) names.put(item);
        return new JSONObject().put("type", "OBJECT").put("properties", properties).put("required", names);
    }
}
