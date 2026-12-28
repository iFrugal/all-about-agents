import { useQueryClient } from '@tanstack/react-query';
import { useCallback, useEffect, useState, type ReactNode } from 'react';
import { useLocation, useNavigate, useSearchParams } from 'react-router';
import { api, ApiError, ok, session } from '../api/client';
import { Button, Notice, Skeleton, TextField } from '../components/ui';
import {
  CALLBACK,
  finishSignIn,
  returnPath,
  signedInAs,
  SignInError,
  signInConfig,
  startSignIn,
  type SignInProblem,
} from '../lib/signin';

export const whoami = () => ok(api.GET('/api/v1/me'));

const refused = (e: unknown) => e instanceof ApiError && e.status === 401;

function Panel({ title, heading, children }: { title: string; heading: string; children: ReactNode }) {
  return (
    <main className="signin">
      <title>{`${title} · All About Agents`}</title>
      <div className="card">
        <img src="/favicon.svg" alt="" width="36" height="36" />
        <h1>{heading}</h1>
        {children}
      </div>
    </main>
  );
}

const SENTENCE: Record<SignInProblem, (provider: string) => string> = {
  refused: (p) => `You cancelled, or this account is not allowed to sign in with ${p}.`,
  expired: () => 'This sign-in link has expired or was already used. Start again from the sign-in page.',
  unreachable: (p) => `Could not reach ${p}. Check your connection and try again.`,
  insecure: () => 'This way of signing in needs a secure address. Open this page with https, or use an API key.',
  rejected: (p) =>
    `You signed in with ${p}, but this server did not accept it. Ask an admin to check the sign-in settings.`,
  failed: (p) => `The sign-in with ${p} did not complete. If it happens again, tell an admin.`,
};

function sentence(e: SignInError) {
  const words = SENTENCE[e.problem](signInConfig()?.providerName ?? 'the identity provider');
  return e.code ? `${words} The provider's code for this is ${e.code}.` : words;
}

/** Going to the provider: whether the page is about to be left, and what went wrong if it was not. */
function useProvider(leavingAlready = false) {
  const [leaving, setLeaving] = useState(leavingAlready);
  const [problem, setProblem] = useState<SignInError | null>(null);
  useEffect(() => {
    // The browser's Back button can bring the page back as it was left.
    const back = (e: PageTransitionEvent) => {
      if (e.persisted) setLeaving(false);
    };
    window.addEventListener('pageshow', back);
    return () => window.removeEventListener('pageshow', back);
  }, []);
  const go = useCallback(async (to: string, otherAccount = false) => {
    setLeaving(true);
    setProblem(null);
    try {
      await startSignIn(to, otherAccount);
    } catch (e) {
      setProblem(e as SignInError);
      setLeaving(false);
    }
  }, []);
  return { leaving, problem, go };
}

function Problem({ of }: { of: SignInError | null }) {
  return of ? (
    <Notice tone="bad" title="Sign-in did not work">
      <p>{sentence(of)}</p>
    </Notice>
  ) : null;
}

function KeyForm({ from, secondary }: { from: string; secondary: boolean }) {
  const client = useQueryClient();
  const navigate = useNavigate();
  const [key, setKey] = useState('');
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  const submit = async () => {
    setBusy(true);
    setError(null);
    session.setKey(key.trim());
    try {
      client.setQueryData(['me'], await whoami());
      await navigate(from, { replace: true });
    } catch (e) {
      session.clear();
      setError(
        refused(e)
          ? 'That key was not accepted. It may have been revoked, or part of it is missing.'
          : (e as Error).message,
      );
    } finally {
      setBusy(false);
    }
  };

  return (
    <form
      className="stack"
      onSubmit={(e) => {
        e.preventDefault();
        if (key.trim()) void submit();
      }}
    >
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
      <Button type="submit" variant={secondary ? 'plain' : 'primary'} busy={busy} disabled={!key.trim()}>
        {busy ? 'Checking the key' : secondary ? 'Sign in with a key' : 'Sign in'}
      </Button>
    </form>
  );
}

/**
 * Sign-in with the identity provider when one is set, and with an API key. "/sign-in?sso" goes straight to the
 * provider, for links from other apps; "&to=" names the page to open afterwards.
 */
export function SignIn() {
  const client = useQueryClient();
  const navigate = useNavigate();
  const location = useLocation();
  const [params] = useSearchParams();
  const provider = signInConfig();
  const from = returnPath(params.get('to') ?? (location.state as { from?: string } | null)?.from);
  const straight = params.has('sso');
  const { leaving, problem, go } = useProvider(straight && provider !== null);

  useEffect(() => {
    if (!straight) return;
    let current = true;
    void (async () => {
      let known = true;
      try {
        client.setQueryData(['me'], await whoami());
      } catch (e) {
        known = !refused(e);
      }
      if (!current) return;
      // Signed in already. Any other trouble, such as an account without a role, is explained there.
      if (known) return navigate(from, { replace: true });
      session.clear();
      // Without "?sso" in the history, coming back to this page starts nothing by itself.
      await navigate('/sign-in', { replace: true, state: { from } });
      if (signInConfig()) await go(from);
    })();
    return () => {
      current = false;
    };
  }, [straight, from, client, navigate, go]);

  return (
    <Panel title="Sign in" heading="Sign in to All About Agents">
      {provider ? (
        <>
          <Problem of={problem} />
          <Button variant="primary" busy={leaving} onClick={() => void go(from)}>
            {leaving ? `Opening ${provider.providerName}` : `Sign in with ${provider.providerName}`}
          </Button>
          <p className="or">or</p>
        </>
      ) : null}
      <KeyForm from={from} secondary={provider !== null} />
      <p className="hint">
        {provider
          ? `An admin can create a key under Access keys. A sign-in with ${provider.providerName} also ends when you close this tab.`
          : 'No key yet? An admin can create one under Access keys. If your company uses single sign-on, open this page through its usual address and you will be signed in.'}
      </p>
    </Panel>
  );
}

/** Where the provider sends the browser back to. Finishes the sign-in once, and never starts another by itself. */
export function SignInCallback() {
  const client = useQueryClient();
  const navigate = useNavigate();
  const [url] = useState(() => window.location.href);
  const [problem, setProblem] = useState<SignInError | null>(null);

  useEffect(() => {
    let current = true;
    // The code and state leave the address bar and the history before anything else happens.
    window.history.replaceState(window.history.state, '', CALLBACK);
    void (async () => {
      try {
        const to = await finishSignIn(url);
        session.clearKey();
        try {
          client.setQueryData(['me'], await whoami());
        } catch (e) {
          if (refused(e)) {
            session.clear();
            throw new SignInError('rejected', undefined, to);
          }
          // No role, or no server: the page itself says so, also after a reload.
        }
        if (current) await navigate(to, { replace: true });
      } catch (e) {
        if (current) setProblem(e as SignInError);
      }
    })();
    return () => {
      current = false;
    };
  }, [url, client, navigate]);

  if (!problem)
    return (
      <main className="signin">
        <title>Signing in · All About Agents</title>
        <Skeleton />
      </main>
    );
  return (
    <Panel title="Sign-in did not work" heading="Sign-in did not work">
      <p role="alert">{sentence(problem)}</p>
      <Button
        variant="primary"
        onClick={() => void navigate('/sign-in', { replace: true, state: { from: problem.to } })}
      >
        Back to sign-in
      </Button>
    </Panel>
  );
}

/** A real account that nobody gave a role. Asking the server again would not help, so this offers ways out instead. */
export function NoRole({ to }: { to: string }) {
  const client = useQueryClient();
  const navigate = useNavigate();
  const { leaving, problem, go } = useProvider();
  const account = signedInAs();
  return (
    <Panel title="No access" heading="No access yet">
      <p>
        {account ? (
          <>
            You are signed in as <strong className="breakable">{account}</strong>, but this account has no role here.
          </>
        ) : (
          'You are signed in, but this account has no role here.'
        )}{' '}
        Ask an admin to give it one, then sign in again.
      </p>
      <Problem of={problem} />
      {signInConfig() ? (
        <Button variant="primary" busy={leaving} onClick={() => void go(to, true)}>
          Use another account
        </Button>
      ) : null}
      <Button
        onClick={() => {
          session.clear();
          client.clear();
          void navigate('/sign-in', { state: { from: to } });
        }}
      >
        Back to sign-in
      </Button>
    </Panel>
  );
}
