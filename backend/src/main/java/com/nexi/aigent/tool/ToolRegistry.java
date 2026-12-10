package com.nexi.aigent.tool;

import com.nexi.aigent.llm.ToolSpec;
import java.util.List;

public interface ToolRegistry {

    List<ToolSpec> specs();

    ToolResult execute(String name, String argumentsJson);
}
