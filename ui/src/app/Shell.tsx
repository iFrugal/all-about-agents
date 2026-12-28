import {
  Activity,
  BadgeCheck,
  Bell,
  BookOpen,
  Bot,
  Hand,
  ChartNoAxesColumn,
  ClipboardCheck,
  FlaskConical,
  Gauge,
  GitCompareArrows,
  KeyRound,
  LockKeyhole,
  Menu,
  Plug,
  Rocket,
  Server,
  Route as RouteIcon,
  ScrollText,
  SlidersHorizontal,
  Sparkles,
  Wrench,
  X,
  type LucideIcon,
} from 'lucide-react';
import { useQuery } from '@tanstack/react-query';
import { useEffect, useRef, useState, type ReactNode } from 'react';
import { NavLink, Outlet, useLocation, useMatch } from 'react-router';
import { q } from '../api/queries';
import type { Role } from '../api/types';
import { useSession } from './session';

interface Item {
  to: string;
  label: string;
  icon: LucideIcon;
  role?: Role;
  end?: boolean;
  badge?: () => ReactNode;
}

/** How many tool calls wait for a person, polled with the inbox. */
function WaitingCount() {
  const pending = useQuery(q.approvals('pending'));
  const n = pending.data?.length ?? 0;
  return n ? (
    <span className="badge" aria-label={`${n} waiting`}>
      {n}
    </span>
  ) : null;
}

const GROUPS: { label: string; items: Item[] }[] = [
  {
    label: 'Build',
    items: [
      { to: '/agents', label: 'Agents', icon: Bot, end: true },
      { to: '/knowledge', label: 'Knowledge', icon: BookOpen },
      { to: '/providers', label: 'Model providers', icon: Plug, role: 'EDITOR' },
      { to: '/mcp-servers', label: 'MCP servers', icon: Server },
    ],
  },
  {
    label: 'Evaluate',
    items: [
      { to: '/evals', label: 'Eval runs', icon: FlaskConical },
      { to: '/compare', label: 'Compare', icon: GitCompareArrows },
      { to: '/drift', label: 'Drift', icon: Bell },
      { to: '/reviews', label: 'Review', icon: ClipboardCheck, role: 'REVIEWER' },
      { to: '/judges', label: 'Judges', icon: BadgeCheck },
      { to: '/suggested-cases', label: 'Suggested cases', icon: Sparkles },
    ],
  },
  {
    label: 'Operate',
    items: [
      { to: '/approvals', label: 'Approvals', icon: Hand, badge: () => <WaitingCount /> },
      { to: '/traces', label: 'Traces', icon: Activity },
      { to: '/usage', label: 'Usage', icon: ChartNoAxesColumn },
      { to: '/keys', label: 'Access keys', icon: KeyRound, role: 'ADMIN' },
      { to: '/secrets', label: 'Secrets', icon: LockKeyhole, role: 'EDITOR' },
      { to: '/audit', label: 'Audit log', icon: ScrollText, role: 'ADMIN' },
    ],
  },
];

const AGENT: Item[] = [
  { to: 'setup', label: 'Setup', icon: SlidersHorizontal },
  { to: 'tools', label: 'Tools', icon: Wrench },
  { to: 'knowledge', label: 'Knowledge', icon: BookOpen },
  { to: 'routing', label: 'Models and routing', icon: RouteIcon },
  { to: 'evals', label: 'Evals', icon: FlaskConical },
  { to: 'releases', label: 'Releases', icon: Rocket },
  { to: 'runs', label: 'Runs', icon: Activity },
  { to: 'monitor', label: 'Live scoring', icon: Gauge },
];

function Links({ items, base = '' }: { items: Item[]; base?: string }) {
  const { can } = useSession();
  return (
    <ul>
      {items
        .filter((i) => !i.role || can(i.role))
        .map(({ to, label, icon: Icon, end, badge }) => (
          <li key={to}>
            <NavLink to={base + to} end={end}>
              <Icon size={16} aria-hidden />
              {label}
              {badge?.()}
            </NavLink>
          </li>
        ))}
    </ul>
  );
}

export function Shell() {
  const { me, signOut } = useSession();
  const { pathname } = useLocation();
  const [openAt, setOpenAt] = useState<string | null>(null);
  const main = useRef<HTMLElement>(null);
  const at = useMatch('/agents/:name/*')?.params.name;
  const agent = at === 'new' ? undefined : at;
  // Opening the menu remembers the page it was opened on, so following a link closes it.
  const open = openAt === pathname;

  const shown = useRef(pathname);

  // Moving to another page starts at its top, for the keyboard and screen readers too. The first page is left alone.
  useEffect(() => {
    if (shown.current === pathname) return;
    shown.current = pathname;
    main.current?.focus({ preventScroll: true });
    window.scrollTo(0, 0);
  }, [pathname]);

  return (
    <div className="shell">
      <a className="skip" href="#main">
        Skip to content
      </a>
      <div className="rail" data-open={open}>
        <div className="brand">
          <img src="/favicon.svg" alt="" width="26" height="26" />
          <span>All About Agents</span>
          <button
            type="button"
            className="menu"
            aria-expanded={open}
            aria-controls="nav"
            onClick={() => setOpenAt(open ? null : pathname)}
          >
            {open ? <X size={18} aria-hidden /> : <Menu size={18} aria-hidden />}
            Menu
          </button>
        </div>
        <nav id="nav" aria-label="Main">
          {agent ? (
            <div className="agent-nav">
              <p className="agent-name">{agent}</p>
              <Links items={AGENT} base={`/agents/${agent}/`} />
            </div>
          ) : null}
          {GROUPS.map((g) => (
            <div key={g.label} role="group" aria-label={g.label}>
              <p className="nav-label" aria-hidden>
                {g.label}
              </p>
              <Links items={g.items} />
            </div>
          ))}
        </nav>
        <div className="who">
          <span title={me.name}>{me.name}</span>
          <span>
            {me.tenant}, {me.role.toLowerCase()}
          </span>
          <button type="button" className="link" onClick={signOut}>
            Sign out
          </button>
        </div>
      </div>
      <main id="main" ref={main} tabIndex={-1}>
        <Outlet />
      </main>
    </div>
  );
}
