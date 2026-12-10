package com.nexi.aigent.llm;

import java.util.List;

public interface LlmRegistry {

    List<ModelDescriptor> listModels();

    LlmClient client(Provider provider);

    /** 校验并返回最终使用的模型；model 为空时取供应商默认模型。 */
    ModelDescriptor resolve(Provider provider, String model);
}
