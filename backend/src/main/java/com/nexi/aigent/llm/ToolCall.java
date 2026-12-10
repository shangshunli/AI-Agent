package com.nexi.aigent.llm;

import java.util.List;

public record ToolCall(String id, String name, String arguments) {
}
