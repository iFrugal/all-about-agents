package com.lazydevs.agents.providers;

import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.openai.OpenAiEmbeddingModel;
import org.springframework.ai.openai.OpenAiEmbeddingOptions;
import org.springframework.ai.openai.setup.AzureOpenAiCredentials;

import com.azure.identity.DefaultAzureCredentialBuilder;
import com.lazydevs.agents.runtime.kb.Embedder;
import com.openai.azure.AzureOpenAIServiceVersion;

/**
 * Knowledge-base embeddings from a provider's embedding model through Spring AI: OpenAI, OpenAI-compatible
 * endpoints and Azure OpenAI (the model part of the id is the deployment). Chosen with agents.kb.embedder
 * ("azure:text-embedding-3-small"); the offline hashing embedder stays the default.
 */
public final class SpringAiEmbedder implements Embedder {

    private final String id;
    private final EmbeddingModel model;

    public SpringAiEmbedder(String id, EmbeddingModel model) {
        this.id = id;
        this.model = model;
    }

    /** Builds the embedder for "{provider}:{model}" from the registry's provider settings. */
    public static SpringAiEmbedder of(ProviderRegistry registry, String modelId, Integer dimensions) {
        ProviderConfig p = registry.servable(modelId);
        String model = modelId.substring(modelId.indexOf(':') + 1);
        String key = p.entra() ? null : registry.apiKey(p);
        var b = OpenAiEmbeddingOptions.builder().model(model).timeout(p.timeout()).maxRetries(p.retries());
        if (dimensions != null) b.dimensions(dimensions);
        switch (p.type()) {
            case ProviderConfig.OPENAI, ProviderConfig.COMPATIBLE -> {
                b.apiKey(key);
                if (p.endpoint() != null) b.baseUrl(p.endpoint());
            }
            case ProviderConfig.AZURE -> {
                b.baseUrl(p.endpoint()).microsoftFoundry(true).deploymentName(model);
                if (p.apiVersion() != null) b.microsoftFoundryServiceVersion(AzureOpenAIServiceVersion.fromString(p.apiVersion()));
                if (p.entra()) b.credential(AzureOpenAiCredentials.from(new DefaultAzureCredentialBuilder().build()));
                else b.apiKey(key);
            }
            default -> throw new IllegalArgumentException("provider " + p.name() + " (" + p.type() + ") has no embedding models here; use an OpenAI or Azure OpenAI provider");
        }
        return new SpringAiEmbedder(modelId, OpenAiEmbeddingModel.builder().options(b.build()).build());
    }

    @Override
    public String id() {
        return id;
    }

    @Override
    public float[] embed(String text) {
        return model.embed(text == null || text.isBlank() ? " " : text);
    }
}
