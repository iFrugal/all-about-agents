import type {
  AgentDefinition,
  AgentKind,
  AgentSpec,
  ApiAgentSpec,
  HttpToolDef,
  ProviderStatus,
  RouteSpec,
} from '../api/types';
import { unparsed } from './schema';

export const KB_TOOL = 'kb_search';

export type Section = 'setup' | 'tools' | 'knowledge' | 'routing';

export interface Problem {
  section: Section;
  message: string;
}

/** Fields both kinds of agent have. */
export type Shared = Pick<
  ApiAgentSpec & AgentSpec,
  'name' | 'version' | 'instructions' | 'route' | 'tags' | 'temperature'
>;

const EMPTY_ROUTE: RouteSpec = { rules: [], fallback: [] };

export const kindOf = (def: AgentDefinition): AgentKind => (def.kind === 'agentic' ? 'agentic' : 'api');

export function shared(def: AgentDefinition): Shared {
  const spec = kindOf(def) === 'api' ? def.api : def.agent;
  return spec ?? { name: '', version: '1', route: EMPTY_ROUTE };
}

export function patchShared(def: AgentDefinition, patch: Partial<Shared>): AgentDefinition {
  return kindOf(def) === 'api'
    ? { ...def, api: { ...(def.api as ApiAgentSpec), ...patch } }
    : { ...def, agent: { ...(def.agent as AgentSpec), ...patch } };
}

export function newAgent(kind: AgentKind, name: string): AgentDefinition {
  const base = { name, version: '1', instructions: '', route: EMPTY_ROUTE };
  return kind === 'api'
    ? { kind, api: { ...base, maxRepairs: 1 } }
    : { kind, agent: { ...base, tools: [] }, tools: [] };
}

/** Changes the mode and carries over what both modes understand, including the knowledge base. */
export function switchKind(def: AgentDefinition, kind: AgentKind): AgentDefinition {
  if (kindOf(def) === kind) return def;
  const { name, version, instructions, route, tags, temperature } = shared(def);
  const base = { name, version, instructions, route, tags, temperature };
  if (kind === 'api') return { kind, api: { ...base, maxRepairs: 1, retrieval: def.knowledgeBase } };
  return withTools({ kind, agent: { ...base, tools: [] }, knowledgeBase: def.api?.retrieval }, []);
}

export const retrievalOf = (def: AgentDefinition) =>
  (kindOf(def) === 'api' ? def.api?.retrieval : def.knowledgeBase) ?? null;

export function patchRetrieval(def: AgentDefinition, retrieval: AgentDefinition['knowledgeBase']): AgentDefinition {
  if (kindOf(def) === 'api') return { ...def, api: { ...(def.api as ApiAgentSpec), retrieval } };
  return withTools({ ...def, knowledgeBase: retrieval }, def.tools ?? []);
}

/** An agentic agent may only call tools it lists, so the list always follows the definitions. */
export function withTools(def: AgentDefinition, tools: HttpToolDef[]): AgentDefinition {
  return listTools(def, tools, otherToolNames(def));
}

/** Tools listed by name only: neither defined by this agent nor the knowledge base search. These are platform tools and subagents. */
function otherToolNames(def: AgentDefinition): string[] {
  const own = new Set([KB_TOOL, ...(def.tools ?? []).map((t) => t.name)]);
  return (def.agent?.tools ?? []).filter((name) => !own.has(name));
}

/** Every tool the agent can use: its own, the platform's (also those of MCP servers), and the search of its knowledge base. */
export function usableTools(def: AgentDefinition): string[] {
  if (kindOf(def) === 'api') return [];
  return [...new Set([...(def.agent?.tools ?? []), ...(def.knowledgeBase ? [KB_TOOL] : [])])];
}

/** Another agentic agent called as a tool. */
export const SUBAGENT_PREFIX = 'subagent_';

export const platformToolNames = (def: AgentDefinition) =>
  otherToolNames(def).filter((name) => !name.startsWith(SUBAGENT_PREFIX));

/** The agents this agent may hand tasks to. */
export const subagentNames = (def: AgentDefinition) =>
  otherToolNames(def)
    .filter((name) => name.startsWith(SUBAGENT_PREFIX))
    .map((name) => name.slice(SUBAGENT_PREFIX.length));

export const withPlatformTools = (def: AgentDefinition, names: string[]) =>
  listTools(def, def.tools ?? [], [...names, ...subagentNames(def).map((n) => SUBAGENT_PREFIX + n)]);

export const withSubagents = (def: AgentDefinition, agents: string[]) =>
  listTools(def, def.tools ?? [], [...platformToolNames(def), ...agents.map((n) => SUBAGENT_PREFIX + n)]);

function listTools(def: AgentDefinition, tools: HttpToolDef[], platform: string[]): AgentDefinition {
  const names = [...new Set([...tools.map((t) => t.name), ...platform])];
  if (def.knowledgeBase) names.push(KB_TOOL);
  return { ...def, tools, agent: { ...(def.agent as AgentSpec), tools: names } };
}

export function nextVersion(version: string): string {
  const m = /^(.*?)(\d+)$/.exec(version);
  return m ? `${m[1]}${Number(m[2]) + 1}` : `${version}-2`;
}

export const NAME = /^[a-z][a-z0-9-]{1,60}$/;
export const VERSION = /^[A-Za-z0-9._-]{1,40}$/;
const TOOL_NAME = /^[a-z][a-z0-9_]{1,40}$/;

export function toolProblems(tool: HttpToolDef, all: HttpToolDef[]): string[] {
  const out: string[] = [];
  if (!TOOL_NAME.test(tool.name)) out.push('Name it in lowercase snake_case, such as policy_lookup.');
  if (tool.name === KB_TOOL) out.push(`${KB_TOOL} is reserved for the knowledge base.`);
  if (all.filter((t) => t.name === tool.name).length > 1) out.push('Another tool has this name.');
  if (!tool.url.startsWith('https://')) out.push('The URL must start with https://.');
  else if ((tool.url.slice(8).split('/', 1)[0] ?? '').includes('{{')) out.push('Placeholders cannot be in the host.');
  else if (!tool.allowedHosts.includes(hostOf(tool.url))) out.push('Add the URL host to the allowed hosts.');
  if (unparsed(tool.args)) out.push('The argument schema is not valid JSON.');
  return out;
}

export function hostOf(url: string): string {
  try {
    return new URL(url.replace(/\{\{\w+\}\}/g, 'x')).hostname;
  } catch {
    return '';
  }
}

/** Everything that would make the server refuse this definition, said before it is sent. */
export function problems(def: AgentDefinition): Problem[] {
  const out: Problem[] = [];
  const { name, version, route } = shared(def);
  if (!NAME.test(name)) out.push({ section: 'setup', message: 'The name needs lowercase letters, digits and dashes.' });
  if (!VERSION.test(version))
    out.push({ section: 'setup', message: 'The version can use letters, digits, dots and dashes.' });
  if (kindOf(def) === 'api' && unparsed(def.api?.outputSchema))
    out.push({ section: 'setup', message: 'The output schema is not valid JSON.' });
  const rules = route.rules ?? [];
  if (!(route.fallback ?? []).length && !rules.some((r) => r.use.length))
    out.push({ section: 'routing', message: 'Choose at least one model.' });
  if (rules.some((r) => !r.use.length)) out.push({ section: 'routing', message: 'Every rule needs a model.' });
  if (kindOf(def) === 'agentic') {
    const tools = def.tools ?? [];
    for (const t of tools) {
      const first = toolProblems(t, tools)[0];
      if (first) out.push({ section: 'tools', message: `${t.name || 'Unnamed tool'}: ${first}` });
    }
  }
  return out;
}

/** The models an agent may use that belong to a configured provider which has no price for them. */
export function unpriced(def: AgentDefinition, providers: ProviderStatus[] | undefined) {
  const { route } = shared(def);
  const models = new Set([...(route.fallback ?? []), ...(route.rules ?? []).flatMap((r) => r.use)]);
  return [...models].filter((m) => {
    const at = m.indexOf(':');
    const p = providers?.find((x) => x.name === m.slice(0, at));
    return p && !p.pricedModels.includes(m.slice(at + 1));
  });
}
