package com.nexi.aigent.store;

import java.time.Instant;

public record SessionSummary(String sessionId, String title, int messageCount, Instant updatedAt) {
}
