package com.nexi.aigent.llm;

public record ModelDescriptor(Provider provider, String providerDisplayName, String model, String displayName,
                              boolean supportsTools, boolean supportsStream) {
}
