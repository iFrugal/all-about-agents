import type { HttpToolDef, SideEffect } from '../api/types';
import type { JsonSchema } from './schema';

type Obj = Record<string, unknown>;
const obj = (v: unknown): Obj => (typeof v === 'object' && v !== null && !Array.isArray(v) ? (v as Obj) : {});
const list = (v: unknown): unknown[] => (Array.isArray(v) ? v : []);
const str = (v: unknown) => (typeof v === 'string' ? v : '');

export interface Operation {
  id: string;
  method: string;
  path: string;
  effect: SideEffect;
  tool: HttpToolDef;
}

const EFFECT: Record<string, SideEffect> = {
  get: 'READ',
  post: 'WRITE',
  put: 'WRITE',
  patch: 'WRITE',
  delete: 'IRREVERSIBLE',
};

export function snake(s: string) {
  const out = s
    .replace(/([a-z0-9])([A-Z])/g, '$1_$2')
    .replace(/[^A-Za-z0-9]+/g, '_')
    .replace(/^[_\d]+|_+$/g, '')
    .toLowerCase()
    .slice(0, 40);
  return out.length > 1 ? out : `call_${out || 'api'}`;
}

/** Inlines local references. Cycles and very deep schemas become "any value" instead of failing the import. */
function inline(root: Obj, node: unknown, depth = 0): unknown {
  if (Array.isArray(node)) return node.map((n) => inline(root, n, depth));
  if (typeof node !== 'object' || node === null) return node;
  const ref = str((node as Obj).$ref);
  if (ref) {
    if (!ref.startsWith('#/') || depth > 6) return {};
    const target = ref
      .slice(2)
      .split('/')
      .reduce<unknown>((at, key) => obj(at)[key.replace(/~1/g, '/').replace(/~0/g, '~')], root);
    return inline(root, target ?? {}, depth + 1);
  }
  return Object.fromEntries(Object.entries(node).map(([k, v]) => [k, inline(root, v, depth)]));
}

/** The base URL in the description, when it is one a tool may use (absolute and https). */
export function serverUrl(spec: unknown): string {
  const url = str(obj(list(obj(spec).servers)[0]).url).replace(/\/+$/, '');
  return url.startsWith('https://') && !url.includes('{') ? url : '';
}

/**
 * One HTTP tool per operation in an OpenAPI 3 description. Path parameters and required query parameters become
 * arguments, and so do the fields of a JSON body. Optional query parameters are left out: a tool URL is a fixed
 * template, so an argument the model did not send would go out as an empty value.
 */
export function operations(spec: unknown, baseUrl: string): Operation[] {
  const root = obj(spec);
  if (!str(root.openapi).startsWith('3')) throw new Error('This is not an OpenAPI 3 description in JSON.');
  const base = baseUrl.replace(/\/+$/, '');
  const host = base.startsWith('https://') ? new URL(base).hostname : '';
  const used = new Set<string>();
  const out: Operation[] = [];
  for (const [path, itemRaw] of Object.entries(obj(root.paths))) {
    const item = obj(itemRaw);
    for (const [method, effect] of Object.entries(EFFECT)) {
      if (!(method in item)) continue;
      const op = obj(item[method]);
      const properties: Obj = {};
      const required: string[] = [];
      let url = base + path;
      const query: string[] = [];
      for (const raw of [...list(item.parameters), ...list(op.parameters)]) {
        const p = obj(inline(root, raw));
        const where = str(p.in);
        const arg = str(p.name).replace(/\W/g, '_');
        if (where !== 'path' && !(where === 'query' && p.required === true)) continue;
        properties[arg] = { ...obj(p.schema), ...(str(p.description) ? { description: str(p.description) } : {}) };
        if (!required.includes(arg)) required.push(arg);
        if (where === 'path') url = url.replace(`{${str(p.name)}}`, `{{${arg}}}`);
        else query.push(`${encodeURIComponent(str(p.name))}={{${arg}}}`);
      }
      if (query.length) url += `?${query.join('&')}`;
      const body = obj(inline(root, obj(obj(obj(inline(root, op.requestBody)).content)['application/json']).schema));
      const hasBody = Object.keys(obj(body.properties)).length > 0;
      if (hasBody) {
        Object.assign(properties, body.properties);
        for (const r of list(body.required)) if (typeof r === 'string' && !required.includes(r)) required.push(r);
      }
      const id = str(op.operationId) || `${method} ${path}`;
      let name = snake(id);
      for (let i = 2; used.has(name); i++) name = `${snake(id).slice(0, 37)}_${i}`;
      used.add(name);
      const args: JsonSchema = { type: 'object', properties, required, additionalProperties: false };
      out.push({
        id,
        method: method.toUpperCase(),
        path,
        effect,
        tool: {
          name,
          description: str(op.summary) || str(op.description).slice(0, 300) || id,
          sideEffect: effect,
          args,
          method: method.toUpperCase(),
          url,
          sendArgsAsBody: hasBody,
          allowedHosts: host ? [host] : [],
          requiresApproval: effect === 'IRREVERSIBLE',
          resultTrusted: false,
        },
      });
    }
  }
  return out;
}
