package com.nexi.aigent.api;

import com.nexi.aigent.llm.LlmRegistry;
import com.nexi.aigent.llm.ModelDescriptor;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/models")
public class ModelController {

    private final LlmRegistry registry;

    public ModelController(LlmRegistry registry) {
        this.registry = registry;
    }

    @GetMapping
    public List<ModelDescriptor> list() {
        return registry.listModels();
    }
}
