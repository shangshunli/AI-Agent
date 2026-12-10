package com.nexi.aigent.tool.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

class CalculatorToolTest {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final CalculatorTool tool = new CalculatorTool(objectMapper);

    @Test
    void evaluatesExpressionWithPrecedenceAndParentheses() {
        assertEquals("70", tool.execute(arguments("(12+8)*3.5")));
        assertEquals("7", tool.execute(arguments("1 + 2 * 3")));
        assertEquals("-1", tool.execute(arguments("-3+2")));
    }

    @Test
    void rejectsInvalidInput() {
        assertThrows(IllegalArgumentException.class, () -> tool.execute(arguments("1/0")));
        assertThrows(IllegalArgumentException.class, () -> tool.execute(arguments("1+")));
        assertThrows(IllegalArgumentException.class, () -> tool.execute(arguments("(1+2")));
        assertThrows(IllegalArgumentException.class, () -> tool.execute(arguments("System.exit(1)")));
    }

    private ObjectNode arguments(String expression) {
        ObjectNode node = objectMapper.createObjectNode();
        node.put("expression", expression);
        return node;
    }
}
