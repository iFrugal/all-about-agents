import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { render, screen } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router';
import { afterEach, expect, it, vi } from 'vitest';
import { api } from '../../api/client';
import type { AgentDefinition, HttpToolDef, Me } from '../../api/types';
import { SessionProvider } from '../../app/session';
import { SetupPage } from './SetupPage';
import { ToolsPage } from './ToolsPage';
import { AgentLayout } from './workspace';

afterEach(() => vi.restoreAllMocks());

const http = (name: string): HttpToolDef => ({
  name,
  url: 'https://api.example.com/x',
  allowedHosts: ['api.example.com'],
  sideEffect: 'READ',
});

function show(section: 'setup' | 'tools', def: Partial<AgentDefinition>, listed: string[]) {
  const agent = {
    kind: 'agentic',
    tools: [],
    ...def,
    agent: { name: 'clerk', version: '1', route: { rules: [], fallback: ['p:m'] }, tools: listed },
  };
  const answers: Record<string, unknown> = {
    '/api/v1/agents/{name}': agent,
    '/api/v1/platform-tools': [{ name: 'crm_find', description: 'Finds a customer.', sideEffect: 'READ' }],
  };
  vi.spyOn(api, 'GET').mockImplementation(((url: string) =>
    Promise.resolve({ data: answers[url] ?? [], response: new Response('{}') })) as never);
  return render(
    <QueryClientProvider client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}>
      <MemoryRouter initialEntries={[`/agents/clerk/${section}`]}>
        <SessionProvider me={{ tenant: 'default', role: 'EDITOR', name: 'tester' } as Me} signOut={() => {}}>
          <Routes>
            <Route path="/agents/:name" element={<AgentLayout />}>
              <Route path="setup" element={<SetupPage />} />
              <Route path="tools" element={<ToolsPage />} />
            </Route>
          </Routes>
        </SessionProvider>
      </MemoryRouter>
    </QueryClientProvider>,
  );
}

const readyTools = async () => (await screen.findByRole('link', { name: 'Tools' })).closest('li');

it('counts every tool the agent can use before a save', async () => {
  show('setup', { tools: [http('order_lookup'), http('refund_status')] }, [
    'order_lookup',
    'refund_status',
    'crm_find',
  ]);
  expect(await readyTools()).toHaveTextContent('3 tools');
});

it('counts the search of an attached knowledge base once, listed or not', async () => {
  const kb = { knowledgeBase: { knowledgeBase: 'policies' } };
  const first = show('setup', { tools: [http('order_lookup')], ...kb }, ['order_lookup']);
  expect(await readyTools()).toHaveTextContent('2 tools');
  first.unmount();
  show('setup', { tools: [http('order_lookup')], ...kb }, ['order_lookup', 'kb_search']);
  expect(await readyTools()).toHaveTextContent('2 tools');
});

it('says None only when the agent can use no tool', async () => {
  show('setup', {}, []);
  expect(await readyTools()).toHaveTextContent('None');
});

it('does not say that an agent with only platform tools or a knowledge base has no tools', async () => {
  show('tools', { knowledgeBase: { knowledgeBase: 'policies' } }, ['crm_find']);
  expect(await screen.findByRole('checkbox', { name: 'crm_find' })).toBeChecked();
  expect(screen.queryByText('This agent has no tools yet')).toBeNull();
  expect(screen.getByText('This agent has no HTTP tools of its own')).toBeInTheDocument();
  expect(screen.getByText('kb_search')).toBeInTheDocument();
});

it('says that an agent without any tool has none', async () => {
  show('tools', {}, []);
  expect(await screen.findByText('This agent has no tools yet')).toBeInTheDocument();
  expect(screen.queryByText('kb_search')).toBeNull();
});
