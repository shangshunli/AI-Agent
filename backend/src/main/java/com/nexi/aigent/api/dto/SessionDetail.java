package com.nexi.aigent.api.dto;

import com.nexi.aigent.llm.ChatMessage;
import java.util.List;

public record SessionDetail(String sessionId, List<ChatMessage> messages) {
}
