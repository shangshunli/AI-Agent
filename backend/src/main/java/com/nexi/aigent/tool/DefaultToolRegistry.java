package com.nexi.aigent.tool;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nexi.aigent.llm.ToolSpec;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

@Component
public class DefaultToolRegistry implements ToolRegistry {

    private final ObjectMapper objectMapper;
    private final Map<String, AgentTool> tools;

    public DefaultToolRegistry(ObjectMapper objectMapper, List<AgentTool> toolList) {
        this.objectMapper = objectMapper;
        this.tools = toolList.stream().collect(Collectors.toMap(AgentTool::name, Function.identity(),
                (first, second) -> first, LinkedHashMap::new));
    }

    @Override
    public List<ToolSpec> specs() {
        return tools.values().stream()
                .map(tool -> new ToolSpec(tool.name(), tool.description(), tool.parameters()))
                .toList();
    }

    @Override
    public ToolResult execute(String name, String argumentsJson) {
        AgentTool tool = tools.get(name);
        if (tool == null) {
            return new ToolResult(false, "未注册的工具: " + name);
        }
        try {
            JsonNode arguments = StringUtils.hasText(argumentsJson)
                    ? objectMapper.readTree(argumentsJson)
                    : objectMapper.createObjectNode();
            return new ToolResult(true, tool.execute(arguments));
        } catch (Exception e) {
            return new ToolResult(false, "工具执行失败: " + e.getMessage());
        }
    }
}
