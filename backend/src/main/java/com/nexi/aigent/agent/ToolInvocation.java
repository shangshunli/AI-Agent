package com.nexi.aigent.agent;

import java.util.List;

public record ToolInvocation(String id, String name, String arguments, String output, boolean success,
                             long durationMs) {
}
