import {
  createBrowserRouter,
  isRouteErrorResponse,
  Link,
  Navigate,
  useRouteError,
  type RouteObject,
} from 'react-router';
import { RequireSession } from './app/session';
import { SignIn, SignInCallback } from './app/SignIn';
import { Shell } from './app/Shell';
import { Page } from './components/Page';
import { Empty, Notice, Skeleton } from './components/ui';
import { CALLBACK } from './lib/signin';

function NotFound() {
  return (
    <Page title="Page not found" crumbs={[{ label: 'Page not found' }]}>
      <Empty
        title="There is nothing at this address"
        action={
          <Link to="/agents" className="btn btn-plain">
            Go to agents
          </Link>
        }
      >
        The link may be old or mistyped.
      </Empty>
    </Page>
  );
}

function Crashed() {
  const error = useRouteError();
  const detail = isRouteErrorResponse(error) ? error.statusText : error instanceof Error ? error.message : '';
  return (
    <div className="content">
      <Notice tone="bad" title="This page stopped working">
        <p>{detail}</p>
        <button type="button" className="btn btn-plain" onClick={() => window.location.reload()}>
          Reload
        </button>
      </Notice>
    </div>
  );
}

const agent = () => import('./pages/agent/workspace');

const pages: RouteObject[] = [
  { path: 'agents', lazy: async () => ({ Component: (await import('./pages/agent/AgentsPage')).AgentsPage }) },
  { path: 'agents/new', lazy: async () => ({ Component: (await import('./pages/agent/AgentsPage')).NewAgentPage }) },
  {
    path: 'agents/:name',
    lazy: async () => ({ Component: (await agent()).AgentLayout }),
    children: [
      { index: true, element: <Navigate to="setup" replace /> },
      { path: 'setup', lazy: async () => ({ Component: (await import('./pages/agent/SetupPage')).SetupPage }) },
      { path: 'tools', lazy: async () => ({ Component: (await import('./pages/agent/ToolsPage')).ToolsPage }) },
      {
        path: 'knowledge',
        lazy: async () => ({ Component: (await import('./pages/agent/KnowledgePage')).KnowledgePage }),
      },
      { path: 'routing', lazy: async () => ({ Component: (await import('./pages/agent/RoutingPage')).RoutingPage }) },
      { path: 'evals', lazy: async () => ({ Component: (await import('./pages/agent/EvalsPage')).EvalsPage }) },
      {
        path: 'releases',
        lazy: async () => ({ Component: (await import('./pages/agent/ReleasesPage')).ReleasesPage }),
      },
      { path: 'runs', lazy: async () => ({ Component: (await import('./pages/agent/RunsPage')).RunsPage }) },
      { path: 'monitor', lazy: async () => ({ Component: (await import('./pages/agent/MonitorPage')).MonitorPage }) },
    ],
  },
  { path: 'knowledge', lazy: async () => ({ Component: (await import('./pages/admin/KnowledgePage')).KnowledgePage }) },
  { path: 'providers', lazy: async () => ({ Component: (await import('./pages/admin/ProvidersPage')).ProvidersPage }) },
  { path: 'evals', lazy: async () => ({ Component: (await import('./pages/evals/EvalsPage')).EvalsPage }) },
  { path: 'evals/:id', lazy: async () => ({ Component: (await import('./pages/evals/RunPage')).RunPage }) },
  { path: 'compare', lazy: async () => ({ Component: (await import('./pages/evals/ComparePage')).ComparePage }) },
  { path: 'drift', lazy: async () => ({ Component: (await import('./pages/evals/DriftPage')).DriftPage }) },
  { path: 'reviews', lazy: async () => ({ Component: (await import('./pages/evals/ReviewPages')).ReviewsPage }) },
  {
    path: 'reviews/:id',
    lazy: async () => ({ Component: (await import('./pages/evals/ReviewPages')).ReviewItemPage }),
  },
  { path: 'suites/edit', lazy: async () => ({ Component: (await import('./pages/evals/SuitePage')).SuitePage }) },
  { path: 'suites/new', lazy: async () => ({ Component: (await import('./pages/evals/SuitePage')).SuitePage }) },
  {
    path: 'suggested-cases',
    lazy: async () => ({ Component: (await import('./pages/evals/SuggestedCasesPage')).SuggestedCasesPage }),
  },
  { path: 'judges', lazy: async () => ({ Component: (await import('./pages/evals/JudgesPage')).JudgesPage }) },
  { path: 'approvals', lazy: async () => ({ Component: (await import('./pages/admin/ApprovalsPage')).ApprovalsPage }) },
  { path: 'traces', lazy: async () => ({ Component: (await import('./pages/admin/TracesPages')).TracesPage }) },
  { path: 'traces/:id', lazy: async () => ({ Component: (await import('./pages/admin/TracesPages')).TracePage }) },
  { path: 'usage', lazy: async () => ({ Component: (await import('./pages/admin/UsagePage')).UsagePage }) },
  {
    path: 'mcp-servers',
    lazy: async () => ({ Component: (await import('./pages/admin/McpServersPage')).McpServersPage }),
  },
  { path: 'secrets', lazy: async () => ({ Component: (await import('./pages/admin/SecretsPage')).SecretsPage }) },
  { path: 'keys', lazy: async () => ({ Component: (await import('./pages/admin/KeysPage')).KeysPage }) },
  { path: 'audit', lazy: async () => ({ Component: (await import('./pages/admin/AuditPage')).AuditPage }) },
  { path: '*', element: <NotFound /> },
];

export const router = createBrowserRouter([
  { path: '/sign-in', element: <SignIn /> },
  { path: CALLBACK, element: <SignInCallback /> },
  {
    element: <RequireSession />,
    hydrateFallbackElement: <Skeleton />,
    children: [
      {
        element: <Shell />,
        children: [
          { index: true, element: <Navigate to="/agents" replace /> },
          { errorElement: <Crashed />, children: pages },
        ],
      },
    ],
  },
]);
