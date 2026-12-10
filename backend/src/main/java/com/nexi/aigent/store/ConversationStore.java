package com.nexi.aigent.store;

import com.nexi.aigent.llm.ChatMessage;
import java.util.List;

public interface ConversationStore {

    List<ChatMessage> load(String sessionId);

    void append(String sessionId, List<ChatMessage> messages);

    void clear(String sessionId);

    List<SessionSummary> list();
}
