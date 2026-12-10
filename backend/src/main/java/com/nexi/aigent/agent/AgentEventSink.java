package com.nexi.aigent.agent;

@FunctionalInterface
public interface AgentEventSink {

    void emit(AgentEvent event);
}
