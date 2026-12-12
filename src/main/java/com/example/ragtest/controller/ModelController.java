package com.example.ragtest.controller;

import java.util.List;
import java.util.Map;

import org.springframework.ai.ollama.api.OllamaApi;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 화면의 모델 선택 목록. Colab Ollama 에 받아 둔 모델 중 임베딩 모델을 뺀 것 */
@RestController
@RequestMapping("/api/models")
public class ModelController {

    private final OllamaApi ollamaApi;
    private final String defaultModel;
    private final String embeddingModel;

    public ModelController(OllamaApi ollamaApi,
                           @Value("${spring.ai.ollama.chat.options.model}") String defaultModel,
                           @Value("${spring.ai.ollama.embedding.options.model}") String embeddingModel) {
        this.ollamaApi = ollamaApi;
        this.defaultModel = defaultModel;
        this.embeddingModel = embeddingModel;
    }

    @GetMapping
    public Map<String, Object> list() {
        List<ModelInfo> models;
        String error = null;
        try {
            models = ollamaApi.listModels().models().stream()
                    .filter(m -> !isEmbedding(m))
                    .map(ModelInfo::from)
                    .toList();
        } catch (RuntimeException e) {
            // Colab 이 꺼져 있어도 화면은 열리도록 기본 모델만 돌려준다
            models = List.of(new ModelInfo(defaultModel, null, null, null));
            error = "Ollama 에 연결할 수 없습니다: " + e.getMessage();
        }
        return error == null
                ? Map.of("default", defaultModel, "models", models)
                : Map.of("default", defaultModel, "models", models, "error", error);
    }

    private boolean isEmbedding(OllamaApi.Model m) {
        String name = m.name() == null ? "" : m.name();
        String base = embeddingModel.contains(":") ? embeddingModel : embeddingModel + ":latest";
        String family = m.details() == null || m.details().family() == null ? "" : m.details().family();
        return name.equals(embeddingModel) || name.equals(base) || family.contains("bert");
    }

    public record ModelInfo(String name, Long size, String parameterSize, String family) {

        static ModelInfo from(OllamaApi.Model m) {
            OllamaApi.Model.Details d = m.details();
            return new ModelInfo(m.name(), m.size(), d == null ? null : d.parameterSize(), d == null ? null : d.family());
        }
    }
}
