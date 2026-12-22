import { useQuery, useQueryClient } from '@tanstack/react-query';
import { createContext, use, useEffect, useState, type ReactNode } from 'react';
import { Navigate, Outlet, useLocation, useNavigate } from 'react-router';
import { api, ApiError, ok, session, SIGNED_OUT } from '../api/client';
import type { Me, Role } from '../api/types';
import { clearDrafts } from '../lib/drafts';
import { Button, ErrorNotice, Skeleton, TextField } from '../components/ui';

const RANK: Record<Role, number> = { VIEWER: 0, REVIEWER: 1, EDITOR: 2, ADMIN: 3 };

interface Session {
  me: Me;
  /** The server checks every request too. This only decides what to offer. */
  can: (role: Role) => boolean;
  signOut: () => void;
}

const Context = createContext<Session | null>(null);

export function useSession(): Session {
  const value = use(Context);
  if (!value) throw new Error('useSession outside a signed-in page');
  return value;
}

export function SessionProvider({ me, signOut, children }: { me: Me; signOut: () => void; children: ReactNode }) {
  return <Context value={{ me, can: (role) => RANK[me.role] >= RANK[role], signOut }}>{children}</Context>;
}

const whoami = () => ok(api.GET('/api/v1/me'));

/** Everything behind this needs an identity: an API key, or single sign-on through the proxy in front of the server. */
export function RequireSession() {
  const client = useQueryClient();
  const navigate = useNavigate();
  const location = useLocation();
  const me = useQuery({ queryKey: ['me'], queryFn: whoami, staleTime: Infinity });

  useEffect(() => {
    const expired = () => {
      session.clear();
      void client.resetQueries({ queryKey: ['me'] });
    };
    window.addEventListener(SIGNED_OUT, expired);
    return () => window.removeEventListener(SIGNED_OUT, expired);
  }, [client]);

  if (me.data) {
    const signOut = () => {
      session.clear();
      clearDrafts(me.data.tenant);
      client.clear();
      void navigate('/sign-in');
    };
    return (
      <SessionProvider me={me.data} signOut={signOut}>
        <Outlet />
      </SessionProvider>
    );
  }
  if (me.error instanceof ApiError && me.error.status === 401)
    return <Navigate to="/sign-in" replace state={{ from: location.pathname + location.search }} />;
  return (
    <main className="signin">
      {me.error ? (
        <ErrorNotice error={me.error} title="Could not open the app" retry={() => void me.refetch()} />
      ) : (
        <Skeleton />
      )}
    </main>
  );
}

export function SignIn() {
  const client = useQueryClient();
  const navigate = useNavigate();
  const location = useLocation();
  const [key, setKey] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const from = (location.state as { from?: string } | null)?.from ?? '/agents';

  const submit = async () => {
    setBusy(true);
    setError(null);
    session.set(key.trim());
    try {
      client.setQueryData(['me'], await whoami());
      await navigate(from, { replace: true });
    } catch (e) {
      session.clear();
      setError(
        e instanceof ApiError && e.status === 401
          ? 'That key was not accepted. It may have been revoked, or part of it is missing.'
          : (e as Error).message,
      );
    } finally {
      setBusy(false);
    }
  };

  return (
    <main className="signin">
      <title>Sign in · All About Agents</title>
      <form
        className="card"
        onSubmit={(e) => {
          e.preventDefault();
          if (key.trim()) void submit();
        }}
      >
        <img src="/favicon.svg" alt="" width="36" height="36" />
        <h1>Sign in to All About Agents</h1>
        <TextField
          label="API key"
          type="password"
          autoComplete="off"
          mono
          placeholder="aag_"
          value={key}
          onChange={setKey}
          error={error}
          hint="The key stays in this browser tab and is forgotten when you close it."
        />
        <Button type="submit" variant="primary" busy={busy} disabled={!key.trim()}>
          {busy ? 'Checking the key' : 'Sign in'}
        </Button>
        <p className="hint">
          No key yet? An admin can create one under Access keys. If your company uses single sign-on, open this page
          through its usual address and you will be signed in.
        </p>
      </form>
    </main>
  );
}
