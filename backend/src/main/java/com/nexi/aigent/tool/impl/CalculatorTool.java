package com.nexi.aigent.tool.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.nexi.aigent.tool.AgentTool;
import java.math.BigDecimal;
import org.springframework.stereotype.Component;

@Component
public class CalculatorTool implements AgentTool {

    private static final int MAX_LENGTH = 200;

    private final ObjectMapper objectMapper;

    public CalculatorTool(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    @Override
    public String name() {
        return "calculator";
    }

    @Override
    public String description() {
        return "计算四则运算表达式，支持加减乘除与括号，例如 (12+8)*3.5";
    }

    @Override
    public JsonNode parameters() {
        ObjectNode root = objectMapper.createObjectNode();
        root.put("type", "object");
        ObjectNode expression = root.putObject("properties").putObject("expression");
        expression.put("type", "string");
        expression.put("description", "待计算的算术表达式");
        root.putArray("required").add("expression");
        return root;
    }

    @Override
    public String execute(JsonNode arguments) {
        String expression = arguments.path("expression").asText();
        if (expression.isBlank()) {
            throw new IllegalArgumentException("expression 不能为空");
        }
        if (expression.length() > MAX_LENGTH) {
            throw new IllegalArgumentException("表达式过长");
        }
        double value = new Parser(expression).parse();
        return BigDecimal.valueOf(value).stripTrailingZeros().toPlainString();
    }

    private static final class Parser {

        private final String source;
        private int position;

        private Parser(String source) {
            this.source = source;
        }

        private double parse() {
            double value = expression();
            skipWhitespace();
            if (position < source.length()) {
                throw new IllegalArgumentException("无法解析表达式: " + source);
            }
            return value;
        }

        private double expression() {
            double value = term();
            while (true) {
                char operator = peek();
                if (operator != '+' && operator != '-') {
                    return value;
                }
                position++;
                double right = term();
                value = operator == '+' ? value + right : value - right;
            }
        }

        private double term() {
            double value = factor();
            while (true) {
                char operator = peek();
                if (operator != '*' && operator != '/') {
                    return value;
                }
                position++;
                double right = factor();
                if (operator == '/' && right == 0) {
                    throw new IllegalArgumentException("除数不能为 0");
                }
                value = operator == '*' ? value * right : value / right;
            }
        }

        private double factor() {
            char current = peek();
            if (current == '+') {
                position++;
                return factor();
            }
            if (current == '-') {
                position++;
                return -factor();
            }
            if (current == '(') {
                position++;
                double value = expression();
                if (peek() != ')') {
                    throw new IllegalArgumentException("括号不匹配: " + source);
                }
                position++;
                return value;
            }
            return number();
        }

        private double number() {
            skipWhitespace();
            int start = position;
            while (position < source.length()
                    && (Character.isDigit(source.charAt(position)) || source.charAt(position) == '.')) {
                position++;
            }
            if (start == position) {
                throw new IllegalArgumentException("无法解析表达式: " + source);
            }
            return Double.parseDouble(source.substring(start, position));
        }

        private char peek() {
            skipWhitespace();
            return position < source.length() ? source.charAt(position) : '\0';
        }

        private void skipWhitespace() {
            while (position < source.length() && Character.isWhitespace(source.charAt(position))) {
                position++;
            }
        }
    }
}
