package com.lazydevs.agents.store.jdbc;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.lazydevs.agents.api.health.HealthCheck;
import com.lazydevs.agents.api.store.AgentRunStore;
import com.lazydevs.agents.api.store.ApiKeyStore;
import com.lazydevs.agents.api.store.ApprovalStore;
import com.lazydevs.agents.api.store.AuditStore;
import com.lazydevs.agents.api.store.RetentionStore;
import com.lazydevs.agents.api.store.ReviewStore;
import com.lazydevs.agents.api.store.ScheduleStore;
import com.lazydevs.agents.api.store.JobLockStore;
import com.lazydevs.agents.api.store.McpServerStore;
import com.lazydevs.agents.api.store.MonitorStore;
import com.lazydevs.agents.api.store.EvalRunStore;
import com.lazydevs.agents.api.store.JudgeCheckStore;
import com.lazydevs.agents.api.store.ResultNoteStore;
import com.lazydevs.agents.api.store.CaseProposalStore;
import com.lazydevs.agents.api.store.ReviewAssignmentStore;
import com.lazydevs.agents.api.store.EmbeddingCacheStore;
import com.lazydevs.agents.api.store.SecretStore;
import com.lazydevs.agents.api.store.ReleaseStore;
import com.lazydevs.agents.api.store.UsageStore;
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

    @Bean
    @ConditionalOnMissingBean
    ReleaseStore releaseStore(JdbcClient jdbc) {
        return new JdbcReleaseStore(jdbc);
    }

    @Bean
    @ConditionalOnMissingBean
    McpServerStore mcpServerStore(JdbcClient jdbc) {
        return new JdbcMcpServerStore(jdbc);
    }

    @Bean
    @ConditionalOnMissingBean
    JobLockStore jobLockStore(JdbcClient jdbc) {
        return new JdbcJobLockStore(jdbc);
    }

    @Bean
    @ConditionalOnMissingBean
    SecretStore secretStore(JdbcClient jdbc) {
        return new JdbcSecretStore(jdbc);
    }

    @Bean
    @ConditionalOnMissingBean
    MonitorStore monitorStore(JdbcClient jdbc) {
        return new JdbcMonitorStore(jdbc);
    }

    @Bean
    @ConditionalOnMissingBean
    ResultNoteStore resultNoteStore(JdbcClient jdbc) {
        return new JdbcResultNoteStore(jdbc);
    }

    @Bean
    @ConditionalOnMissingBean
    CaseProposalStore caseProposalStore(JdbcClient jdbc) {
        return new JdbcCaseProposalStore(jdbc);
    }

    @Bean
    @ConditionalOnMissingBean
    ReviewAssignmentStore reviewAssignmentStore(JdbcClient jdbc) {
        return new JdbcReviewAssignmentStore(jdbc);
    }

    @Bean
    @ConditionalOnMissingBean
    EmbeddingCacheStore embeddingCacheStore(JdbcClient jdbc) {
        return new JdbcEmbeddingCacheStore(jdbc);
    }

    @Bean
    @ConditionalOnMissingBean
    JudgeCheckStore judgeCheckStore(JdbcClient jdbc) {
        return new JdbcJudgeCheckStore(jdbc);
    }

    @Bean
    @ConditionalOnMissingBean
    EvalRunStore evalRunStore(JdbcClient jdbc) {
        return new JdbcEvalRunStore(jdbc);
    }

    @Bean
    @ConditionalOnMissingBean
    UsageStore usageStore(JdbcClient jdbc) {
        return new JdbcUsageStore(jdbc);
    }

    @Bean
    @ConditionalOnMissingBean
    AuditStore auditStore(JdbcClient jdbc) {
        return new JdbcAuditStore(jdbc);
    }

    @Bean
    @ConditionalOnMissingBean
    ApiKeyStore apiKeyStore(JdbcClient jdbc) {
        return new JdbcApiKeyStore(jdbc);
    }

    @Bean
    @ConditionalOnMissingBean
    ReviewStore reviewStore(JdbcClient jdbc, PlatformTransactionManager txm) {
        return new JdbcReviewStore(jdbc, new TransactionTemplate(txm));
    }

    @Bean
    @ConditionalOnMissingBean
    ScheduleStore scheduleStore(JdbcClient jdbc, PlatformTransactionManager txm) {
        return new JdbcScheduleStore(jdbc, new TransactionTemplate(txm));
    }

    @Bean
    @ConditionalOnMissingBean
    RetentionStore retentionStore(JdbcClient jdbc, PlatformTransactionManager txm) {
        return new JdbcRetentionStore(jdbc, new TransactionTemplate(txm));
    }

    /** By name, not by type: an application's other health checks are reported next to this one and do not replace it. */
    @Bean
    @ConditionalOnMissingBean(name = "databaseHealthCheck")
    HealthCheck databaseHealthCheck(JdbcTemplate jdbc) {
        return new JdbcHealthCheck(jdbc);
    }
}
