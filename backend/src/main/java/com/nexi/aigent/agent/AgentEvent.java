package com.nexi.aigent.agent;

import java.util.Map;

public record AgentEvent(AgentEventType type, Map<String, Object> data) {
}
