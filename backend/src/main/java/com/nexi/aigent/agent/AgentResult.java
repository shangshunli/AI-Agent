package com.nexi.aigent.agent;

import java.util.List;

public record AgentResult(String sessionId, String answer, List<AgentStep> steps, int iterations,
                          boolean reachedLimit) {

    public AgentResult {
        steps = List.copyOf(steps);
    }
}
