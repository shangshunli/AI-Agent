package com.nexi.aigent.tool.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.nexi.aigent.tool.AgentTool;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import org.springframework.stereotype.Component;

@Component
public class CurrentTimeTool implements AgentTool {

    private static final String DEFAULT_ZONE = "Asia/Shanghai";
    private static final DateTimeFormatter FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final ObjectMapper objectMapper;

    public CurrentTimeTool(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    @Override
    public String name() {
        return "get_current_time";
    }

    @Override
    public String description() {
        return "获取当前日期和时间，可指定 IANA 时区，例如 Asia/Shanghai、UTC";
    }

    @Override
    public JsonNode parameters() {
        ObjectNode root = objectMapper.createObjectNode();
        root.put("type", "object");
        ObjectNode timezone = root.putObject("properties").putObject("timezone");
        timezone.put("type", "string");
        timezone.put("description", "IANA 时区名称，缺省为 " + DEFAULT_ZONE);
        root.putArray("required");
        return root;
    }

    @Override
    public String execute(JsonNode arguments) {
        String zone = arguments.path("timezone").asText(DEFAULT_ZONE);
        try {
            return ZonedDateTime.now(ZoneId.of(zone)).format(FORMATTER) + " (" + zone + ")";
        } catch (Exception e) {
            throw new IllegalArgumentException("无效时区: " + zone);
        }
    }
}
