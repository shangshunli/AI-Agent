package com.nexi.aigent.llm;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import org.junit.jupiter.api.Test;

class ChatChunkCollectorTest {

    @Test
    void mergesTextReasoningAndToolCallFragments() {
        ChatChunkCollector collector = new ChatChunkCollector();
        collector.accept(new ChatChunk("你", "先想", List.of(), null));
        collector.accept(new ChatChunk("好", "一下", List.of(new ToolCallDelta(0, "call_1", "calculator", "{\"a\":")), null));
        collector.accept(new ChatChunk("", null, List.of(new ToolCallDelta(0, null, null, "1}")), "tool_calls"));

        ChatResponse response = collector.toResponse();

        assertEquals("你好", response.content());
        assertEquals("先想一下", response.reasoning());
        assertEquals("tool_calls", response.finishReason());
        assertEquals(1, response.toolCalls().size());
        assertEquals("call_1", response.toolCalls().get(0).id());
        assertEquals("calculator", response.toolCalls().get(0).name());
        assertEquals("{\"a\":1}", response.toolCalls().get(0).arguments());
    }

    @Test
    void keepsToolCallsOrderedByIndex() {
        ChatChunkCollector collector = new ChatChunkCollector();
        collector.accept(new ChatChunk(null, null, List.of(
                new ToolCallDelta(1, "call_b", "second", "{}"),
                new ToolCallDelta(0, "call_a", "first", "{}")), null));

        List<ToolCall> calls = collector.toResponse().toolCalls();

        assertEquals(List.of("first", "second"), calls.stream().map(ToolCall::name).toList());
    }
}
