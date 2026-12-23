import { queryOptions } from '@tanstack/react-query';
import { api, ok } from './client';

export type TracesFrom = 'use' | 'evals' | 'all';

const get = {
  agents: () => ok(api.GET('/api/v1/agents')),
  knowledgeBases: () => ok(api.GET('/api/v1/knowledge-bases')),
  platformTools: () => ok(api.GET('/api/v1/platform-tools')),
  agentHooks: () => ok(api.GET('/api/v1/agent-hooks')),
  providers: () => ok(api.GET('/api/v1/providers')),
  configs: () => ok(api.GET('/api/v1/configs')),
  baselines: () => ok(api.GET('/api/v1/baselines')),
  schedules: () => ok(api.GET('/api/v1/schedules')),
  alerts: () => ok(api.GET('/api/v1/alerts', { params: { query: { limit: 100 } } })),
  calibrations: () => ok(api.GET('/api/v1/calibrations')),
  keys: () => ok(api.GET('/api/v1/keys')),
  mcpServers: () => ok(api.GET('/api/v1/mcp-servers')),
  secrets: () => ok(api.GET('/api/v1/secrets')),
  audit: () => ok(api.GET('/api/v1/audit', { params: { query: { limit: 200 } } })),
  retention: () => ok(api.GET('/api/v1/retention')),
  usage: () => ok(api.GET('/api/v1/usage', { params: { query: { days: 30 } } })),
  experiments: () => ok(api.GET('/api/v1/experiments', { params: { query: { limit: 300 } } })),
};

export const q = {
  agents: queryOptions({ queryKey: ['agents'], queryFn: get.agents }),
  knowledgeBases: queryOptions({ queryKey: ['knowledgeBases'], queryFn: get.knowledgeBases }),
  platformTools: queryOptions({ queryKey: ['platformTools'], queryFn: get.platformTools }),
  agentHooks: queryOptions({ queryKey: ['agentHooks'], queryFn: get.agentHooks }),
  providers: queryOptions({ queryKey: ['providers'], queryFn: get.providers }),
  configs: queryOptions({ queryKey: ['configs'], queryFn: get.configs }),
  baselines: queryOptions({ queryKey: ['baselines'], queryFn: get.baselines }),
  schedules: queryOptions({ queryKey: ['schedules'], queryFn: get.schedules }),
  alerts: queryOptions({ queryKey: ['alerts'], queryFn: get.alerts }),
  calibrations: queryOptions({ queryKey: ['calibrations'], queryFn: get.calibrations }),
  keys: queryOptions({ queryKey: ['keys'], queryFn: get.keys }),
  mcpServers: queryOptions({ queryKey: ['mcpServers'], queryFn: get.mcpServers }),
  secrets: queryOptions({ queryKey: ['secrets'], queryFn: get.secrets }),
  audit: queryOptions({ queryKey: ['audit'], queryFn: get.audit }),
  retention: queryOptions({ queryKey: ['retention'], queryFn: get.retention }),
  usage: queryOptions({ queryKey: ['usage'], queryFn: get.usage }),
  experiments: queryOptions({ queryKey: ['experiments'], queryFn: get.experiments }),
  agent: (name: string) =>
    queryOptions({
      queryKey: ['agents', name],
      queryFn: () => ok(api.GET('/api/v1/agents/{name}', { params: { path: { name } } })),
    }),
  releases: (name: string) =>
    queryOptions({
      queryKey: ['releases', name],
      queryFn: () => ok(api.GET('/api/v1/agents/{name}/releases', { params: { path: { name } } })),
    }),
  judgeChecks: queryOptions({
    queryKey: ['judge-checks'],
    queryFn: () => ok(api.GET('/api/v1/judge-checks')),
  }),
  monitor: (name: string) =>
    queryOptions({
      queryKey: ['monitor', name],
      queryFn: () => ok(api.GET('/api/v1/agents/{name}/monitor', { params: { path: { name } } })),
    }),
  experiment: (id: string) =>
    queryOptions({
      queryKey: ['experiments', id],
      queryFn: () => ok(api.GET('/api/v1/experiments/{id}', { params: { path: { id } } })),
      staleTime: Infinity,
    }),
  suiteSource: (path: string) =>
    queryOptions({
      queryKey: ['suites', path],
      queryFn: () => ok(api.GET('/api/v1/suites/source', { params: { query: { path } } })),
    }),
  suggestions: queryOptions({
    queryKey: ['dataset-suggestions'],
    queryFn: () => ok(api.GET('/api/v1/dataset-suggestions')),
  }),
  clusters: (id: string) =>
    queryOptions({
      queryKey: ['experiments', id, 'clusters'],
      queryFn: () => ok(api.GET('/api/v1/experiments/{id}/clusters', { params: { path: { id } } })),
      staleTime: Infinity,
    }),
  notes: (id: string) =>
    queryOptions({
      queryKey: ['experiments', id, 'notes'],
      queryFn: () => ok(api.GET('/api/v1/experiments/{id}/notes', { params: { path: { id } } })),
    }),
  results: (id: string) =>
    queryOptions({
      queryKey: ['experiments', id, 'results'],
      queryFn: () => ok(api.GET('/api/v1/experiments/{id}/results', { params: { path: { id } } })),
      staleTime: Infinity,
    }),
  compare: (baseline: string, current: string) =>
    queryOptions({
      queryKey: ['compare', baseline, current],
      queryFn: () => ok(api.GET('/api/v1/compare', { params: { query: { baseline, current } } })),
      enabled: Boolean(baseline && current),
      staleTime: Infinity,
    }),
  evalRuns: queryOptions({
    queryKey: ['evalRuns'],
    queryFn: () => ok(api.GET('/api/v1/runs', { params: { query: { limit: 50 } } })),
  }),
  evalRun: (jobId: string) =>
    queryOptions({
      queryKey: ['evalRun', jobId],
      queryFn: () => ok(api.GET('/api/v1/runs/{jobId}', { params: { path: { jobId } } })),
      refetchInterval: (query) => (query.state.data?.status === 'running' && !query.state.error ? 1500 : false),
    }),
  myReviews: queryOptions({
    queryKey: ['reviews', 'mine'],
    queryFn: () => ok(api.GET('/api/v1/reviews/mine', { params: { query: { limit: 200 } } })),
  }),
  reviewerAgreement: queryOptions({
    queryKey: ['reviews', 'agreement'],
    queryFn: () => ok(api.GET('/api/v1/reviews/agreement')),
  }),
  reviews: (status: string) =>
    queryOptions({
      queryKey: ['reviews', status],
      queryFn: () => ok(api.GET('/api/v1/reviews', { params: { query: { status, limit: 200 } } })),
    }),
  review: (id: string) =>
    queryOptions({
      queryKey: ['reviews', 'item', id],
      queryFn: () => ok(api.GET('/api/v1/reviews/{id}', { params: { path: { id } } })),
    }),
  /** Traces of real use, of the agent calls that evals make, or of both. */
  traces: (source: string, from: TracesFrom = 'use') =>
    queryOptions({
      queryKey: ['traces', from, source],
      queryFn: () =>
        ok(
          api.GET('/api/v1/traces', {
            params: {
              query: {
                limit: 100,
                ...(source ? { source } : {}),
                ...(from === 'all' ? {} : { inEval: from === 'evals' }),
              },
            },
          }),
        ),
    }),
  trace: (id: string) =>
    queryOptions({
      queryKey: ['traces', 'item', id],
      queryFn: () => ok(api.GET('/api/v1/traces/{id}', { params: { path: { id } } })),
      staleTime: Infinity,
    }),
  agentRuns: (agent: string) =>
    queryOptions({
      queryKey: ['agentRuns', agent],
      queryFn: () => ok(api.GET('/api/v1/agent-runs', { params: { query: { agent, limit: 100 } } })),
      refetchInterval: (query) =>
        query.state.data?.some((r) => r.status === 'running' || r.status === 'waiting_approval') ? 2000 : false,
    }),
  agentRun: (id: string) =>
    queryOptions({
      queryKey: ['agentRuns', 'item', id],
      queryFn: () => ok(api.GET('/api/v1/agent-runs/{id}', { params: { path: { id } } })),
      refetchInterval: (query) =>
        ['running', 'waiting_approval'].includes(query.state.data?.status ?? '') && !query.state.error ? 2000 : false,
    }),
  /** Pending requests are polled so the inbox and its count stay current. */
  approvals: (status: string) =>
    queryOptions({
      queryKey: ['approvals', status],
      queryFn: () => ok(api.GET('/api/v1/approvals', { params: { query: { status, limit: 200 } } })),
      refetchInterval: status === 'pending' ? 5000 : false,
    }),
};
