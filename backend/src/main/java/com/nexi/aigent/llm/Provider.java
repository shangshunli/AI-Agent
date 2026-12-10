package com.nexi.aigent.llm;

public enum Provider {

    QWEN("通义千问"),
    TOKEN_PLAN("千问 Token Plan");

    private final String displayName;

    Provider(String displayName) {
        this.displayName = displayName;
    }

    public String getDisplayName() {
        return displayName;
    }
}
