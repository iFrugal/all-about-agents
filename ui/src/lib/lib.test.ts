import { afterEach, describe, expect, it, vi } from 'vitest';
import { message } from '../api/client';
import type { AgentDefinition, HttpToolDef, ProviderStatus } from '../api/types';
import {
  unpriced,
  KB_TOOL,
  platformToolNames,
  newAgent,
  nextVersion,
  patchRetrieval,
  patchShared,
  problems,
  retrievalOf,
  shared,
  switchKind,
  toolProblems,
  withPlatformTools,
  withSubagents,
  subagentNames,
  withTools,
} from './agent';
import { clearDrafts, listDrafts, readDraft, writeDraft } from './drafts';
import { duration, headline, cost, money, pct } from './format';
import { operations, serverUrl, snake } from './openapi';
import { inferSchema, parseLoose, unparsed } from './schema';

const tool = (over: Partial<HttpToolDef> = {}): HttpToolDef => ({
  name: 'policy_lookup',
  url: 'https://api.example.com/policies/{{id}}',
  allowedHosts: ['api.example.com'],
  ...over,
});

describe('agent definitions', () => {
  const route = { fallback: ['azure:gpt-5-mini'], rules: [] };
  const kb = { knowledgeBase: 'policy', topK: 3 };

  it('counts up from the version it is given', () => {
    expect(nextVersion('1')).toBe('2');
    expect(nextVersion('2.9')).toBe('2.10');
    expect(nextVersion('beta')).toBe('beta-2');
  });

  it('carries the shared settings and the knowledge base across a mode change', () => {
    const api = patchRetrieval(patchShared(newAgent('api', 'claims'), { instructions: 'Extract.', route }), kb);
    const agentic = switchKind(api, 'agentic');
    expect(agentic.api).toBeUndefined();
    expect(shared(agentic)).toMatchObject({ name: 'claims', instructions: 'Extract.', route });
    expect(retrievalOf(agentic)).toEqual(kb);
    expect(agentic.agent?.tools).toEqual([KB_TOOL]);
    expect(retrievalOf(switchKind(agentic, 'api'))).toEqual(kb);
  });

  it('lets an agent call exactly the tools it defines', () => {
    const def = withTools(patchRetrieval(newAgent('agentic', 'claims'), kb), [tool()]);
    expect(def.agent?.tools).toEqual(['policy_lookup', KB_TOOL]);
    expect(patchRetrieval(def, undefined).agent?.tools).toEqual(['policy_lookup']);
  });

  it('keeps the platform tools an agent chose when its own tools or knowledge base change', () => {
    const def = withPlatformTools(withTools(newAgent('agentic', 'claims'), [tool()]), ['search_orders']);
    expect(def.agent?.tools).toEqual(['policy_lookup', 'search_orders']);
    const changed = patchRetrieval(withTools(def, []), { knowledgeBase: 'policies' });
    expect(changed.agent?.tools).toEqual(['search_orders', KB_TOOL]);
    expect(platformToolNames(changed)).toEqual(['search_orders']);
    expect(withPlatformTools(changed, []).agent?.tools).toEqual([KB_TOOL]);
  });

  it('keeps subagents apart from platform tools', () => {
    const def = withSubagents(withPlatformTools(newAgent('agentic', 'lead'), ['search_orders']), ['researcher']);
    expect(def.agent?.tools).toEqual(['search_orders', 'subagent_researcher']);
    expect(platformToolNames(def)).toEqual(['search_orders']);
    expect(subagentNames(def)).toEqual(['researcher']);
    expect(withPlatformTools(def, []).agent?.tools).toEqual(['subagent_researcher']);
    expect(withTools(def, [tool()]).agent?.tools).toEqual(['policy_lookup', 'search_orders', 'subagent_researcher']);
    expect(withSubagents(def, []).agent?.tools).toEqual(['search_orders']);
  });

  it('says what is missing and where to fix it', () => {
    const fresh = newAgent('agentic', 'claims');
    expect(problems(fresh)).toEqual([{ section: 'routing', message: 'Choose at least one model.' }]);
    const bad: AgentDefinition = withTools(patchShared(fresh, { route }), [tool({ url: 'http://api.example.com' })]);
    expect(problems(bad)).toMatchObject([{ section: 'tools' }]);
    expect(problems(withTools(bad, [tool()]))).toEqual([]);
  });

  it('refuses tools that could reach somewhere unexpected', () => {
    const only = (t: HttpToolDef) => toolProblems(t, [t]);
    expect(only(tool())).toEqual([]);
    expect(only(tool({ url: 'https://{{host}}.example.com/x' }))).toHaveLength(1);
    expect(only(tool({ allowedHosts: [] }))).toHaveLength(1);
    expect(only(tool({ name: KB_TOOL }))).toHaveLength(1);
    expect(toolProblems(tool(), [tool(), tool()])).toHaveLength(1);
  });
});

describe('importing an OpenAPI description', () => {
  const spec = {
    openapi: '3.1.0',
    servers: [{ url: 'https://api.example.com/v2/' }],
    paths: {
      '/claims/{claimId}': {
        parameters: [{ name: 'claimId', in: 'path', required: true, schema: { type: 'string' } }],
        get: {
          operationId: 'getClaim',
          summary: 'Get a claim',
          parameters: [
            { name: 'year', in: 'query', required: true, schema: { type: 'integer' } },
            { name: 'expand', in: 'query', schema: { type: 'string' } },
          ],
        },
        delete: { operationId: 'deleteClaim' },
      },
      '/claims': {
        post: {
          operationId: 'createClaim',
          requestBody: { content: { 'application/json': { schema: { $ref: '#/components/schemas/Claim' } } } },
        },
      },
    },
    components: {
      schemas: {
        Claim: {
          type: 'object',
          required: ['amount'],
          properties: { amount: { type: 'number' }, parent: { $ref: '#/components/schemas/Claim' } },
        },
      },
    },
  };
  const found = operations(spec, serverUrl(spec));
  const byName = (name: string) => found.find((o) => o.tool.name === name)?.tool;

  it('turns path and required query parameters into arguments', () => {
    expect(byName('get_claim')).toMatchObject({
      url: 'https://api.example.com/v2/claims/{{claimId}}?year={{year}}',
      allowedHosts: ['api.example.com'],
      sideEffect: 'READ',
      args: { required: ['claimId', 'year'], additionalProperties: false },
    });
  });

  it('sends a body for writes and survives a schema that refers to itself', () => {
    expect(byName('create_claim')).toMatchObject({
      sendArgsAsBody: true,
      sideEffect: 'WRITE',
      args: { required: ['amount'] },
    });
  });

  it('asks for approval before a delete', () => {
    expect(byName('delete_claim')).toMatchObject({ requiresApproval: true, sideEffect: 'IRREVERSIBLE' });
  });

  it('makes tools the platform accepts', () => {
    for (const o of found)
      expect(
        toolProblems(
          o.tool,
          found.map((f) => f.tool),
        ),
      ).toEqual([]);
  });

  it('ignores server addresses a tool may not use, and other files', () => {
    expect(serverUrl({ servers: [{ url: 'http://api.example.com' }] })).toBe('');
    expect(serverUrl({ servers: [{ url: '/v1' }] })).toBe('');
    expect(() => operations({ swagger: '2.0' }, '')).toThrow();
    expect(snake('GET /v1/users/{id}')).toBe('get_v1_users_id');
  });
});

describe('schemas and JSON being typed', () => {
  it('infers a strict schema from an example', () => {
    expect(inferSchema({ id: 'C-1', amount: 1.5, items: [{ n: 1 }] })).toEqual({
      type: 'object',
      properties: {
        id: { type: 'string' },
        amount: { type: 'number' },
        items: {
          type: 'array',
          items: {
            type: 'object',
            properties: { n: { type: 'integer' } },
            required: ['n'],
            additionalProperties: false,
          },
        },
      },
      required: ['id', 'amount', 'items'],
      additionalProperties: false,
    });
  });

  it('keeps unfinished text and knows it is not JSON', () => {
    expect(unparsed(parseLoose('{"a":'))).toBe(true);
    expect(unparsed(parseLoose('{"a":1}'))).toBe(false);
    expect(parseLoose('  ')).toBeNull();
  });
});

describe('drafts', () => {
  afterEach(() => localStorage.clear());
  const draft = { def: newAgent('api', 'claims'), basedOn: null };

  it('are kept per tenant and removed on request', () => {
    writeDraft('acme', 'claims', draft);
    expect(readDraft('acme', 'claims')).toEqual(draft);
    expect(listDrafts('acme')).toHaveLength(1);
    expect(listDrafts('other')).toHaveLength(0);
    clearDrafts('acme');
    expect(readDraft('acme', 'claims')).toBeNull();
  });

  it('report when the browser will not store them, and ignore damaged ones', () => {
    localStorage.setItem('agents.draft.acme.claims', '{oops');
    expect(readDraft('acme', 'claims')).toBeNull();
    vi.spyOn(Storage.prototype, 'setItem').mockImplementation(() => {
      throw new Error('full');
    });
    expect(writeDraft('acme', 'claims', draft)).toBe(false);
  });
});

describe('text for people', () => {
  it('formats numbers', () => {
    expect(pct(0.806)).toBe('80.6%');
    expect(pct(null)).toBe('n/a');
    expect(money(0)).toBe('$0');
    expect(cost(0, false)).toBe('$0');
    expect(cost(0, true)).toBe('Price unknown');
    expect(cost(1.5, true)).toBe('$1.50 (partial)');
    expect(cost(1.5, false)).toBe('$1.50');
    expect(duration(61_000)).toBe('1 min 1 s');
  });

  it('shortens the drift headline', () => {
    expect(headline('DRIFT down, EXTERNAL: pass rate 98% -> 80% (p=0.0000, n=5)')).toBe(
      'Pass rate 98% -> 80% (p<0.0001, n=5)',
    );
    expect(headline('IMPROVED, INTERNAL: pass rate 70% -> 100% (p=0.0010, n=5)')).toBe(
      'Pass rate 70% -> 100% (p=0.0010, n=5)',
    );
    expect(headline('DRIFT up, INTERNAL: pass rate 70% -> 100%')).toBe('Improved: pass rate 70% -> 100%');
  });

  it('uses the server message only when it was written for people', () => {
    expect(message(400, { error: 'no scorer named x' })).toBe('no scorer named x');
    expect(message(404, { timestamp: 'now', status: 404, error: 'Not Found' })).toMatch(/may have been deleted/);
    expect(message(500, '<html>')).toMatch(/error 500/);
  });
});

describe('models without a price', () => {
  const provider = (name: string, pricedModels: string[]) => ({ name, pricedModels }) as ProviderStatus;
  const def = {
    kind: 'agentic',
    agent: { name: 'a', version: '1', route: { fallback: ['azure:big', 'azure:small'], rules: [{ use: ['test:x'] }] } },
  } as unknown as AgentDefinition;

  it('are those of a known provider that lists no price for them', () => {
    expect(unpriced(def, [provider('azure', ['small'])])).toEqual(['azure:big']);
    expect(unpriced(def, [provider('azure', ['small', 'big'])])).toEqual([]);
    expect(unpriced(def, undefined)).toEqual([]);
  });
});
