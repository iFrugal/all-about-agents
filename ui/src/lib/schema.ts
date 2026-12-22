type Json = unknown;
export type JsonSchema = Record<string, Json>;

const isObject = (v: Json): v is Record<string, Json> => typeof v === 'object' && v !== null && !Array.isArray(v);

/** A strict JSON Schema for one example value. A starting point to edit, not a guess at what is optional. */
export function inferSchema(example: Json): JsonSchema {
  if (example === null) return { type: ['string', 'null'] };
  if (Array.isArray(example)) return { type: 'array', items: example.length ? inferSchema(example[0]) : {} };
  if (isObject(example)) {
    return {
      type: 'object',
      properties: Object.fromEntries(Object.entries(example).map(([k, v]) => [k, inferSchema(v)])),
      required: Object.keys(example),
      additionalProperties: false,
    };
  }
  if (typeof example === 'number') return { type: Number.isInteger(example) ? 'integer' : 'number' };
  return { type: typeof example };
}

/** Parses JSON the user is typing. Text that does not parse yet is kept as a string, so nothing they wrote is lost. */
export function parseLoose(text: string): Json {
  if (!text.trim()) return null;
  try {
    const value: Json = JSON.parse(text);
    return typeof value === 'string' ? text : value;
  } catch {
    return text;
  }
}

/** True for what parseLoose returns when the text was not JSON. */
export const unparsed = (v: Json): v is string => typeof v === 'string';
