package com.nexi.aigent.llm;

import java.util.List;

public record ChatChunk(String delta, String reasoningDelta, List<ToolCallDelta> toolCallDeltas,
                        String finishReason) {

    public ChatChunk {
        toolCallDeltas = toolCallDeltas == null ? List.of() : List.copyOf(toolCallDeltas);
    }
}
