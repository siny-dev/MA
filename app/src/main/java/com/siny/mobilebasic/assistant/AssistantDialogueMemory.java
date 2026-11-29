package com.siny.mobilebasic.assistant;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Short-lived, bounded dialogue context for one destination task; never persisted to disk. */
public final class AssistantDialogueMemory {
    public static final int MAX_TURNS = 8;
    private static final int MAX_TURN_CHARS = 240;
    private final ArrayDeque<Turn> turns = new ArrayDeque<>();

    public synchronized void addUser(String text) { add("user", text); }
    public synchronized void addAssistant(String text) { add("assistant", text); }

    public synchronized List<Turn> snapshot() {
        return Collections.unmodifiableList(new ArrayList<>(turns));
    }

    public synchronized List<Turn> snapshotBeforeLatestUser() {
        ArrayList<Turn> result = new ArrayList<>(turns);
        if (!result.isEmpty() && "user".equals(result.get(result.size() - 1).role))
            result.remove(result.size() - 1);
        return Collections.unmodifiableList(result);
    }

    public synchronized void clear() { turns.clear(); }

    private void add(String role, String text) {
        String value = text == null ? "" : text.trim();
        if (value.isEmpty()) return;
        if (value.length() > MAX_TURN_CHARS) value = value.substring(0, MAX_TURN_CHARS);
        turns.addLast(new Turn(role, value));
        while (turns.size() > MAX_TURNS) turns.removeFirst();
    }

    public static final class Turn {
        public final String role;
        public final String content;

        private Turn(String role, String content) {
            this.role = role;
            this.content = content;
        }
    }
}
