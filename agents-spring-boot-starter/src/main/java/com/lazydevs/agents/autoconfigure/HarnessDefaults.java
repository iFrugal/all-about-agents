package com.lazydevs.agents.autoconfigure;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.boot.autoconfigure.AutoConfiguration;

import com.lazydevs.agents.api.kb.CachingEmbedder;
import com.lazydevs.agents.api.kb.KbIndexFactory;
import com.lazydevs.agents.api.store.EmbeddingCacheStore;
import com.lazydevs.agents.eval.security.ApprovalHandler;
import com.lazydevs.agents.providers.ProviderRegistry;
import com.lazydevs.agents.providers.SpringAiEmbedder;
import com.lazydevs.agents.runtime.kb.Chunker;
import com.lazydevs.agents.runtime.kb.Embedder;
import com.lazydevs.agents.runtime.kb.HashingEmbedder;
import com.lazydevs.agents.runtime.kb.InMemoryKbIndex;
import com.lazydevs.agents.runtime.run.InProcessRunExecutor;
import com.lazydevs.agents.runtime.run.RunExecutor;

/**
 * Default implementations of the harness seams. Each is replaced by declaring a bean of the same type: no other
 * class names these implementations.
 */
@AutoConfiguration
public class HarnessDefaults {

    /**
     * The knowledge-base embedder: agents.kb.embedder names a provider embedding model ("azure:text-embedding-3-small",
     * "openai:text-embedding-3-large"), optionally with agents.kb.embedding-dimensions; "hashing" (the default) is the
     * offline hashing embedder, which needs no provider but only matches shared words.
     */
    @Bean
    @ConditionalOnMissingBean
    Embedder embedder(@Value("${agents.kb.embedder:hashing}") String embedder,
                      @Value("${agents.kb.embedding-dimensions:#{null}}") Integer dimensions,
                      ObjectProvider<ProviderRegistry> providers, ObjectProvider<EmbeddingCacheStore> cache) {
        if (embedder == null || embedder.isBlank() || "hashing".equals(embedder)) return new HashingEmbedder(512);
        ProviderRegistry registry = providers.getIfAvailable();
        if (registry == null) throw new IllegalStateException("agents.kb.embedder=" + embedder + " needs the model providers to be set up");
        Embedder model = SpringAiEmbedder.of(registry, embedder.strip(), dimensions);
        // Remember provider vectors, so a restart or re-index does not pay for the same text again.
        EmbeddingCacheStore store = cache.getIfAvailable();
        return store == null ? model : new CachingEmbedder(model, store);
    }

    @Bean
    @ConditionalOnMissingBean
    KbIndexFactory kbIndexFactory(Embedder embedder) {
        return (tenant, name) -> new InMemoryKbIndex(name, new Chunker(1200), embedder);
    }

    /** No approver attached: tools that need approval are refused until an approval inbox is plugged in. */
    @Bean
    @ConditionalOnMissingBean
    ApprovalHandler approvalHandler() {
        return ApprovalHandler.DENY_ALL;
    }

    @Bean
    @ConditionalOnMissingBean
    RunExecutor runExecutor() {
        return new InProcessRunExecutor();
    }
}
