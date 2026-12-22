package com.lazydevs.agents.server.harness;

import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import com.lazydevs.agents.server.harness.kb.KbIndexFactory;
import com.lazydevs.agents.eval.security.ApprovalHandler;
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
@Configuration(proxyBeanMethods = false)
public class HarnessDefaults {

    /** Offline hashing embedder; replace with a provider embedding model for real semantic search. */
    @Bean
    @ConditionalOnMissingBean
    Embedder embedder() {
        return new HashingEmbedder(512);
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
