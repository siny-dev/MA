package com.siny.mobilebasic.assistant;

import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public final class AssistantDialogueMemoryTest {
    @Test public void keepsClarificationQuestionAndReplyWithinCurrentTask() {
        AssistantDialogueMemory memory = new AssistantDialogueMemory();
        memory.addUser("피부과 어디가 가까워?");
        memory.addAssistant("어느 동네에서 찾을까요?");
        memory.addUser("부산 금정구 서동이야");

        List<AssistantDialogueMemory.Turn> prior = memory.snapshotBeforeLatestUser();
        assertEquals(2, prior.size());
        assertEquals("어느 동네에서 찾을까요?", prior.get(1).content);
        assertEquals(3, memory.snapshot().size());
    }

    @Test public void boundsTurnCountAndLengthForOneInMemoryConversation() {
        AssistantDialogueMemory memory = new AssistantDialogueMemory();
        for (int i = 0; i < AssistantDialogueMemory.MAX_TURNS + 3; i++) memory.addUser("발화 " + i);
        assertEquals(AssistantDialogueMemory.MAX_TURNS, memory.snapshot().size());
        assertEquals("발화 3", memory.snapshot().get(0).content);

        memory.addAssistant("응답".repeat(300));
        assertEquals(240, memory.snapshot().get(memory.snapshot().size() - 1).content.length());
        memory.clear();
        assertTrue(memory.snapshot().isEmpty());
    }

    @Test public void ignoresEmptyTurnsAndClearsConversationState() {
        AssistantDialogueMemory memory = new AssistantDialogueMemory();
        memory.addUser("  ");
        memory.addAssistant("확인할게요.");
        assertEquals(1, memory.snapshot().size());
        assertTrue(memory.snapshot().get(0).content.length() > 0);
    }
}
