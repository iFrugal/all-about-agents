package com.lazydevs.agents.server.api;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springdoc.core.utils.SpringDocUtils;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import io.swagger.v3.core.jackson.ModelResolver;
import io.swagger.v3.core.jackson.TypeNameResolver;
import io.swagger.v3.core.util.ObjectMapperFactory;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.media.Content;
import io.swagger.v3.oas.models.media.MediaType;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.responses.ApiResponse;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import io.swagger.v3.oas.models.servers.Server;
import tools.jackson.databind.JsonNode;

/**
 * The public contract of /api/v1, served at /api/v1/openapi.json and committed as docs/openapi/v1.json. Our own UI
 * is generated against that file and uses nothing else, so any client a customer builds has the same reach.
 *
 * <p>Jackson always writes every property of a response, so response properties are marked required, and the ones
 * that can be null are listed in {@link #NULLABLE}. OpenApiContractTest checks real responses against the result.
 */
@Configuration
@ConditionalOnWebApplication
public class OpenApiConfig {

    /** Schemas that clients send. Only the properties named here are required; the rest have defaults. */
    static final Map<String, List<String>> SENT = Map.ofEntries(
            Map.entry("EvalRunRequest", List.of("config")),
            Map.entry("BaselineRequest", List.of("experimentId")),
            Map.entry("PromoteRequest", List.of("dataset")),
            Map.entry("EnqueueRequest", List.of("experimentId", "config")),
            Map.entry("LabelRequest", List.of("pass")),
            Map.entry("CalibrateRequest", List.of("config", "scorer")),
            Map.entry("ScheduleRequest", List.of("configPath", "baseline", "cron")),
            Map.entry("KeyRequest", List.of("name")),
            Map.entry("KbRequest", List.of("folder")),
            Map.entry("KbSearchRequest", List.of("query")),
            Map.entry("AgentRunRequest", List.of("task")),
            Map.entry("InvokeRequest", List.of("prompt")),
            Map.entry("AgentDefinition", List.of("kind")),
            Map.entry("ApiAgentSpec", List.of("name", "version", "route")),
            Map.entry("AgentSpec", List.of("name", "version", "route")),
            Map.entry("RouteSpec", List.of()),
            Map.entry("RouteRule", List.of("use")),
            Map.entry("Retrieval", List.of("knowledgeBase")),
            Map.entry("HttpToolDef", List.of("name", "url", "allowedHosts")),
            Map.entry("ApprovalDecision", List.of()),
            Map.entry("PublishRequest", List.of("version", "config")),
            Map.entry("ReleaseChange", List.of("version")),
            Map.entry("InvokeTurn", List.of("role", "content")),
            Map.entry("McpRegistration", List.of("url")),
            Map.entry("McpApproval", List.of("tools")),
            Map.entry("SecretValue", List.of("value")),
            Map.entry("MonitorRequest", List.of("rate", "scorers")),
            Map.entry("ScorerSpec", List.of("type")),
            Map.entry("JudgeSpec", List.of("provider", "model")),
            Map.entry("NoteRequest", List.of("caseId")),
            Map.entry("JudgeCheckRequest", List.of("config", "scorer", "cron")),
            Map.entry("SuggestRequest", List.of("dataset", "generator")),
            Map.entry("SuiteSave", List.of("path", "yaml")),
            Map.entry("AssignRequest", List.of("reviewers")));

    /** Response properties that can be null, as Schema.property. Optional properties of sent schemas are nullable too. */
    static final Set<String> NULLABLE = Set.of(
            "ExperimentRow.startedAt", "ExperimentRow.agentVersion", "ExperimentDetail.startedAt", "ExperimentDetail.finishedAt",
            "VersionStamp.platformVersion", "VersionStamp.datasetHash", "VersionStamp.configHash", "VersionStamp.agentVersion",
            "VersionStamp.judgeModel", "VersionStamp.judgePromptVersion",
            "CaseResult.gateFailed", "ScoreResult.reason", "ScorerErrors.example",
            "Trace.targetVersion", "Trace.error", "Trace.output", "Trace.endState", "Trace.start", "Trace.end",
            "ToolCall.arguments", "ToolCall.result", "ToolCall.decision", "ToolCall.error",
            "Span.parentId", "Span.name", "Span.input", "Span.output", "Span.start", "Span.end", "Span.tokens", "Span.cost", "Span.error",
            "ModelInfo.requested", "ModelInfo.reported", "ModelInfo.fingerprint",
            "SecurityEvent.detail", "SecurityEvent.toolName",
            "CaseDelta.baselineRate", "CaseDelta.currentRate", "CaseDelta.baselineReason", "CaseDelta.currentReason",
            "RunJob.experimentId", "RunJob.passRate", "RunJob.scorerErrors", "RunJob.error",
            "TraceRow.externalId", "ReviewItem.judgeValue", "ReviewItem.reasoning",
            "ReviewDetail.judge", "ReviewDetail.input", "ReviewDetail.output", "ReviewDetail.endState", "ReviewLabel.comment",
            "Schedule.webhookUrl", "Schedule.lastRunAt", "Schedule.lastOutcome", "Schedule.lastError", "Schedule.nextRunAt", "CanaryOutcome.alertId",
            "AlertRow.scheduleName", "AlertRow.experimentId", "AlertRow.baselineId", "AlertRow.label", "AlertRow.headline",
            "AlertRow.delivery", "AlertRow.deliveryDetail",
            "ApiKeyRow.revokedAt", "ApiKeyRow.lastUsedAt", "AuditEntry.target", "AuditEntry.detailJson",
            "AgentRow.createdBy", "KbRow.folder", "RunState.answer", "RunState.traceId", "RunState.finishedAt",
            "InvokeResult.output", "InvokeResult.model", "InvokeResult.failure", "ProviderStatus.endpoint", "ProviderStatus.problem", "ConfigRow.agent",
            "ApprovalView.runId", "ApprovalView.agent", "ApprovalView.arguments", "ApprovalView.reason", "ApprovalView.requestedBy",
            "ApprovalView.decidedBy", "ApprovalView.decidedAt", "ApprovalView.note",
            "Releases.liveVersion", "ReleaseView.experimentId", "ReleaseView.note", "ReleaseView.createdAt",
            "PublishResult.release", "McpToolView.reason", "McpServerView.updatedAt", "SecretRow.updatedAt",
            "MonitorReport.monitor", "MonitorView.judge", "MonitorView.passThreshold", "MonitorView.updatedAt",
            "OnlineScoreView.version", "OnlineScoreView.gateFailed", "OnlineScoreView.score", "OnlineScoreView.error",
            "OnlineSummary.passRate", "OnlineSummary.meanScore",
            "NoteView.outcome", "NoteView.comment", "NoteView.createdAt", "ResultNotes.passRateWithOverrides",
            "JudgeCheckView.lastRunAt", "JudgeCheckView.lastKappa", "JudgeCheckView.lastError", "JudgeCheckView.nextRunAt",
            "JudgeCheckRun.previousKappa", "JudgeCheckRun.headline", "JudgeCheckRun.alertId", "FailureCluster.reason",
            "SuggestionView.source", "SuggestionView.guidance", "SuggestionView.createdAt", "SuggestionView.decidedBy",
            "SuggestionView.decidedAt", "SuggestionView.note", "ReviewReport.agreement", "ReviewReport.fleissKappa");

    /** What a nested type's name is prefixed with. Without this, records such as Row or Result would collide. */
    private static final Map<String, String> PREFIX = Map.ofEntries(
            Map.entry("ReviewService", "Review"), Map.entry("KbIndex", "Kb"), Map.entry("TraceStore", "Trace"),
            Map.entry("Metering", "Usage"), Map.entry("Retention", "Retention"), Map.entry("Attribution", "Attribution"),
            Map.entry("ApiKeyService", "ApiKey"), Map.entry("ProviderRegistry", "Provider"), Map.entry("PlatformAudit", "Audit"),
            Map.entry("ApiAgent", "Invoke"), Map.entry("RouteSpec", "Route"), Map.entry("McpServers", "Mcp"), Map.entry("OnlineEvals", "Online"),
            Map.entry("FailureClusters", "Failure"),
            Map.entry("SuiteFiles", "Suite"),
            Map.entry("ReviewAssignments", "Review"));

    private static final String ANY = "Any JSON value";

    static {
        SpringDocUtils.getConfig().replaceWithSchema(JsonNode.class, new Schema<>().description(ANY));
    }

    @Bean
    ModelResolver modelResolver() {
        return new ModelResolver(ObjectMapperFactory.buildStrictGenericObjectMapper(), new TypeNameResolver() {
            @Override
            protected String getNameOfClass(Class<?> cls) {
                String name = cls.getSimpleName();
                if (cls.getEnclosingClass() == null) return name;
                String prefix = PREFIX.getOrDefault(cls.getEnclosingClass().getSimpleName(), "");
                // KeyRow in ApiKeyService is ApiKeyRow, not ApiKeyKeyRow.
                return prefix.equals("ApiKey") && name.startsWith("Key") ? "Api" + name : prefix + name;
            }
        });
    }

    @Bean
    OpenAPI openApi() {
        return new OpenAPI()
                .info(new Info().title("all-about-agents API").version("v1")
                        .description("Evals, drift detection and release gates for AI agents, plus an agent harness. "
                                + "Send an API key as a bearer token. Each operation needs a role: viewer, reviewer, editor or admin."))
                .servers(List.of(new Server().url("/")))
                .components(new Components().addSecuritySchemes("apiKey",
                        new SecurityScheme().type(SecurityScheme.Type.HTTP).scheme("bearer").description("API key (aag_...)")))
                .addSecurityItem(new SecurityRequirement().addList("apiKey"));
    }

    @Bean
    OpenApiCustomizer contract() {
        return api -> {
            var message = new Schema<>().types(Set.of("string"));
            var error = new Schema<>().types(Set.of("object")).description("What went wrong");
            error.addProperty("error", message);
            error.setRequired(List.of("error"));
            api.getComponents().getSchemas().forEach(OpenApiConfig::nullability);
            api.getComponents().getSchemas().values().forEach(OpenApiConfig::freeForm);
            api.getComponents().addSchemas("Error", error);
            var ref = new Content().addMediaType("application/json", new MediaType().schema(new Schema<>().$ref("#/components/schemas/Error")));
            api.getPaths().values().forEach(path -> path.readOperations().forEach(op -> {
                if (op.getRequestBody() != null) op.getRequestBody().getContent().values().forEach(m -> freeForm(m.getSchema()));
                op.getResponses().values().stream().filter(r -> r.getContent() != null)
                        .forEach(r -> r.getContent().values().forEach(m -> freeForm(m.getSchema())));
                op.setTags(null);
                op.getResponses().addApiResponse("default", new ApiResponse().description("Error").content(ref));
            }));
        };
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static void nullability(String name, Schema schema) {
        Map<String, Schema> props = schema.getProperties();
        if (props == null) return;
        List<String> sent = SENT.get(name);
        schema.setRequired(new ArrayList<>(sent == null ? props.keySet() : sent));
        for (var e : Map.copyOf(props).entrySet()) {
            boolean nullable = sent == null ? NULLABLE.contains(name + "." + e.getKey()) : !sent.contains(e.getKey());
            Schema p = e.getValue();
            if (!nullable) continue;
            if (p.get$ref() != null) {
                Schema none = new Schema<>();
                none.setTypes(Set.of("null"));
                props.put(e.getKey(), new Schema<>().anyOf(List.of(new Schema<>().$ref(p.get$ref()), none)));
            } else if (p.getTypes() != null) {
                Set<String> types = new LinkedHashSet<>(p.getTypes());
                types.add("null");
                p.setTypes(types);
                if (p.getEnum() != null) {
                    List<Object> values = new ArrayList<>(p.getEnum());
                    values.add(null);
                    p.setEnum(values);
                }
            }
        }
    }

    /** swagger-core types arbitrary JSON as an object. It can be any value, so such schemas must carry no type. */
    @SuppressWarnings({"rawtypes", "unchecked"})
    private static void freeForm(Schema s) {
        if (s == null) return;
        if (ANY.equals(s.getDescription())) {
            s.setType(null);
            s.setTypes(null);
            return;
        }
        if (s.getProperties() != null) ((Map<String, Schema>) s.getProperties()).values().forEach(OpenApiConfig::freeForm);
        freeForm(s.getItems());
        if (s.getAdditionalProperties() instanceof Schema values) {
            boolean untyped = values.get$ref() == null && values.getProperties() == null && values.getAdditionalProperties() == null
                    && values.getTypes() != null && values.getTypes().equals(Set.of("object"));
            if (untyped) s.setAdditionalProperties(new Schema<>().description(ANY));
            else freeForm(values);
        }
    }
}
