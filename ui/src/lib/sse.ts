/**
 * Server-Sent Events over fetch. EventSource cannot send the Authorization header, so streams are read by hand.
 * Event data is JSON from the server; treat every field as untrusted text when showing it.
 */
export interface SseEvent {
  id?: string;
  event: string;
  data: unknown;
}

/** Splits a growing buffer into complete events; returns them and the unfinished rest. */
export function parseSse(buffer: string): { events: SseEvent[]; rest: string } {
  const events: SseEvent[] = [];
  const normalized = buffer.replace(/\r\n?/g, '\n');
  const blocks = normalized.split('\n\n');
  const rest = blocks.pop() ?? '';
  for (const block of blocks) {
    let id: string | undefined;
    let event = 'message';
    const data: string[] = [];
    for (const line of block.split('\n')) {
      if (line.startsWith(':')) continue;
      const colon = line.indexOf(':');
      const field = colon < 0 ? line : line.slice(0, colon);
      const value = colon < 0 ? '' : line.slice(colon + 1).replace(/^ /, '');
      if (field === 'id') id = value;
      else if (field === 'event') event = value;
      else if (field === 'data') data.push(value);
    }
    if (!data.length) continue;
    const raw = data.join('\n');
    let parsed: unknown = raw;
    try {
      parsed = JSON.parse(raw);
    } catch {
      // Not JSON: keep the text.
    }
    events.push({ id, event, data: parsed });
  }
  return { events, rest };
}

export interface StreamOptions {
  method?: 'GET' | 'POST';
  body?: unknown;
  token?: string | null;
  lastEventId?: string;
  signal?: AbortSignal;
  onEvent: (e: SseEvent) => void;
}

/** Reads a stream until it ends. Throws on an HTTP error with the status and the server's message. */
export async function stream(url: string, opts: StreamOptions): Promise<void> {
  const headers: Record<string, string> = { Accept: 'text/event-stream' };
  if (opts.token) headers.Authorization = `Bearer ${opts.token}`;
  if (opts.lastEventId) headers['Last-Event-ID'] = opts.lastEventId;
  if (opts.body !== undefined) headers['Content-Type'] = 'application/json';
  const res = await fetch(url, {
    method: opts.method ?? 'GET',
    headers,
    body: opts.body === undefined ? undefined : JSON.stringify(opts.body),
    signal: opts.signal,
    cache: 'no-store',
  });
  if (!res.ok || !res.body) {
    let body: unknown = null;
    try {
      body = await res.json();
    } catch {
      // No JSON body.
    }
    throw Object.assign(new Error(`stream failed with ${res.status}`), { status: res.status, body });
  }
  const reader = res.body.pipeThrough(new TextDecoderStream()).getReader();
  let buffer = '';
  for (;;) {
    const { value, done } = await reader.read();
    if (done) break;
    buffer += value;
    const { events, rest } = parseSse(buffer);
    buffer = rest;
    events.forEach(opts.onEvent);
  }
  const { events } = parseSse(buffer + '\n\n');
  events.forEach(opts.onEvent);
}
