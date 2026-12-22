package dev.agentrel.app.harness;

import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import dev.agentrel.app.harness.kb.KbIndexFactory;
import dev.agentrel.core.security.ApprovalHandler;
import dev.agentrel.harness.kb.Chunker;
import dev.agentrel.harness.kb.Embedder;
import dev.agentrel.harness.kb.HashingEmbedder;
import dev.agentrel.harness.kb.InMemoryKbIndex;
import dev.agentrel.harness.run.InProcessRunExecutor;
import dev.agentrel.harness.run.RunExecutor;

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
