package com.nexi.aigent.agent;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexi.aigent.config.AgentProperties;
import com.nexi.aigent.llm.ChatChunk;
import com.nexi.aigent.llm.ChatMessage;
import com.nexi.aigent.llm.ChatRequest;
import com.nexi.aigent.llm.ChatResponse;
import com.nexi.aigent.llm.DefaultLlmRegistry;
import com.nexi.aigent.llm.LlmClient;
import com.nexi.aigent.llm.ModelDescriptor;
import com.nexi.aigent.llm.Provider;
import com.nexi.aigent.llm.Role;
import com.nexi.aigent.llm.ToolCall;
import com.nexi.aigent.llm.ToolCallDelta;
import com.nexi.aigent.llm.ToolSpec;
import com.nexi.aigent.store.ConversationStore;
import com.nexi.aigent.store.InMemoryConversationStore;
import com.nexi.aigent.tool.ToolRegistry;
import com.nexi.aigent.tool.ToolResult;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;

class AgentExecutorTest {

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    @Test
    void loopsUntilModelStopsCallingTools() {
        FakeLlmClient client = new FakeLlmClient(
                new ChatResponse("先查时间", null, List.of(new ToolCall(null, "echo", "{\"a\":1}")), "tool_calls", null),
                new ChatResponse("最终答案", null, List.of(), "stop", null));
        ConversationStore store = new InMemoryConversationStore();
        AgentExecutor executor = newExecutor(client, store);

        AgentResult result = executor.run(new AgentRequest(Provider.QWEN, "fake-model", "问题", "s1", null));

        assertEquals("最终答案", result.answer());
        assertEquals(2, result.iterations());
        assertFalse(result.reachedLimit());
        assertEquals(1, result.steps().size());
        assertEquals("echo", result.steps().get(0).toolCalls().get(0).name());

        ChatRequest secondRound = client.requests.get(1);
        assertFalse(secondRound.tools().isEmpty());
        ChatMessage toolMessage = secondRound.messages().get(secondRound.messages().size() - 1);
        assertEquals(Role.TOOL, toolMessage.role());
        assertEquals("call_1_0", toolMessage.toolCallId());
        assertEquals("result:{\"a\":1}", toolMessage.content());

        assertEquals(4, store.load("s1").size());
    }

    @Test
    void emitsStreamEventsForEveryPhase() {
        FakeLlmClient client = new FakeLlmClient(
                new ChatResponse("", null, List.of(new ToolCall("call_x", "echo", "{}")), "tool_calls", null),
                new ChatResponse("答案", null, List.of(), "stop", null));
        AgentExecutor executor = newExecutor(client, new InMemoryConversationStore());

        List<AgentEventType> types = new ArrayList<>();
        executor.runStream(new AgentRequest(Provider.QWEN, "fake-model", "问题", "s2", null), event -> types.add(event.type()));

        assertEquals(List.of(AgentEventType.ITERATION, AgentEventType.TOOL_CALL, AgentEventType.TOOL_RESULT,
                AgentEventType.ITERATION, AgentEventType.TOKEN, AgentEventType.DONE), types);
    }

    @Test
    void emitsReasoningAndKeepsItInSession() {
        FakeLlmClient client = new FakeLlmClient(
                new ChatResponse("", "先查时间", List.of(new ToolCall("call_x", "echo", "{}")), "tool_calls", null),
                new ChatResponse("答案", "再总结", List.of(), "stop", null));
        ConversationStore store = new InMemoryConversationStore();
        AgentExecutor executor = newExecutor(client, store);

        List<AgentEventType> types = new ArrayList<>();
        executor.runStream(new AgentRequest(Provider.QWEN, "fake-model", "问题", "s4", null),
                event -> types.add(event.type()));

        assertEquals(List.of(AgentEventType.ITERATION, AgentEventType.REASONING, AgentEventType.TOOL_CALL,
                AgentEventType.TOOL_RESULT, AgentEventType.ITERATION, AgentEventType.REASONING,
                AgentEventType.TOKEN, AgentEventType.DONE), types);

        List<ChatMessage> history = store.load("s4");
        assertEquals("先查时间", history.get(1).reasoning());
        assertEquals("再总结", history.get(3).reasoning());
    }

    @Test
    void stopsWithFinalAnswerWhenIterationLimitReached() {
        FakeLlmClient client = new FakeLlmClient(
                new ChatResponse("", null, List.of(new ToolCall(null, "echo", "{}")), "tool_calls", null),
                new ChatResponse("", null, List.of(new ToolCall(null, "echo", "{}")), "tool_calls", null),
                new ChatResponse("收尾答案", null, List.of(), "stop", null));
        AgentExecutor executor = newExecutor(client, new InMemoryConversationStore());

        AgentResult result = executor.run(new AgentRequest(Provider.QWEN, "fake-model", "问题", "s3", 2));

        assertTrue(result.reachedLimit());
        assertEquals("收尾答案", result.answer());
        assertTrue(client.requests.get(2).tools().isEmpty());
    }

    private AgentExecutor newExecutor(LlmClient client, ConversationStore store) {
        AgentProperties properties = new AgentProperties();
        properties.setSystemPrompt("system");
        properties.setMaxIterations(5);
        return new AgentExecutor(new DefaultLlmRegistry(List.of(client)), new FakeToolRegistry(), store, properties);
    }

    private static final class FakeToolRegistry implements ToolRegistry {

        @Override
        public List<ToolSpec> specs() {
            return List.of(new ToolSpec("echo", "echo tool", OBJECT_MAPPER.createObjectNode()));
        }

        @Override
        public ToolResult execute(String name, String argumentsJson) {
            return new ToolResult(true, "result:" + argumentsJson);
        }
    }

    private static final class FakeLlmClient implements LlmClient {

        private final List<ChatResponse> responses;
        private final List<ChatRequest> requests = new ArrayList<>();
        private int index;

        private FakeLlmClient(ChatResponse... responses) {
            this.responses = List.of(responses);
        }

        @Override
        public Provider provider() {
            return Provider.QWEN;
        }

        @Override
        public List<ModelDescriptor> models() {
            return List.of(new ModelDescriptor(Provider.QWEN, Provider.QWEN.getDisplayName(), "fake-model",
                    "fake-model", true, true));
        }

        @Override
        public String defaultModel() {
            return "fake-model";
        }

        @Override
        public ChatResponse chat(ChatRequest request) {
            requests.add(request);
            return responses.get(Math.min(index++, responses.size() - 1));
        }

        @Override
        public Flux<ChatChunk> stream(ChatRequest request) {
            ChatResponse response = chat(request);
            List<ToolCallDelta> deltas = new ArrayList<>();
            for (int i = 0; i < response.toolCalls().size(); i++) {
                ToolCall call = response.toolCalls().get(i);
                deltas.add(new ToolCallDelta(i, call.id(), call.name(), call.arguments()));
            }
            return Flux.just(new ChatChunk(response.content(), response.reasoning(), deltas, response.finishReason()));
        }
    }
}
