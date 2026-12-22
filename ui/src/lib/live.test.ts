import { describe, expect, it, vi } from 'vitest';
import { applyEvent, emptyRun, waitingOn } from './live';
import { parseSse, stream, type SseEvent } from './sse';

describe('parseSse', () => {
  it('splits complete events and keeps the unfinished rest', () => {
    const { events, rest } = parseSse('id:1\nevent:text\ndata:{"text":"Hel"}\n\nid:2\nevent:text\ndata:{"te');
    expect(events).toEqual([{ id: '1', event: 'text', data: { text: 'Hel' } }]);
    expect(rest).toBe('id:2\nevent:text\ndata:{"te');
  });

  it('handles CRLF, comments, a space after the colon, multi-line data and non-JSON data', () => {
    const { events } = parseSse(': keep-alive\r\n\r\nevent: note\r\ndata: line one\r\ndata: line two\r\n\r\n');
    expect(events).toEqual([{ id: undefined, event: 'note', data: 'line one\nline two' }]);
  });

  it('defaults the event name and skips events without data', () => {
    expect(parseSse('id:9\n\ndata:"x"\n\n').events).toEqual([{ id: undefined, event: 'message', data: 'x' }]);
  });
});

describe('stream', () => {
  it('reads events across chunk boundaries and sends the key and Last-Event-ID', async () => {
    const chunks = ['event:text\nda', 'ta:{"text":"a"}\n\nevent:fin', 'ished\ndata:{}\n\n'];
    const body = new ReadableStream({
      start(c) {
        chunks.forEach((x) => c.enqueue(new TextEncoder().encode(x)));
        c.close();
      },
    });
    const fetchMock = vi.fn().mockResolvedValue(new Response(body, { status: 200 }));
    vi.stubGlobal('fetch', fetchMock);
    const seen: SseEvent[] = [];
    await stream('/x', { token: 'k', lastEventId: '7', onEvent: (e) => seen.push(e) });
    expect(seen.map((e) => e.event)).toEqual(['text', 'finished']);
    const headers = fetchMock.mock.calls[0]?.[1]?.headers as Record<string, string>;
    expect(headers.Authorization).toBe('Bearer k');
    expect(headers['Last-Event-ID']).toBe('7');
    vi.unstubAllGlobals();
  });

  it('throws with the status and the server message on an HTTP error', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn().mockResolvedValue(Response.json({ error: 'Your role does not allow this.' }, { status: 403 })),
    );
    await expect(stream('/x', { onEvent: () => {} })).rejects.toMatchObject({
      status: 403,
      body: { error: 'Your role does not allow this.' },
    });
    vi.unstubAllGlobals();
  });
});

const ev = (event: string, data: unknown, id?: string): SseEvent => ({ event, data, id });

describe('live run', () => {
  it('builds steps with streamed text, tool calls, approvals and the result', () => {
    const events = [
      ev('started', { agent: 'a@1' }, '1'),
      ev('step', { step: 1 }, '2'),
      ev('model', { model: 'azure:gpt', toolCalls: 1 }, '3'),
      ev('tool_call', { tool: 'issue_refund', arguments: { order: 'A1' } }, '4'),
      ev(
        'approval_requested',
        { approvalId: 'apr_1', tool: 'issue_refund', sideEffect: 'irreversible', reason: 'r' },
        '5',
      ),
    ];
    let run = events.reduce(applyEvent, emptyRun());
    expect(waitingOn(run)?.approval?.id).toBe('apr_1');
    run = [
      ev('approval_decided', { approvalId: 'apr_1', status: 'approved' }, '6'),
      ev('tool_result', { tool: 'issue_refund', ok: true, decision: 'allowed' }, '7'),
      ev('step', { step: 2 }, '8'),
      ev('text', { text: 'Refund ' }, '9'),
      ev('restart', { model: 'azure:gpt', reason: 'unavailable' }, '10'),
      ev('text', { text: 'Refunded ' }, '11'),
      ev('text', { text: 'A1.' }, '12'),
      ev('finished', { status: 'ok', answer: 'Refunded A1.', traceId: 't1' }, '13'),
    ].reduce(applyEvent, run);
    expect(waitingOn(run)).toBeUndefined();
    expect(run.steps).toHaveLength(2);
    expect(run.steps[0]?.tools[0]).toMatchObject({
      tool: 'issue_refund',
      approval: { status: 'approved' },
      outcome: { decision: 'allowed' },
    });
    expect(run.steps[1]?.text).toBe('Refunded A1.');
    expect(run.restarts).toBe(1);
    expect(run.lastId).toBe('13');
    expect(run.finished).toEqual({ status: 'ok', answer: 'Refunded A1.', traceId: 't1' });
  });

  it('does not change the previous state and ignores malformed data', () => {
    const before = emptyRun();
    const after = applyEvent(before, ev('text', null));
    expect(before.steps).toHaveLength(0);
    expect(after.steps[0]?.text).toBe('');
    expect(applyEvent(after, ev('unknown', 1))).toEqual(after);
  });
});
