package com.nexi.aigent.llm;

import java.util.List;

public record ChatMessage(Role role, String content, List<ToolCall> toolCalls, String toolCallId, String name,
                          String reasoning) {

    public ChatMessage {
        toolCalls = toolCalls == null ? List.of() : List.copyOf(toolCalls);
    }

    public static ChatMessage system(String content) {
        return new ChatMessage(Role.SYSTEM, content, List.of(), null, null, null);
    }

    public static ChatMessage user(String content) {
        return new ChatMessage(Role.USER, content, List.of(), null, null, null);
    }

    public static ChatMessage assistant(String content, List<ToolCall> toolCalls) {
        return assistant(content, toolCalls, null);
    }

    public static ChatMessage assistant(String content, List<ToolCall> toolCalls, String reasoning) {
        return new ChatMessage(Role.ASSISTANT, content, toolCalls, null, null, reasoning);
    }

    public static ChatMessage tool(String toolCallId, String name, String content) {
        return new ChatMessage(Role.TOOL, content, List.of(), toolCallId, name, null);
    }
}
