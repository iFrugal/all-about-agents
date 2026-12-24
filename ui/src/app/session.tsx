import { useQuery, useQueryClient } from '@tanstack/react-query';
import { createContext, use, useEffect, type ReactNode } from 'react';
import { Navigate, Outlet, useLocation, useNavigate } from 'react-router';
import { ApiError, session, SIGNED_OUT } from '../api/client';
import type { Me, Role } from '../api/types';
import { clearDrafts } from '../lib/drafts';
import { ErrorNotice, Skeleton } from '../components/ui';
import { NoRole, whoami } from './SignIn';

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

/** Everything behind this needs an identity: an API key, a sign-in, or the single sign-on proxy in front of the server. */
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
  const here = location.pathname + location.search + location.hash;
  const status = me.error instanceof ApiError ? me.error.status : null;
  if (status === 401) return <Navigate to="/sign-in" replace state={{ from: here }} />;
  if (status === 403) return <NoRole to={here} />;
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
