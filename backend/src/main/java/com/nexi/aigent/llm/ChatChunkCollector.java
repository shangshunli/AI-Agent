package com.nexi.aigent.llm;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * 把流式分片合并成一次完整响应：文本与思考过程分别拼接，工具调用按 index 归并、参数增量拼接。
 */
public class ChatChunkCollector {

    private final StringBuilder text = new StringBuilder();
    private final StringBuilder reasoning = new StringBuilder();
    private final Map<Integer, PartialToolCall> toolCalls = new TreeMap<>();
    private String finishReason;
    private int nextIndex;

    public void accept(ChatChunk chunk) {
        if (chunk.delta() != null) {
            text.append(chunk.delta());
        }
        if (chunk.reasoningDelta() != null) {
            reasoning.append(chunk.reasoningDelta());
        }
        if (chunk.finishReason() != null) {
            finishReason = chunk.finishReason();
        }
        for (ToolCallDelta delta : chunk.toolCallDeltas()) {
            int index = delta.index() != null ? delta.index() : nextIndex;
            nextIndex = Math.max(nextIndex, index + 1);
            PartialToolCall call = toolCalls.computeIfAbsent(index, key -> new PartialToolCall());
            if (delta.id() != null) {
                call.id = delta.id();
            }
            if (delta.name() != null) {
                call.name = delta.name();
            }
            if (delta.argumentsDelta() != null) {
                call.arguments.append(delta.argumentsDelta());
            }
        }
    }

    public ChatResponse toResponse() {
        List<ToolCall> calls = new ArrayList<>();
        toolCalls.forEach((index, call) -> calls.add(new ToolCall(call.id, call.name, call.arguments.toString())));
        return new ChatResponse(text.toString(), reasoning.toString(), calls, finishReason, null);
    }

    private static final class PartialToolCall {
        private String id;
        private String name;
        private final StringBuilder arguments = new StringBuilder();
    }
}
