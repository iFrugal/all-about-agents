import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { render, screen } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import type { ReactNode } from 'react';
import { MemoryRouter } from 'react-router';
import { describe, expect, it, vi } from 'vitest';
import { api } from '../api/client';
import type { Approval, Me } from '../api/types';
import { SessionProvider } from '../app/session';
import { applyEvent, emptyRun } from '../lib/live';
import { ApprovalDetail, argumentsText, DecideButtons } from './Approvals';
import { LiveView } from './LiveRun';

const ATTACK = '<img src=x onerror="alert(1)">';

function wrap(role: Me['role'], children: ReactNode) {
  const me = { tenant: 'default', role, name: 'tester', keyId: 'k' } as unknown as Me;
  return (
    <QueryClientProvider client={new QueryClient()}>
      <MemoryRouter>
        <SessionProvider me={me} signOut={() => {}}>
          {children}
        </SessionProvider>
      </MemoryRouter>
    </QueryClientProvider>
  );
}

const approval: Approval = {
  id: 'apr_1',
  runId: 'ar_1',
  agent: 'refunder@1',
  tool: 'issue_refund',
  arguments: JSON.stringify({ order: 'A1', note: ATTACK }),
  sideEffect: 'irreversible',
  reason: 'side effect requires approval',
  status: 'pending',
  requestedBy: 'alice',
  requestedAt: '2026-12-22T07:00:00Z',
  expiresAt: '2026-12-22T07:30:00Z',
  decidedBy: null,
  decidedAt: null,
  note: null,
};

describe('approvals', () => {
  it('shows untrusted arguments as text, never as markup', () => {
    const { container } = render(wrap('VIEWER', <ApprovalDetail a={approval} />));
    expect(container.querySelector('img')).toBeNull();
    expect(screen.getByText(/onerror/)).toBeTruthy();
    expect(screen.getByText('Cannot be undone')).toBeTruthy();
  });

  it('pretty-prints JSON arguments and keeps anything else as it is', () => {
    expect(argumentsText('{"a":1}')).toBe('{\n  "a": 1\n}');
    expect(argumentsText('not json')).toBe('not json');
    expect(argumentsText(null)).toBe('{}');
  });

  it('offers the decision only to editors, and sends the note', async () => {
    render(wrap('VIEWER', <DecideButtons id="apr_1" />));
    expect(screen.queryByRole('button', { name: 'Approve' })).toBeNull();

    const post = vi
      .spyOn(api, 'POST')
      .mockResolvedValue({ data: { ...approval, status: 'approved' }, response: new Response('{}') } as never);
    render(wrap('EDITOR', <DecideButtons id="apr_1" />));
    await userEvent.type(screen.getByLabelText('Note (optional)'), 'confirmed');
    await userEvent.click(screen.getByRole('button', { name: 'Approve' }));
    await vi.waitFor(() => expect(post).toHaveBeenCalled());
    expect(post.mock.calls[0]?.[0]).toBe('/api/v1/approvals/{id}/approve');
    expect(post.mock.calls[0]?.[1]).toEqual({ params: { path: { id: 'apr_1' } }, body: { note: 'confirmed' } });
    post.mockRestore();
  });
});

describe('LiveView', () => {
  it('shows streamed text as plain text and asks for the pending approval in place', () => {
    const run = [
      { event: 'step', data: { step: 1 } },
      { event: 'text', data: { text: ATTACK } },
      { event: 'tool_call', data: { tool: 'issue_refund', arguments: { order: 'A1' } } },
      {
        event: 'approval_requested',
        data: { approvalId: 'apr_1', tool: 'issue_refund', sideEffect: 'irreversible', reason: 'needs a person' },
      },
    ].reduce(applyEvent, emptyRun());
    const { container } = render(wrap('EDITOR', <LiveView run={run} />));
    expect(container.querySelector('img')).toBeNull();
    expect(screen.getByText('Waiting for approval to run issue_refund')).toBeTruthy();
    expect(screen.getByRole('button', { name: 'Approve' })).toBeTruthy();
  });
});
