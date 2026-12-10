package com.nexi.aigent.llm;

import java.util.List;
import reactor.core.publisher.Flux;

/**
 * 大模型接入层统一接口。新增供应商只需实现该接口并注册为 Spring Bean。
 */
public interface LlmClient {

    Provider provider();

    /** 可用模型清单；未配置凭证时返回空列表。 */
    List<ModelDescriptor> models();

    String defaultModel();

    ChatResponse chat(ChatRequest request);

    Flux<ChatChunk> stream(ChatRequest request);
}
