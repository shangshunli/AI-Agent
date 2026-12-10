package com.nexi.aigent.agent;

import com.nexi.aigent.llm.Provider;

public record AgentRequest(Provider provider, String model, String prompt, String sessionId, Integer maxIterations) {
}
