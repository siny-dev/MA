package com.siny.mobilebasic.assistant;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.function.LongSupplier;

/** Deterministic confirmation rules: a rejected candidate is never asked again. */
public final class DestinationConversation {
    private static final long CONFIRMATION_TTL_NANOS = 120_000_000_000L;
    public enum State { IDLE, SEARCHING, AWAITING_CONFIRMATION, AWAITING_SELECTION, HANDED_OFF }
    public enum Reply { YES, NO, CANCELLED, CORRECTION, UNCLEAR, ABORTED }

    private State state = State.IDLE;
    private PlaceCandidate candidate;
    private List<PlaceCandidate> choices = Collections.emptyList();
    private int unclearConfirmationCount;
    private final LongSupplier monotonicClock;
    private long confirmationStartedNanos;

    public DestinationConversation() {
        this(System::nanoTime);
    }

    DestinationConversation(LongSupplier monotonicClock) {
        this.monotonicClock = monotonicClock;
    }

    public synchronized State state() { return state; }
    public synchronized PlaceCandidate candidate() { return candidate; }
    public synchronized List<PlaceCandidate> choices() { return new ArrayList<>(choices); }

    public synchronized void beginSearch() {
        candidate = null;
        choices = Collections.emptyList();
        unclearConfirmationCount = 0;
        state = State.SEARCHING;
    }

    public synchronized String confirm(PlaceCandidate selected) {
        if (selected == null) throw new IllegalArgumentException("A verified place is required");
        candidate = selected;
        choices = Collections.emptyList();
        unclearConfirmationCount = 0;
        confirmationStartedNanos = monotonicClock.getAsLong();
        state = State.AWAITING_CONFIRMATION;
        return selected.confirmationText();
    }

    public synchronized List<String> offerChoices(List<PlaceCandidate> items) {
        if (items == null || items.size() < 2) throw new IllegalArgumentException("At least two places are required");
        choices = new ArrayList<>(items.subList(0, Math.min(items.size(), 3)));
        candidate = null;
        confirmationStartedNanos = monotonicClock.getAsLong();
        state = State.AWAITING_SELECTION;
        List<String> prompts = new ArrayList<>();
        for (int i = 0; i < choices.size(); i++) {
            PlaceCandidate item = choices.get(i);
            String area = item.spokenArea();
            prompts.add((i + 1) + "번, " + item.name + (area.isEmpty() ? "" : ", " + area));
        }
        return prompts;
    }

    public synchronized List<String> choiceDetails() {
        List<String> details = new ArrayList<>();
        for (int i = 0; i < choices.size(); i++) {
            PlaceCandidate item = choices.get(i);
            details.add((i + 1) + ". " + item.name + "\n주소: " + item.displayAddress());
        }
        return details;
    }

    public synchronized String selectByVoice(String spoken) {
        if (state != State.AWAITING_SELECTION) return null;
        int index = selectionIndex(spoken);
        if (index < 0 || index >= choices.size()) return null;
        PlaceCandidate selected = choices.get(index);
        return confirm(selected);
    }

    public synchronized Reply replyToConfirmation(String spoken) {
        if (state != State.AWAITING_CONFIRMATION) return Reply.UNCLEAR;
        String value = normalize(spoken);
        if (value.isEmpty()) return unclear();
        // A user asking “맞아요?” or “거기가 맞나요?” has not approved the route.
        // Keep the candidate pending so an intent-model false positive cannot launch navigation.
        if (isQuestionLike(spoken)) return unclear();
        if (isExactPositive(value)) return Reply.YES;
        if (isExplicitStop(value)) {
            clearToIdle();
            return Reply.CANCELLED;
        }
        if (isExactNegative(value)) {
            clearToIdle();
            return Reply.NO;
        }
        // A correction such as “아니, 피부과 말고 약국” starts a fresh search.
        if (hasCorrection(value)) {
            clearToIdle();
            return Reply.CORRECTION;
        }
        return unclear();
    }

    /** Applies a constrained intent classification; the assistant never receives the candidate coordinates. */
    public synchronized Reply applyAssistantConfirmation(String intent) {
        return applyAssistantConfirmation(intent, "");
    }

    /** Prevents a model YES from overriding explicit denial or destination-correction language. */
    public synchronized Reply applyAssistantConfirmation(String intent, String latestUserUtterance) {
        if (state != State.AWAITING_CONFIRMATION) return Reply.UNCLEAR;
        String value = intent == null ? "" : intent.trim().toLowerCase(Locale.ROOT);
        if (value.equals("yes")) {
            if (blocksAssistantAcceptance(latestUserUtterance)
                    || !hasClearAffirmativeEvidence(latestUserUtterance)) return Reply.UNCLEAR;
            unclearConfirmationCount = 0;
            return Reply.YES;
        }
        if (value.equals("no")) {
            clearToIdle();
            return Reply.NO;
        }
        if (value.equals("cancel")) {
            clearToIdle();
            return Reply.CANCELLED;
        }
        if (value.equals("correction")) {
            clearToIdle();
            return Reply.CORRECTION;
        }
        // replyToConfirmation already counted this same user turn before asking the model.
        // Counting again here would abort after one unclear answer instead of two turns.
        return Reply.UNCLEAR;
    }

    public static boolean blocksAssistantAcceptance(String spoken) {
        String value = normalize(spoken);
        return isQuestionLike(spoken) || value.contains("아니") || value.contains("아닙") || hasCorrection(value)
                || value.contains("틀렸") || value.contains("잘못") || isHesitation(value);
    }

    private static boolean isQuestionLike(String spoken) {
        if (spoken == null) return false;
        String trimmed = spoken.trim();
        if (trimmed.endsWith("?") || trimmed.endsWith("？")) return true;
        String value = normalize(trimmed);
        return value.endsWith("맞나요") || value.endsWith("맞습니까") || value.endsWith("맞는건가요")
                || value.endsWith("맞는건가") || value.endsWith("맞는곳인가요") || value.endsWith("맞는곳인가")
                || value.endsWith("맞는거예요") || value.endsWith("맞는거야") || value.endsWith("맞는거죠")
                || value.endsWith("맞는거지") || value.endsWith("맞는건지") || value.endsWith("맞지요")
                || value.endsWith("맞지") || value.endsWith("맞죠") || value.endsWith("맞을까요")
                || value.endsWith("맞을까") || value.endsWith("그런가요") || value.endsWith("그런가")
                || value.endsWith("갈까요") || value.endsWith("가도될까요") || value.endsWith("까요")
                || value.endsWith("할까") || value.endsWith("될까") || value.contains("맞는지");
    }

    private static boolean isHesitation(String value) {
        return value.contains("모르겠") || value.contains("모르겠어") || value.contains("글쎄")
                || value.contains("잠깐") || value.contains("기다려") || value.contains("나중에")
                || value.contains("이따가") || value.contains("조금만") || value.equals("음")
                || value.contains("다시말해") || value.contains("다시한번");
    }

    /** A model's YES is advisory: the heard words still need a clear acceptance or action request. */
    private static boolean hasClearAffirmativeEvidence(String spoken) {
        String value = normalize(spoken);
        if (value.isEmpty()) return false;
        if (isExactPositive(value)) return true;
        if (hasAffirmativePrefix(spoken)) return true;
        if (value.matches("(네|예|응|어|그래|그럼|그러면)*(가자|가요|갈게|갈래|가주세요|가줘|갑시다|하자|해요|출발하자|"
                + "안내해줘|안내해주세요|길찾기해줘|시작해줘|진행해줘|부탁해)")) return true;
        boolean refersToCandidate = value.contains("그쪽") || value.contains("거기") || value.contains("그곳")
                || value.contains("그병원") || value.contains("이병원") || value.contains("그장소")
                || value.contains("이곳") || value.contains("그주소") || value.contains("이주소")
                || value.contains("그대로") || value.contains("그게맞");
        boolean requestsAction = value.contains("가자") || value.contains("갈게") || value.contains("가요")
                || value.contains("갑시다") || value.contains("가주세요") || value.contains("하자")
                || value.contains("해요") || value.contains("안내") || value.contains("길찾기")
                || value.contains("출발") || value.contains("시작") || value.contains("부탁")
                || value.contains("진행") || value.contains("해줘") || value.contains("해주세요")
                || value.contains("맞아요") || value.contains("맞아") || value.contains("좋아요");
        return refersToCandidate && requestsAction;
    }

    private static boolean hasAffirmativePrefix(String spoken) {
        if (spoken == null) return false;
        return spoken.trim().matches("^(네|예|응|어|그래요?|좋아요?)(?:\\s|[,，.!?~…]|$).*");
    }

    public static boolean isExplicitStop(String spoken) {
        String value = normalize(spoken);
        return value.matches("((목적지찾기|대화)?(그만|그만해|그만할래|그만할게|취소|취소해|취소할래|끝내|끝낼래|멈춰|멈춰줘))+");
    }

    public synchronized void markHandedOff() {
        if (state != State.AWAITING_CONFIRMATION || candidate == null)
            throw new IllegalStateException("Only the confirmed place can be handed off");
        state = State.HANDED_OFF;
    }

    public synchronized void reset() { clearToIdle(); }

    /** Clears an old confirmation/selection so a late reply cannot open a stale destination. */
    public synchronized boolean expirePendingDestinationIfStale() {
        if (state != State.AWAITING_CONFIRMATION && state != State.AWAITING_SELECTION) return false;
        if (monotonicClock.getAsLong() - confirmationStartedNanos < CONFIRMATION_TTL_NANOS) return false;
        clearToIdle();
        return true;
    }

    private Reply unclear() {
        unclearConfirmationCount++;
        if (unclearConfirmationCount >= 2) {
            // Do not trap an older user in repeated yes/no prompts or treat hesitation as a new search.
            clearToIdle();
            return Reply.ABORTED;
        }
        return Reply.UNCLEAR;
    }

    private void clearToIdle() {
        state = State.IDLE;
        candidate = null;
        choices = Collections.emptyList();
        unclearConfirmationCount = 0;
        confirmationStartedNanos = 0L;
    }

    private static boolean isExactPositive(String value) {
        if (value.matches("(네|예|응|어|맞아|맞아요|맞습니다|맞는것같아|맞는것같아요|그거맞아|그거맞아요|그래|그래요|그렇지|그곳맞아|그곳맞아요|맞아그곳|네맞아|네맞아요|예맞아요|그래맞아)+")) return true;
        return value.matches("(네|예|응|어|맞아|맞아요|맞습니다|그래|그래요|그렇지)(그럼|그러면)?(그렇게)?(해주세요|해줘요|해줘|부탁해요|부탁해|안내해주세요|가주세요|좋아요|좋습니다|그러세요)");
    }

    private static boolean isExactNegative(String value) {
        return value.matches("(아니|아니요|아니오|아니에요|아닙니다|아니야|아니라고|아니라구|아닌데|아닌것같아|아닌것같아요|아니라고했잖아|아니라니까|아니라니까요|아니라고요|그게아니야|그게아니에요|그게아니고|그건아니야|그거아니야|틀려|틀렸어|틀렸어요|다시)+");
    }

    private static boolean hasCorrection(String value) {
        return value.contains("말고") || value.contains("다른") || value.contains("대신")
                || value.contains("바꿔") || value.contains("변경") || value.contains("취소하고")
                || value.contains("틀렸") || value.contains("틀린") || value.contains("잘못");
    }

    private static int selectionIndex(String spoken) {
        String value = normalize(spoken);
        if (matchesOrdinal(value, new String[] {"1", "1번", "첫번째", "첫째"})) return 0;
        if (matchesOrdinal(value, new String[] {"2", "2번", "두번째", "둘째"})) return 1;
        if (matchesOrdinal(value, new String[] {"3", "3번", "세번째", "셋째"})) return 2;
        return -1;
    }

    /** Accepts a small set of natural spoken endings while rejecting phrases that mention several choices. */
    private static boolean matchesOrdinal(String value, String[] roots) {
        String[] endings = {
                "", "요", "이요", "으로", "으로요", "로", "로요", "에요",
                "거", "거요", "것", "것요", "곳", "곳요", "거로", "거로요", "걸로", "걸로요",
                "병원", "병원요", "병원이요", "병원으로", "병원으로요", "병원으로할게요"
        };
        for (String root : roots) {
            for (String ending : endings) {
                if ((root + ending).equals(value)) return true;
            }
        }
        return false;
    }

    private static String normalize(String value) {
        if (value == null) return "";
        String normalized = Normalizer.normalize(value, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        return normalized.replaceAll("[\\s.,!?~…。、·]", "");
    }
}
