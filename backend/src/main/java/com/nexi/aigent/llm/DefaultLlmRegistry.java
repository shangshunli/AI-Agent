package com.nexi.aigent.llm;

import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

@Component
public class DefaultLlmRegistry implements LlmRegistry {

    private final Map<Provider, LlmClient> clients = new EnumMap<>(Provider.class);

    public DefaultLlmRegistry(List<LlmClient> clientList) {
        for (LlmClient client : clientList) {
            clients.put(client.provider(), client);
        }
    }

    @Override
    public List<ModelDescriptor> listModels() {
        return clients.values().stream()
                .flatMap(client -> client.models().stream()
                        .sorted(Comparator.comparing(descriptor -> !descriptor.model().equals(client.defaultModel()))))
                .toList();
    }

    @Override
    public LlmClient client(Provider provider) {
        LlmClient client = clients.get(provider);
        if (client == null) {
            throw new LlmException("未接入的模型供应商: " + provider);
        }
        return client;
    }

    @Override
    public ModelDescriptor resolve(Provider provider, String model) {
        LlmClient client = client(provider);
        String target = StringUtils.hasText(model) ? model : client.defaultModel();
        return client.models().stream()
                .filter(descriptor -> descriptor.model().equals(target))
                .findFirst()
                .orElseThrow(() -> new LlmException("供应商 " + provider + " 不支持模型: " + target));
    }
}
