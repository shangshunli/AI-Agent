package com.nexi.aigent.api.dto;

import com.nexi.aigent.llm.Provider;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record AgentChatRequest(
        @NotNull Provider provider,
        String model,
        @NotBlank @Size(max = 8000) String prompt,
        String sessionId,
        @Min(1) @Max(10) Integer maxIterations) {
}
