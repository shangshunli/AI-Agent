package com.nexi.aigent.store;

import com.nexi.aigent.llm.ChatMessage;
import com.nexi.aigent.llm.Role;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;

@Component
public class InMemoryConversationStore implements ConversationStore {

    private static final int TITLE_MAX_LENGTH = 30;

    private final Map<String, Session> sessions = new ConcurrentHashMap<>();

    @Override
    public List<ChatMessage> load(String sessionId) {
        Session session = sessions.get(sessionId);
        return session == null ? List.of() : session.snapshot();
    }

    @Override
    public void append(String sessionId, List<ChatMessage> messages) {
        sessions.computeIfAbsent(sessionId, key -> new Session()).append(messages);
    }

    @Override
    public void clear(String sessionId) {
        sessions.remove(sessionId);
    }

    @Override
    public List<SessionSummary> list() {
        return sessions.entrySet().stream()
                .map(entry -> entry.getValue().summary(entry.getKey()))
                .sorted(Comparator.comparing(SessionSummary::updatedAt).reversed())
                .toList();
    }

    private static String title(List<ChatMessage> messages) {
        return messages.stream()
                .filter(message -> message.role() == Role.USER)
                .map(ChatMessage::content)
                .findFirst()
                .map(content -> content.length() > TITLE_MAX_LENGTH
                        ? content.substring(0, TITLE_MAX_LENGTH) + "..."
                        : content)
                .orElse("新会话");
    }

    private static final class Session {

        private final List<ChatMessage> messages = new ArrayList<>();
        private Instant updatedAt = Instant.now();

        private synchronized void append(List<ChatMessage> newMessages) {
            messages.addAll(newMessages);
            updatedAt = Instant.now();
        }

        private synchronized List<ChatMessage> snapshot() {
            return List.copyOf(messages);
        }

        private synchronized SessionSummary summary(String sessionId) {
            return new SessionSummary(sessionId, title(messages), messages.size(), updatedAt);
        }
    }
}
