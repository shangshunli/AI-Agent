package com.nexi.aigent.llm.tokenplan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexi.aigent.config.AgentProperties;
import com.nexi.aigent.config.TokenPlanProperties;
import com.nexi.aigent.llm.ChatChunkCollector;
import com.nexi.aigent.llm.ChatMessage;
import com.nexi.aigent.llm.ChatRequest;
import com.nexi.aigent.llm.ChatResponse;
import com.nexi.aigent.llm.LlmException;
import com.nexi.aigent.llm.ModelDescriptor;
import com.nexi.aigent.llm.Provider;
import com.nexi.aigent.llm.ToolCall;
import com.nexi.aigent.llm.ToolSpec;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class TokenPlanLlmClientTest {

    private static final String CHAT_PATH = "/compatible-mode/v1/chat/completions";
    private static final String MODELS_PATH = "/compatible-mode/v1/models";

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final List<String> requestBodies = new ArrayList<>();
    private HttpServer server;
    private HttpServer flakyServer;
    private TokenPlanLlmClient client;

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.start();
        TokenPlanProperties properties = new TokenPlanProperties();
        properties.setApiKey("test-key");
        properties.setBaseUrl("http://127.0.0.1:" + server.getAddress().getPort() + "/compatible-mode/v1");
        client = new TokenPlanLlmClient(properties, new AgentProperties(), objectMapper);
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
        if (flakyServer != null) {
            flakyServer.stop(0);
        }
    }

    @Test
    void mapsToolCallsAndUsage() {
        respond(CHAT_PATH, 200, """
                {"choices":[{"index":0,"message":{"role":"assistant","content":"","reasoning_content":"需要查时间",
                "tool_calls":[{"id":"call_1","type":"function","function":{"name":"get_current_time","arguments":"{}"}}]},
                "finish_reason":"tool_calls"}],
                "usage":{"prompt_tokens":10,"completion_tokens":5,"total_tokens":15}}""");

        ChatResponse response = client.chat(request(List.of(ChatMessage.user("现在几点"))));

        assertEquals("需要查时间", response.reasoning());
        assertEquals("tool_calls", response.finishReason());
        assertEquals(1, response.toolCalls().size());
        ToolCall call = response.toolCalls().get(0);
        assertEquals("call_1", call.id());
        assertEquals("get_current_time", call.name());
        assertEquals("{}", call.arguments());
        assertEquals(15, response.usage().totalTokens());
    }

    @Test
    void sendsAssistantToolCallsAndToolResultsBack() throws IOException {
        respond(CHAT_PATH, 200, "{\"choices\":[{\"message\":{\"content\":\"ok\"},\"finish_reason\":\"stop\"}]}");

        client.chat(request(List.of(
                ChatMessage.user("现在几点"),
                ChatMessage.assistant("", List.of(new ToolCall("call_1", "get_current_time", "{}"))),
                ChatMessage.tool("call_1", "get_current_time", "2026-12-10 11:20:00"))));

        JsonNode messages = objectMapper.readTree(requestBodies.get(0)).path("messages");
        assertEquals("assistant", messages.path(1).path("role").asText());
        assertEquals("call_1", messages.path(1).path("tool_calls").path(0).path("id").asText());
        assertEquals("tool", messages.path(2).path("role").asText());
        assertEquals("call_1", messages.path(2).path("tool_call_id").asText());
        assertEquals("2026-12-10 11:20:00", messages.path(2).path("content").asText());
    }

    @Test
    void mergesStreamChunks() {
        respond(CHAT_PATH, 200, String.join("\n",
                "data: {\"choices\":[{\"delta\":{\"reasoning_content\":\"先想\"}}]}",
                "",
                "data: {\"choices\":[{\"delta\":{\"content\":\"你\"}}]}",
                "",
                "data: {\"choices\":[{\"delta\":{\"content\":\"好\"}}]}",
                "",
                "data: {\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,\"id\":\"call_1\","
                        + "\"function\":{\"name\":\"calculator\",\"arguments\":\"\"}}]}}]}",
                "",
                "data: {\"choices\":[{\"delta\":{\"tool_calls\":[{\"index\":0,"
                        + "\"function\":{\"arguments\":\"{\\\"expression\\\":\\\"1+1\\\"}\"}}]}}]}",
                "",
                "data: {\"choices\":[{\"delta\":{},\"finish_reason\":\"tool_calls\"}]}",
                "",
                "data: [DONE]",
                ""));

        ChatChunkCollector collector = new ChatChunkCollector();
        client.stream(request(List.of(ChatMessage.user("你好")))).doOnNext(collector::accept).blockLast();
        ChatResponse response = collector.toResponse();

        assertEquals("你好", response.content());
        assertEquals("先想", response.reasoning());
        assertEquals("tool_calls", response.finishReason());
        assertEquals(1, response.toolCalls().size());
        assertEquals("calculator", response.toolCalls().get(0).name());
        assertEquals("{\"expression\":\"1+1\"}", response.toolCalls().get(0).arguments());
    }

    @Test
    void formatsUpstreamError() {
        respond(CHAT_PATH, 401, """
                {"error":{"message":"Invalid API-key provided.","id":"req-9",
                "type":"invalid_request_error","code":"invalid_api_key"}}""");

        LlmException exception = assertThrows(LlmException.class,
                () -> client.chat(request(List.of(ChatMessage.user("hi")))));

        assertEquals("Token Plan 调用失败：[invalid_api_key] Invalid API-key provided.，requestId=req-9",
                exception.getMessage());
    }

    @Test
    void discoversChatModelsOnly() {
        respond(MODELS_PATH, 200, """
                {"data":[{"id":"qwen3.7-plus"},{"id":"wan2.7-image"},{"id":"qwen-audio-3.0-tts-plus"}]}""");

        List<ModelDescriptor> models = client.models();

        assertEquals(List.of("qwen3.7-plus"), models.stream().map(ModelDescriptor::model).toList());
        assertEquals(Provider.TOKEN_PLAN, models.get(0).provider());
    }

    @Test
    void retriesChatAfterConnectionReset() {
        AtomicInteger attempts = new AtomicInteger();
        TokenPlanLlmClient flakyClient = flakyClient(attempts,
                "{\"choices\":[{\"message\":{\"content\":\"ok\"},\"finish_reason\":\"stop\"}]}");

        ChatResponse response = flakyClient.chat(request(List.of(ChatMessage.user("hi"))));

        assertEquals("ok", response.content());
        assertEquals(2, attempts.get());
    }

    @Test
    void retriesStreamBeforeFirstChunk() {
        AtomicInteger attempts = new AtomicInteger();
        TokenPlanLlmClient flakyClient = flakyClient(attempts, String.join("\n",
                "data: {\"choices\":[{\"delta\":{\"content\":\"你好\"}}]}",
                "",
                "data: [DONE]",
                ""));

        ChatChunkCollector collector = new ChatChunkCollector();
        flakyClient.stream(request(List.of(ChatMessage.user("你好")))).doOnNext(collector::accept).blockLast();

        assertEquals("你好", collector.toResponse().content());
        assertEquals(2, attempts.get());
    }

    private ChatRequest request(List<ChatMessage> messages) {
        return new ChatRequest("qwen3.7-plus", messages,
                List.of(new ToolSpec("get_current_time", "获取当前时间", objectMapper.createObjectNode())),
                null, null);
    }

    /** 首次请求直接断开连接（模拟 Connection reset），后续请求返回正常响应体。 */
    private TokenPlanLlmClient flakyClient(AtomicInteger attempts, String body) {
        try {
            flakyServer = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        flakyServer.createContext(CHAT_PATH, exchange -> {
            exchange.getRequestBody().readAllBytes();
            if (attempts.incrementAndGet() == 1) {
                exchange.close();
                return;
            }
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        flakyServer.start();
        TokenPlanProperties properties = new TokenPlanProperties();
        properties.setApiKey("test-key");
        properties.setBaseUrl("http://127.0.0.1:" + flakyServer.getAddress().getPort() + "/compatible-mode/v1");
        return new TokenPlanLlmClient(properties, new AgentProperties(), objectMapper);
    }

    private void respond(String path, int status, String body) {
        server.createContext(path, exchange -> {
            requestBodies.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
    }
}
