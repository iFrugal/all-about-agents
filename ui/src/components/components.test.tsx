import { render, screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { useState } from 'react';
import { describe, expect, it, vi } from 'vitest';
import type { Trace } from '../api/types';
import { ApiError } from '../api/client';
import { JsonField } from './JsonField';
import { TraceView } from './TraceView';
import { TrendChart } from './TrendChart';
import { Loaded, TextField } from './ui';

const at = (ms: number) => new Date(Date.UTC(2026, 0, 1) + ms).toISOString();
const ATTACK = '<img src=x onerror="alert(1)">';

const span = { parentId: 'root', input: null, output: null, tokens: null, cost: null, error: null };
const trace: Trace = {
  schemaVersion: '1',
  caseId: 'c',
  trial: 1,
  targetVersion: 'a@1',
  status: 'ok',
  model: { requested: 'm', reported: 'm', fingerprint: null },
  output: ATTACK,
  endState: null,
  error: null,
  start: at(0),
  end: at(1000),
  waitedMs: 0,
  usage: { inputTokens: 1, outputTokens: 1, costUsd: 0, costUnknown: false },
  toolCalls: [
    { name: 'send_email', arguments: { to: ATTACK }, result: null, decision: 'denied', error: 'not allowed' },
  ],
  securityEvents: [],
  spans: [
    { ...span, id: 'root', parentId: null, type: 'agent', name: 'invoke_agent a', start: at(0), end: at(1000) },
    { ...span, id: 's1', type: 'model', name: 'chat gpt', start: at(0), end: at(400), output: 'thinking' },
    { ...span, id: 's2', type: 'tool', name: 'execute_tool send_email', start: at(400), end: at(500), output: ATTACK },
  ],
};

describe('TraceView', () => {
  it('shows untrusted trace content as text, never as markup', async () => {
    const { container } = render(<TraceView trace={trace} />);
    await userEvent.click(screen.getByRole('button', { name: /send_email/ }));
    expect(screen.getAllByText(ATTACK).length).toBeGreaterThan(1);
    expect(container.querySelector('img')).toBeNull();
  });

  it('says when the guard blocked a call', () => {
    render(<TraceView trace={trace} />);
    expect(screen.getByText('Blocked by the guard')).toBeInTheDocument();
  });

  it('counts one step as one', () => {
    render(<TraceView trace={{ ...trace, spans: trace.spans.slice(0, 2) }} />);
    expect(screen.getByText(/^1 step in/)).toBeInTheDocument();
  });

  it('says when passages were left out, and nothing about them', () => {
    const detail = 'knowledge base hr has passages limited to access groups, so they were left out';
    const event = { type: 'kb_access_limited', severity: 'low', detail, toolName: null };
    render(<TraceView trace={{ ...trace, securityEvents: [event] }} />);
    expect(screen.getByText('Some passages were left out').closest('.notice')).toHaveTextContent(
      'Knowledge base hr has passages limited to access groups',
    );
  });

  it('still works for a sender that reports no steps', () => {
    render(<TraceView trace={{ ...trace, spans: [], start: null, end: null }} />);
    expect(screen.getByText('No steps were recorded')).toBeInTheDocument();
  });
});

describe('JsonField', () => {
  it('keeps what was typed and explains it until it is valid', async () => {
    const seen = vi.fn();
    function Host() {
      const [value, setValue] = useState<unknown>(null);
      return (
        <JsonField
          label="Schema"
          value={value}
          onChange={(v) => {
            seen(v);
            setValue(v);
          }}
        />
      );
    }
    render(<Host />);
    const box = screen.getByLabelText('Schema');
    await userEvent.type(box, '{{"a":1');
    expect(box).toHaveValue('{"a":1');
    expect(box).toHaveAccessibleDescription(/not valid JSON/);
    await userEvent.type(box, '}');
    expect(seen).toHaveBeenLastCalledWith({ a: 1 });
    expect(box).not.toHaveAttribute('aria-invalid');
  });
});

describe('Loaded', () => {
  const show = (error: unknown, refetch = vi.fn()) => {
    render(
      <Loaded query={{ data: undefined, error, refetch }} what="agents">
        {() => null}
      </Loaded>,
    );
    return refetch;
  };

  it('offers another try when that could help', async () => {
    const refetch = show(new ApiError(0, 'Could not reach the server.'));
    await userEvent.click(within(screen.getByRole('alert')).getByRole('button', { name: 'Try again' }));
    expect(refetch).toHaveBeenCalled();
  });

  it('does not offer one when the answer is no', () => {
    show(new ApiError(403, 'Your role does not allow this.'));
    expect(screen.queryByRole('button')).toBeNull();
  });
});

it('ties a field to its error', () => {
  render(<TextField label="Name" value="A" onChange={vi.fn()} error="Use lowercase letters." hint="Callers use it." />);
  expect(screen.getByLabelText('Name')).toHaveAccessibleDescription('Use lowercase letters.');
  expect(screen.getByLabelText('Name')).toBeInvalid();
});

it('describes the trend in words', () => {
  const p = (id: string, value: number) => ({ id, at: at(0), value, ok: value > 0.8 });
  render(<TrendChart label="Pass rate of retail" points={[p('a', 0.98), p('b', 0.8)]} />);
  expect(screen.getByRole('img')).toHaveAccessibleName(
    'Pass rate of retail. 2 runs, from 98.0% to 80.0%, lowest 80.0%.',
  );
});
