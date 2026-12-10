package com.nexi.aigent.agent;

import com.nexi.aigent.config.AgentProperties;
import com.nexi.aigent.llm.ChatChunkCollector;
import com.nexi.aigent.llm.ChatMessage;
import com.nexi.aigent.llm.ChatRequest;
import com.nexi.aigent.llm.ChatResponse;
import com.nexi.aigent.llm.LlmClient;
import com.nexi.aigent.llm.LlmRegistry;
import com.nexi.aigent.llm.ModelDescriptor;
import com.nexi.aigent.llm.ToolCall;
import com.nexi.aigent.store.ConversationStore;
import com.nexi.aigent.tool.ToolRegistry;
import com.nexi.aigent.tool.ToolResult;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

@Component
public class AgentExecutor {

    private static final int MAX_CONSECUTIVE_TOOL_FAILURES = 3;

    private final LlmRegistry registry;
    private final ToolRegistry tools;
    private final ConversationStore store;
    private final AgentProperties properties;

    public AgentExecutor(LlmRegistry registry, ToolRegistry tools, ConversationStore store,
                         AgentProperties properties) {
        this.registry = registry;
        this.tools = tools;
        this.store = store;
        this.properties = properties;
    }

    public AgentResult run(AgentRequest request) {
        return execute(request, null);
    }

    public void runStream(AgentRequest request, AgentEventSink sink) {
        execute(request, sink);
    }

    private AgentResult execute(AgentRequest request, AgentEventSink sink) {
        ModelDescriptor model = registry.resolve(request.provider(), request.model());
        LlmClient client = registry.client(request.provider());
        int maxIterations = request.maxIterations() == null
                ? properties.getMaxIterations()
                : Math.max(1, request.maxIterations());

        List<ChatMessage> messages = new ArrayList<>();
        messages.add(ChatMessage.system(properties.getSystemPrompt()));
        messages.addAll(store.load(request.sessionId()));

        List<ChatMessage> produced = new ArrayList<>();
        ChatMessage userMessage = ChatMessage.user(request.prompt());
        messages.add(userMessage);
        produced.add(userMessage);

        List<AgentStep> steps = new ArrayList<>();
        String answer = "";
        boolean reachedLimit = false;
        int iterations = 0;
        int consecutiveFailures = 0;

        while (iterations < maxIterations) {
            iterations++;
            emit(sink, AgentEventType.ITERATION, Map.of("iteration", iterations, "maxIterations", maxIterations));

            ChatResponse response = callModel(client,
                    new ChatRequest(model.model(), messages, tools.specs(), null, null), sink);
            List<ToolCall> toolCalls = withUniqueIds(response.toolCalls(), iterations);
            ChatMessage assistantMessage = ChatMessage.assistant(response.content(), toolCalls, response.reasoning());
            messages.add(assistantMessage);
            produced.add(assistantMessage);

            if (toolCalls.isEmpty()) {
                answer = safe(response.content());
                break;
            }

            List<ToolInvocation> invocations = new ArrayList<>();
            boolean anySuccess = false;
            for (ToolCall call : toolCalls) {
                emit(sink, AgentEventType.TOOL_CALL, Map.of(
                        "iteration", iterations,
                        "id", safe(call.id()),
                        "name", safe(call.name()),
                        "arguments", safe(call.arguments())));

                long startedAt = System.currentTimeMillis();
                ToolResult result = tools.execute(call.name(), call.arguments());
                long durationMs = System.currentTimeMillis() - startedAt;

                emit(sink, AgentEventType.TOOL_RESULT, Map.of(
                        "id", safe(call.id()),
                        "name", safe(call.name()),
                        "success", result.success(),
                        "output", safe(result.output()),
                        "durationMs", durationMs));

                invocations.add(new ToolInvocation(call.id(), call.name(), call.arguments(), result.output(),
                        result.success(), durationMs));
                ChatMessage toolMessage = ChatMessage.tool(call.id(), call.name(), result.output());
                messages.add(toolMessage);
                produced.add(toolMessage);
                anySuccess |= result.success();
            }
            steps.add(new AgentStep(iterations, response.content(), invocations));

            consecutiveFailures = anySuccess ? 0 : consecutiveFailures + 1;
            if (consecutiveFailures >= MAX_CONSECUTIVE_TOOL_FAILURES) {
                answer = StringUtils.hasText(response.content()) ? response.content() : "工具连续调用失败，已中止。";
                break;
            }

            if (iterations == maxIterations) {
                reachedLimit = true;
                ChatResponse finalResponse = callModel(client,
                        new ChatRequest(model.model(), messages, List.of(), null, null), sink);
                answer = safe(finalResponse.content());
                produced.add(ChatMessage.assistant(answer, List.of(), finalResponse.reasoning()));
            }
        }

        store.append(request.sessionId(), produced);
        emit(sink, AgentEventType.DONE, Map.of(
                "sessionId", safe(request.sessionId()),
                "answer", answer,
                "iterations", iterations,
                "reachedLimit", reachedLimit));
        return new AgentResult(request.sessionId(), answer, steps, iterations, reachedLimit);
    }

    /** 模型可能不返回工具调用 id，此处补齐唯一 id，保证回填的 tool 消息能与 assistant 消息对应。 */
    private List<ToolCall> withUniqueIds(List<ToolCall> calls, int iteration) {
        List<ToolCall> normalized = new ArrayList<>(calls.size());
        for (int index = 0; index < calls.size(); index++) {
            ToolCall call = calls.get(index);
            normalized.add(StringUtils.hasText(call.id())
                    ? call
                    : new ToolCall("call_" + iteration + "_" + index, call.name(), call.arguments()));
        }
        return normalized;
    }

    private ChatResponse callModel(LlmClient client, ChatRequest request, AgentEventSink sink) {
        if (sink == null) {
            return client.chat(request);
        }
        ChatChunkCollector collector = new ChatChunkCollector();
        client.stream(request)
                .doOnNext(chunk -> {
                    collector.accept(chunk);
                    if (StringUtils.hasText(chunk.reasoningDelta())) {
                        emit(sink, AgentEventType.REASONING, Map.of("delta", chunk.reasoningDelta()));
                    }
                    if (StringUtils.hasText(chunk.delta())) {
                        emit(sink, AgentEventType.TOKEN, Map.of("delta", chunk.delta()));
                    }
                })
                .blockLast();
        return collector.toResponse();
    }

    private void emit(AgentEventSink sink, AgentEventType type, Map<String, Object> data) {
        if (sink != null) {
            sink.emit(new AgentEvent(type, data));
        }
    }

    private String safe(String value) {
        return value == null ? "" : value;
    }
}
