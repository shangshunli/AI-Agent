package com.nexi.aigent.llm;

public record ToolCallDelta(Integer index, String id, String name, String argumentsDelta) {
}
