package com.nexi.aigent.api;

import com.nexi.aigent.agent.AgentEvent;
import com.nexi.aigent.agent.AgentEventType;
import com.nexi.aigent.agent.AgentExecutor;
import com.nexi.aigent.agent.AgentRequest;
import com.nexi.aigent.agent.AgentResult;
import com.nexi.aigent.api.dto.AgentChatRequest;
import com.nexi.aigent.api.dto.SessionDetail;
import com.nexi.aigent.config.AgentProperties;
import com.nexi.aigent.store.ConversationStore;
import com.nexi.aigent.store.SessionSummary;
import jakarta.validation.Valid;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.task.TaskExecutor;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

@RestController
@RequestMapping("/api/agent")
public class AgentController {

    private static final Logger log = LoggerFactory.getLogger(AgentController.class);

    private final AgentExecutor agentExecutor;
    private final ConversationStore store;
    private final AgentProperties properties;
    private final TaskExecutor executor;

    public AgentController(AgentExecutor agentExecutor, ConversationStore store, AgentProperties properties,
                           @Qualifier("agentTaskExecutor") TaskExecutor executor) {
        this.agentExecutor = agentExecutor;
        this.store = store;
        this.properties = properties;
        this.executor = executor;
    }

    @PostMapping("/chat")
    public AgentResult chat(@Valid @RequestBody AgentChatRequest request) {
        return agentExecutor.run(toAgentRequest(request));
    }

    @PostMapping(value = "/chat/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter stream(@Valid @RequestBody AgentChatRequest request) {
        SseEmitter emitter = new SseEmitter(properties.getTimeout().toMillis());
        AgentRequest agentRequest = toAgentRequest(request);
        executor.execute(() -> {
            try {
                agentExecutor.runStream(agentRequest, event -> send(emitter, event));
                emitter.complete();
            } catch (StreamClosedException e) {
                log.debug("客户端已断开连接，终止 Agent 执行");
            } catch (Exception e) {
                log.error("Agent 执行失败", e);
                try {
                    send(emitter, new AgentEvent(AgentEventType.ERROR,
                            Map.of("message", e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage())));
                } catch (Exception ignored) {
                    // 连接已断开，无需再处理
                }
                emitter.complete();
            }
        });
        return emitter;
    }

    @DeleteMapping("/sessions/{sessionId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void clearSession(@PathVariable String sessionId) {
        store.clear(sessionId);
    }

    @GetMapping("/sessions")
    public List<SessionSummary> sessions() {
        return store.list();
    }

    @GetMapping("/sessions/{sessionId}")
    public SessionDetail session(@PathVariable String sessionId) {
        return new SessionDetail(sessionId, store.load(sessionId));
    }

    private AgentRequest toAgentRequest(AgentChatRequest request) {
        String sessionId = StringUtils.hasText(request.sessionId())
                ? request.sessionId()
                : UUID.randomUUID().toString();
        return new AgentRequest(request.provider(), request.model(), request.prompt(), sessionId,
                request.maxIterations());
    }

    private void send(SseEmitter emitter, AgentEvent event) {
        try {
            emitter.send(SseEmitter.event().name(event.type().name().toLowerCase()).data(event));
        } catch (IOException | IllegalStateException e) {
            throw new StreamClosedException(e);
        }
    }
}
