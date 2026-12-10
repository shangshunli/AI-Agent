package com.nexi.aigent.llm.tokenplan;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.nexi.aigent.config.AgentProperties;
import com.nexi.aigent.config.TokenPlanProperties;
import com.nexi.aigent.llm.ChatChunk;
import com.nexi.aigent.llm.ChatMessage;
import com.nexi.aigent.llm.ChatRequest;
import com.nexi.aigent.llm.ChatResponse;
import com.nexi.aigent.llm.LlmClient;
import com.nexi.aigent.llm.LlmException;
import com.nexi.aigent.llm.ModelDescriptor;
import com.nexi.aigent.llm.Provider;
import com.nexi.aigent.llm.ToolCall;
import com.nexi.aigent.llm.ToolCallDelta;
import com.nexi.aigent.llm.ToolSpec;
import com.nexi.aigent.llm.Usage;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/** OpenAI 兼容协议客户端，对接千问 Token Plan。 */
@Component
@ConditionalOnProperty(prefix = "llm.token-plan", name = "enabled", havingValue = "true")
public class TokenPlanLlmClient implements LlmClient {

    private static final Logger log = LoggerFactory.getLogger(TokenPlanLlmClient.class);

    private static final String ACTION = "Token Plan 调用失败：";
    private static final int MAX_ATTEMPTS = 3;
    private static final Duration RETRY_BACKOFF = Duration.ofMillis(300);
    private static final Set<String> NON_CHAT_KEYWORDS =
            Set.of("image", "video", "audio", "tts", "asr", "realtime", "wan");

    private final TokenPlanProperties properties;
    private final AgentProperties agentProperties;
    private final ObjectMapper objectMapper;
    private final HttpClient httpClient;
    private volatile List<ModelDescriptor> discovered;

    public TokenPlanLlmClient(TokenPlanProperties properties, AgentProperties agentProperties,
                              ObjectMapper objectMapper) {
        this.properties = properties;
        this.agentProperties = agentProperties;
        this.objectMapper = objectMapper;
        this.httpClient = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(10))
                .build();
    }

    @Override
    public Provider provider() {
        return Provider.TOKEN_PLAN;
    }

    @Override
    public List<ModelDescriptor> models() {
        if (!StringUtils.hasText(properties.getApiKey())) {
            log.warn("未配置 llm.token-plan.api-key，Token Plan 模型不可用");
            return List.of();
        }
        if (!properties.getModels().isEmpty()) {
            return properties.getModels().stream().map(this::descriptor).toList();
        }
        List<ModelDescriptor> cached = discovered;
        if (cached == null) {
            cached = discover();
            discovered = cached;
        }
        return cached;
    }

    @Override
    public String defaultModel() {
        return properties.getDefaultModel();
    }

    @Override
    public ChatResponse chat(ChatRequest request) {
        IOException failure = null;
        for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
            try {
                HttpResponse<String> response = httpClient.send(buildRequest(toBody(request, false), false),
                        HttpResponse.BodyHandlers.ofString());
                if (response.statusCode() != 200) {
                    throw toError(response.statusCode(), response.body());
                }
                return toResponse(objectMapper.readTree(response.body()));
            } catch (IOException e) {
                failure = e;
                backoff(attempt, e);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new LlmException(ACTION + "请求被中断", e);
            }
        }
        throw new LlmException(ACTION + describe(failure), failure);
    }

    @Override
    public Flux<ChatChunk> stream(ChatRequest request) {
        return Flux.defer(() -> streamAttempt(request, 1));
    }

    private Flux<ChatChunk> streamAttempt(ChatRequest request, int attempt) {
        HttpResponse<Stream<String>> response;
        try {
            response = httpClient.send(buildRequest(toBody(request, true), true),
                    HttpResponse.BodyHandlers.ofLines());
        } catch (IOException e) {
            return retryStream(request, attempt, new LlmException(ACTION + describe(e), e));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Flux.error(new LlmException(ACTION + "请求被中断", e));
        }

        Stream<String> lines = response.body();
        if (response.statusCode() != 200) {
            String body = lines.collect(Collectors.joining("\n"));
            lines.close();
            return Flux.error(toError(response.statusCode(), body));
        }

        AtomicBoolean emitted = new AtomicBoolean();
        return Flux.fromStream(lines)
                .mapNotNull(this::toChunk)
                .doOnNext(chunk -> emitted.set(true))
                .onErrorMap(e -> e instanceof LlmException llmException
                        ? llmException
                        : new LlmException(ACTION + describe(e), e))
                .doFinally(signal -> lines.close())
                // 已经输出过内容后重试会造成重复，所以只在首个分片之前重试
                .onErrorResume(e -> emitted.get() ? Flux.error(e) : retryStream(request, attempt, e));
    }

    private Flux<ChatChunk> retryStream(ChatRequest request, int attempt, Throwable cause) {
        if (attempt >= MAX_ATTEMPTS) {
            return Flux.error(cause);
        }
        logRetry("流式", attempt, cause);
        return Mono.delay(RETRY_BACKOFF.multipliedBy(attempt)).thenMany(streamAttempt(request, attempt + 1));
    }

    private void backoff(int attempt, IOException cause) {
        if (attempt >= MAX_ATTEMPTS) {
            return;
        }
        logRetry("非流式", attempt, cause);
        try {
            Thread.sleep(RETRY_BACKOFF.toMillis() * attempt);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new LlmException(ACTION + "请求被中断", e);
        }
    }

    private void logRetry(String mode, int attempt, Throwable cause) {
        Throwable root = cause.getCause() != null ? cause.getCause() : cause;
        log.warn("Token Plan {}请求第 {} 次失败：{}，{}ms 后重试", mode, attempt, describe(root),
                RETRY_BACKOFF.toMillis() * attempt);
    }

    private HttpRequest buildRequest(ObjectNode body, boolean stream) throws IOException {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(baseUrl() + "/chat/completions"))
                .header("Authorization", "Bearer " + properties.getApiKey())
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body),
                        StandardCharsets.UTF_8));
        if (stream) {
            // 流式响应体需要持续读取，请求级超时会中断长回答，由 SSE 连接超时兜底
            builder.header("Accept", "text/event-stream");
        } else {
            builder.timeout(agentProperties.getTimeout());
        }
        return builder.build();
    }

    private List<ModelDescriptor> discover() {
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl() + "/models"))
                    .header("Authorization", "Bearer " + properties.getApiKey())
                    .timeout(agentProperties.getTimeout())
                    .GET()
                    .build();
            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                throw toError(response.statusCode(), response.body());
            }
            List<ModelDescriptor> models = new ArrayList<>();
            for (JsonNode node : objectMapper.readTree(response.body()).path("data")) {
                String id = node.path("id").asText("");
                if (StringUtils.hasText(id) && isChatModel(id)) {
                    models.add(descriptor(id));
                }
            }
            return List.copyOf(models);
        } catch (IOException e) {
            throw new LlmException("获取 Token Plan 模型列表失败：" + describe(e), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new LlmException("获取 Token Plan 模型列表失败：请求被中断", e);
        }
    }

    private boolean isChatModel(String id) {
        String lower = id.toLowerCase(Locale.ROOT);
        return NON_CHAT_KEYWORDS.stream().noneMatch(lower::contains);
    }

    private ModelDescriptor descriptor(String model) {
        return new ModelDescriptor(Provider.TOKEN_PLAN, Provider.TOKEN_PLAN.getDisplayName(), model, model, true, true);
    }

    private String baseUrl() {
        String url = properties.getBaseUrl();
        return url.endsWith("/") ? url.substring(0, url.length() - 1) : url;
    }

    private ObjectNode toBody(ChatRequest request, boolean stream) {
        ObjectNode body = objectMapper.createObjectNode();
        body.put("model", request.model());
        body.put("stream", stream);
        ArrayNode messages = body.putArray("messages");
        for (ChatMessage message : request.messages()) {
            messages.add(toMessage(message));
        }
        if (request.temperature() != null) {
            body.put("temperature", request.temperature());
        }
        if (request.maxTokens() != null) {
            body.put("max_tokens", request.maxTokens());
        }
        if (!request.tools().isEmpty()) {
            ArrayNode tools = body.putArray("tools");
            for (ToolSpec spec : request.tools()) {
                ObjectNode tool = tools.addObject();
                tool.put("type", "function");
                ObjectNode function = tool.putObject("function");
                function.put("name", spec.name());
                function.put("description", spec.description());
                function.set("parameters", spec.parameters());
            }
            body.put("tool_choice", "auto");
        }
        return body;
    }

    private ObjectNode toMessage(ChatMessage message) {
        ObjectNode node = objectMapper.createObjectNode();
        node.put("role", message.role().name().toLowerCase(Locale.ROOT));
        node.put("content", message.content() == null ? "" : message.content());
        if (!message.toolCalls().isEmpty()) {
            ArrayNode calls = node.putArray("tool_calls");
            for (ToolCall call : message.toolCalls()) {
                ObjectNode item = calls.addObject();
                item.put("id", call.id());
                item.put("type", "function");
                ObjectNode function = item.putObject("function");
                function.put("name", call.name());
                function.put("arguments", call.arguments() == null ? "" : call.arguments());
            }
        }
        if (message.toolCallId() != null) {
            node.put("tool_call_id", message.toolCallId());
        }
        if (message.name() != null) {
            node.put("name", message.name());
        }
        return node;
    }

    private ChatResponse toResponse(JsonNode root) {
        JsonNode choice = root.path("choices").path(0);
        JsonNode message = choice.path("message");
        List<ToolCall> calls = new ArrayList<>();
        for (JsonNode call : message.path("tool_calls")) {
            JsonNode function = call.path("function");
            calls.add(new ToolCall(text(call, "id"), text(function, "name"), orEmpty(text(function, "arguments"))));
        }
        JsonNode usage = root.path("usage");
        Usage usageValue = usage.isObject()
                ? new Usage(usage.path("prompt_tokens").asInt(), usage.path("completion_tokens").asInt(),
                        usage.path("total_tokens").asInt())
                : null;
        return new ChatResponse(text(message, "content"), text(message, "reasoning_content"), calls,
                text(choice, "finish_reason"), usageValue);
    }

    private ChatChunk toChunk(String line) {
        if (!line.startsWith("data:")) {
            return null;
        }
        String payload = line.substring("data:".length()).trim();
        if (payload.isEmpty() || "[DONE]".equals(payload)) {
            return null;
        }
        try {
            JsonNode choice = objectMapper.readTree(payload).path("choices").path(0);
            JsonNode delta = choice.path("delta");
            List<ToolCallDelta> deltas = new ArrayList<>();
            for (JsonNode call : delta.path("tool_calls")) {
                JsonNode function = call.path("function");
                JsonNode index = call.path("index");
                deltas.add(new ToolCallDelta(index.isNumber() ? index.asInt() : null, text(call, "id"),
                        text(function, "name"), text(function, "arguments")));
            }
            return new ChatChunk(text(delta, "content"), text(delta, "reasoning_content"), deltas,
                    text(choice, "finish_reason"));
        } catch (IOException e) {
            throw new LlmException(ACTION + "无法解析流式分片：" + payload, e);
        }
    }

    private LlmException toError(int status, String body) {
        try {
            JsonNode error = objectMapper.readTree(body).path("error");
            StringBuilder builder = new StringBuilder(ACTION);
            String code = text(error, "code");
            if (StringUtils.hasText(code)) {
                builder.append('[').append(code).append("] ");
            }
            String message = text(error, "message");
            builder.append(StringUtils.hasText(message) ? message : "HTTP " + status);
            String requestId = text(error, "id");
            if (StringUtils.hasText(requestId)) {
                builder.append("，requestId=").append(requestId);
            }
            return new LlmException(builder.toString());
        } catch (IOException e) {
            return new LlmException(ACTION + "HTTP " + status + " " + body, e);
        }
    }

    private String text(JsonNode node, String field) {
        JsonNode value = node.path(field);
        return value.isMissingNode() || value.isNull() ? null : value.asText();
    }

    private String orEmpty(String value) {
        return value == null ? "" : value;
    }

    private String describe(Throwable e) {
        return e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
    }
}
