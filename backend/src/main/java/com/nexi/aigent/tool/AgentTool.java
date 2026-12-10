package com.nexi.aigent.tool;

import com.fasterxml.jackson.databind.JsonNode;

public interface AgentTool {

    String name();

    String description();

    /** JSON Schema，描述工具入参。 */
    JsonNode parameters();

    String execute(JsonNode arguments);
}
