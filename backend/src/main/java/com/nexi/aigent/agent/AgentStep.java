package com.nexi.aigent.agent;

import java.util.List;

public record AgentStep(int iteration, String thought, List<ToolInvocation> toolCalls) {

    public AgentStep {
        toolCalls = List.copyOf(toolCalls);
    }
}
