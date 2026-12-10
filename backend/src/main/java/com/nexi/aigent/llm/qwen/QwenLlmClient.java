package com.nexi.aigent.llm.qwen;

import com.alibaba.dashscope.aigc.generation.Generation;
import com.alibaba.dashscope.aigc.generation.GenerationOutput;
import com.alibaba.dashscope.aigc.generation.GenerationParam;
import com.alibaba.dashscope.aigc.generation.GenerationResult;
import com.alibaba.dashscope.common.Message;
import com.alibaba.dashscope.common.Status;
import com.alibaba.dashscope.exception.ApiException;
import com.alibaba.dashscope.exception.InputRequiredException;
import com.alibaba.dashscope.exception.NoApiKeyException;
import com.alibaba.dashscope.tools.FunctionDefinition;
import com.alibaba.dashscope.tools.ToolBase;
import com.alibaba.dashscope.tools.ToolCallBase;
import com.alibaba.dashscope.tools.ToolCallFunction;
import com.alibaba.dashscope.tools.ToolFunction;
import com.google.gson.JsonParser;
import com.nexi.aigent.config.QwenProperties;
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
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import reactor.core.publisher.Flux;

@Component
@ConditionalOnProperty(prefix = "llm.qwen", name = "enabled", havingValue = "true")
public class QwenLlmClient implements LlmClient {

    private static final Logger log = LoggerFactory.getLogger(QwenLlmClient.class);

    private static final Map<String, String> ERROR_HINTS = Map.of(
            "Arrearage", "账号欠费或状态异常，请前往阿里云费用中心结清欠费后重试",
            "Throttling.RateQuota", "触发调用限流，请稍后重试",
            "AllocationQuota.FreeTierOnly", "免费额度已用尽，请充值或关闭“仅使用免费额度”模式");

    private final QwenProperties properties;
    private final Generation generation;

    public QwenLlmClient(QwenProperties properties) {
        this.properties = properties;
        this.generation = StringUtils.hasText(properties.getBaseUrl())
                ? new Generation("https", properties.getBaseUrl())
                : new Generation();
    }

    @Override
    public Provider provider() {
        return Provider.QWEN;
    }

    @Override
    public List<ModelDescriptor> models() {
        if (!StringUtils.hasText(properties.getApiKey())) {
            log.warn("未配置 llm.qwen.api-key，千问模型不可用");
            return List.of();
        }
        return properties.getModels().stream()
                .map(model -> new ModelDescriptor(Provider.QWEN, Provider.QWEN.getDisplayName(), model, model, true, true))
                .toList();
    }

    @Override
    public String defaultModel() {
        return properties.getDefaultModel();
    }

    @Override
    public ChatResponse chat(ChatRequest request) {
        try {
            return toResponse(generation.call(toParam(request, false)));
        } catch (ApiException | NoApiKeyException | InputRequiredException e) {
            throw toLlmException("千问调用失败：", e);
        }
    }

    @Override
    public Flux<ChatChunk> stream(ChatRequest request) {
        try {
            return Flux.from(generation.streamCall(toParam(request, true)))
                    .map(this::toChunk)
                    .onErrorMap(e -> toLlmException("千问流式调用失败：", e));
        } catch (ApiException | NoApiKeyException | InputRequiredException e) {
            return Flux.error(toLlmException("千问流式调用失败：", e));
        }
    }

    LlmException toLlmException(String action, Throwable e) {
        if (e instanceof LlmException llmException) {
            return llmException;
        }
        return new LlmException(action + describe(unwrap(e)), e);
    }

    private Throwable unwrap(Throwable e) {
        Throwable current = e;
        while (!(current instanceof ApiException) && current.getCause() != null && current.getCause() != current) {
            current = current.getCause();
        }
        return current;
    }

    private String describe(Throwable e) {
        if (e instanceof ApiException apiException && apiException.getStatus() != null) {
            Status status = apiException.getStatus();
            StringBuilder text = new StringBuilder();
            if (StringUtils.hasText(status.getCode())) {
                text.append('[').append(status.getCode()).append("] ");
            }
            if (StringUtils.hasText(status.getMessage())) {
                text.append(status.getMessage());
            }
            String hint = ERROR_HINTS.get(status.getCode());
            if (hint != null) {
                text.append("（").append(hint).append("）");
            }
            if (StringUtils.hasText(status.getRequestId())) {
                text.append("，requestId=").append(status.getRequestId());
            }
            return text.toString();
        }
        return e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
    }

    private GenerationParam toParam(ChatRequest request, boolean stream) {
        GenerationParam.GenerationParamBuilder<?, ?> builder = GenerationParam.builder();
        builder.model(request.model())
                .apiKey(properties.getApiKey())
                .messages(toMessages(request.messages()))
                .resultFormat(GenerationParam.ResultFormat.MESSAGE)
                .incrementalOutput(stream);
        if (request.temperature() != null) {
            builder.temperature(request.temperature().floatValue());
        }
        if (request.maxTokens() != null) {
            builder.maxTokens(request.maxTokens());
        }
        if (!request.tools().isEmpty()) {
            builder.tools(toTools(request.tools()));
        }
        if (StringUtils.hasText(properties.getWorkspace())) {
            builder.workspace(properties.getWorkspace());
        }
        return builder.build();
    }

    private List<Message> toMessages(List<ChatMessage> messages) {
        return messages.stream().map(this::toMessage).toList();
    }

    private Message toMessage(ChatMessage message) {
        Message.MessageBuilder<?, ?> builder = Message.builder();
        builder.role(message.role().name().toLowerCase(Locale.ROOT));
        if (message.content() != null) {
            builder.content(message.content());
        }
        if (!message.toolCalls().isEmpty()) {
            builder.toolCalls(message.toolCalls().stream().map(this::toToolCall).toList());
        }
        if (message.toolCallId() != null) {
            builder.toolCallId(message.toolCallId());
        }
        if (message.name() != null) {
            builder.name(message.name());
        }
        return builder.build();
    }

    private ToolCallBase toToolCall(ToolCall call) {
        ToolCallFunction toolCall = new ToolCallFunction();
        toolCall.setId(call.id());
        toolCall.setType("function");
        ToolCallFunction.CallFunction function = toolCall.new CallFunction();
        function.setName(call.name());
        function.setArguments(call.arguments());
        toolCall.setFunction(function);
        return toolCall;
    }

    private List<ToolBase> toTools(List<ToolSpec> specs) {
        return specs.stream().map(this::toTool).toList();
    }

    private ToolBase toTool(ToolSpec spec) {
        FunctionDefinition function = FunctionDefinition.builder()
                .name(spec.name())
                .description(spec.description())
                .parameters(JsonParser.parseString(spec.parameters().toString()).getAsJsonObject())
                .build();
        return ToolFunction.builder().type("function").function(function).build();
    }

    private ChatResponse toResponse(GenerationResult result) {
        GenerationOutput.Choice choice = firstChoice(result);
        Message message = choice.getMessage();
        Usage usage = result.getUsage() == null
                ? null
                : new Usage(result.getUsage().getInputTokens(), result.getUsage().getOutputTokens(),
                        result.getUsage().getTotalTokens());
        return new ChatResponse(message == null ? null : message.getContent(), null, toToolCalls(message),
                choice.getFinishReason(), usage);
    }

    private ChatChunk toChunk(GenerationResult result) {
        GenerationOutput.Choice choice = firstChoice(result);
        Message message = choice.getMessage();
        List<ToolCallDelta> deltas = List.of();
        if (message != null && message.getToolCalls() != null) {
            deltas = message.getToolCalls().stream()
                    .filter(ToolCallFunction.class::isInstance)
                    .map(ToolCallFunction.class::cast)
                    .map(call -> new ToolCallDelta(call.getIndex(), call.getId(), call.getFunction().getName(),
                            call.getFunction().getArguments()))
                    .toList();
        }
        return new ChatChunk(message == null ? null : message.getContent(), null, deltas, choice.getFinishReason());
    }

    private List<ToolCall> toToolCalls(Message message) {
        if (message == null || message.getToolCalls() == null) {
            return List.of();
        }
        return message.getToolCalls().stream()
                .filter(ToolCallFunction.class::isInstance)
                .map(ToolCallFunction.class::cast)
                .map(call -> new ToolCall(call.getId(), call.getFunction().getName(),
                        call.getFunction().getArguments()))
                .toList();
    }

    private GenerationOutput.Choice firstChoice(GenerationResult result) {
        GenerationOutput output = result.getOutput();
        if (output == null || output.getChoices() == null || output.getChoices().isEmpty()) {
            throw new LlmException("千问未返回有效结果: " + result.getMessage());
        }
        return output.getChoices().get(0);
    }
}
