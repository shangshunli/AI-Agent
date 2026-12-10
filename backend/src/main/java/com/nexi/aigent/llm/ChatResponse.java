package com.nexi.aigent.llm;

import java.util.List;

public record ChatResponse(String content, String reasoning, List<ToolCall> toolCalls, String finishReason,
                           Usage usage) {

    public ChatResponse {
        toolCalls = toolCalls == null ? List.of() : List.copyOf(toolCalls);
    }
}
