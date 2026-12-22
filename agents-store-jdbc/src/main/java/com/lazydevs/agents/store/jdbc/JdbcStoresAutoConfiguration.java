package com.lazydevs.agents.store.jdbc;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.simple.JdbcClient;

import com.lazydevs.agents.api.store.AgentRunStore;
import com.lazydevs.agents.api.store.ApprovalStore;
import com.lazydevs.agents.api.store.AgentStore;
import com.lazydevs.agents.api.store.KnowledgeBaseStore;
import com.lazydevs.agents.api.store.ResultStore;
import com.lazydevs.agents.api.store.TraceStore;
import com.lazydevs.agents.eval.judge.JudgeCache;

/**
 * JDBC stores for every store interface. Each backs off when the application declares its own bean of that
 * interface, so a store can be moved to another database one interface at a time.
 */
@AutoConfiguration
@ConditionalOnClass(JdbcClient.class)
public class JdbcStoresAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    ResultStore resultStore(JdbcClient jdbc) {
        return new JdbcResultStore(jdbc);
    }

    @Bean
    @ConditionalOnMissingBean
    TraceStore traceStore(JdbcClient jdbc, @Value("${agents.privacy.redact-pii:true}") boolean redactPii) {
        return new JdbcTraceStore(jdbc, redactPii);
    }

    @Bean
    @ConditionalOnMissingBean
    JudgeCache judgeCache(JdbcClient jdbc) {
        return new JdbcJudgeCache(jdbc);
    }

    @Bean
    @ConditionalOnMissingBean
    AgentStore agentStore(JdbcClient jdbc) {
        return new JdbcAgentStore(jdbc);
    }

    @Bean
    @ConditionalOnMissingBean
    AgentRunStore agentRunStore(JdbcClient jdbc) {
        return new JdbcAgentRunStore(jdbc);
    }

    @Bean
    @ConditionalOnMissingBean
    KnowledgeBaseStore knowledgeBaseStore(JdbcClient jdbc) {
        return new JdbcKnowledgeBaseStore(jdbc);
    }

    @Bean
    @ConditionalOnMissingBean
    ApprovalStore approvalStore(JdbcClient jdbc) {
        return new JdbcApprovalStore(jdbc);
    }
}
