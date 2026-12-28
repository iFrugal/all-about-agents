import { useId, useState, type ButtonHTMLAttributes, type InputHTMLAttributes, type ReactNode } from 'react';
import { Link, type LinkProps } from 'react-router';
import { Check, CircleAlert, Copy, TriangleAlert } from 'lucide-react';
import { ApiError } from '../api/client';

export type Tone = 'ok' | 'warn' | 'bad' | 'plain';

export function Chip({ tone = 'plain', children }: { tone?: Tone; children: ReactNode }) {
  return <span className={`chip chip-${tone}`}>{children}</span>;
}

interface ButtonProps extends ButtonHTMLAttributes<HTMLButtonElement> {
  variant?: 'primary' | 'plain' | 'danger';
  small?: boolean;
  busy?: boolean;
}

export function Button({ variant = 'plain', small, busy, disabled, children, className = '', ...rest }: ButtonProps) {
  return (
    <button
      type="button"
      className={`btn btn-${variant}${small ? ' btn-small' : ''} ${className}`}
      disabled={disabled || busy}
      aria-busy={busy || undefined}
      {...rest}
    >
      {children}
    </button>
  );
}

export function ButtonLink({
  variant = 'plain',
  small,
  ...rest
}: LinkProps & { variant?: 'primary' | 'plain'; small?: boolean }) {
  return <Link className={`btn btn-${variant}${small ? ' btn-small' : ''}`} {...rest} />;
}

interface FieldProps {
  label: string;
  hint?: ReactNode;
  error?: string | false | null;
  children: (props: { id: string; 'aria-describedby'?: string; 'aria-invalid'?: true }) => ReactNode;
}

/** A label, a control, and the hint or error that describes it. */
export function Field({ label, hint, error, children }: FieldProps) {
  const id = useId();
  const note = error || hint;
  return (
    <div className="field">
      <label htmlFor={id}>{label}</label>
      {children({
        id,
        ...(note ? { 'aria-describedby': `${id}-note` } : {}),
        ...(error ? { 'aria-invalid': true as const } : {}),
      })}
      {note ? (
        <p id={`${id}-note`} className={error ? 'field-error' : 'hint'}>
          {note}
        </p>
      ) : null}
    </div>
  );
}

type TextInputProps = Omit<InputHTMLAttributes<HTMLInputElement>, 'onChange' | 'value'> & {
  label: string;
  hint?: ReactNode;
  error?: string | false | null;
  mono?: boolean;
  value: string;
  onChange: (value: string) => void;
};

export function TextField({ label, hint, error, mono, onChange, ...rest }: TextInputProps) {
  return (
    <Field label={label} hint={hint} error={error}>
      {(p) => (
        <input
          type="text"
          className={mono ? 'input mono' : 'input'}
          onChange={(e) => onChange(e.target.value)}
          {...p}
          {...rest}
        />
      )}
    </Field>
  );
}

/** A number that may be left empty, in which case the server's default applies. */
export function NumberField({
  value,
  onChange,
  ...rest
}: Omit<TextInputProps, 'value' | 'onChange'> & {
  value: number | null | undefined;
  onChange: (value: number | null) => void;
}) {
  return (
    <TextField
      type="number"
      inputMode="decimal"
      value={value == null ? '' : String(value)}
      onChange={(v) => onChange(v === '' || Number.isNaN(Number(v)) ? null : Number(v))}
      {...rest}
    />
  );
}

export function TextArea({
  label,
  hint,
  error,
  mono,
  rows = 5,
  value,
  onChange,
  placeholder,
}: Pick<TextInputProps, 'label' | 'hint' | 'error' | 'mono' | 'value' | 'onChange' | 'placeholder'> & {
  rows?: number;
}) {
  return (
    <Field label={label} hint={hint} error={error}>
      {(p) => (
        <textarea
          className={mono ? 'input mono' : 'input'}
          rows={rows}
          value={value}
          placeholder={placeholder}
          spellCheck={!mono}
          onChange={(e) => onChange(e.target.value)}
          {...p}
        />
      )}
    </Field>
  );
}

export function Select({
  label,
  hint,
  value,
  onChange,
  options,
  disabled,
}: {
  label: string;
  hint?: ReactNode;
  value: string;
  onChange: (value: string) => void;
  options: { value: string; label: string }[];
  disabled?: boolean;
}) {
  return (
    <Field label={label} hint={hint}>
      {(p) => (
        <select className="input" value={value} disabled={disabled} onChange={(e) => onChange(e.target.value)} {...p}>
          {options.map((o) => (
            <option key={o.value} value={o.value}>
              {o.label}
            </option>
          ))}
        </select>
      )}
    </Field>
  );
}

export function Toggle({
  label,
  hint,
  checked,
  onChange,
  disabled,
}: {
  label: string;
  hint?: ReactNode;
  checked: boolean;
  onChange: (on: boolean) => void;
  disabled?: boolean;
}) {
  const id = useId();
  return (
    <div className="toggle">
      <div>
        <label htmlFor={id}>{label}</label>
        {hint ? (
          <p id={`${id}-hint`} className="hint">
            {hint}
          </p>
        ) : null}
      </div>
      <input
        id={id}
        type="checkbox"
        role="switch"
        className="switch"
        checked={checked}
        disabled={disabled}
        aria-describedby={hint ? `${id}-hint` : undefined}
        onChange={(e) => onChange(e.target.checked)}
      />
    </div>
  );
}

export function Segmented<T extends string>({
  label,
  value,
  onChange,
  options,
}: {
  label: string;
  value: T;
  onChange: (value: T) => void;
  options: { value: T; label: string }[];
}) {
  return (
    <div className="segmented" role="group" aria-label={label}>
      {options.map((o) => (
        <button key={o.value} type="button" aria-pressed={o.value === value} onClick={() => onChange(o.value)}>
          {o.label}
        </button>
      ))}
    </div>
  );
}

export function Card({
  title,
  hint,
  actions,
  flush,
  children,
}: {
  title?: ReactNode;
  hint?: ReactNode;
  actions?: ReactNode;
  /** The content, usually a table, runs to the card's edges. */
  flush?: boolean;
  children?: ReactNode;
}) {
  return (
    <section className={flush ? 'card card-flush' : 'card'}>
      {title ? (
        <header className="card-head">
          <div>
            <h2>{title}</h2>
            {hint ? <p className="hint">{hint}</p> : null}
          </div>
          {actions ? <div className="actions">{actions}</div> : null}
        </header>
      ) : null}
      {children}
    </section>
  );
}

export interface Column<T> {
  head: string;
  cell: (row: T) => ReactNode;
  num?: boolean;
  /** Hides the heading visually, for columns of buttons. */
  quiet?: boolean;
}

export function Table<T>({
  rows,
  columns,
  rowKey,
  caption,
}: {
  rows: T[];
  columns: Column<T>[];
  rowKey: (row: T) => string;
  caption: string;
}) {
  return (
    // Wide tables scroll inside this region, so it has to be reachable from the keyboard.
    // eslint-disable-next-line jsx-a11y/no-noninteractive-tabindex
    <div className="table-wrap" tabIndex={0} role="region" aria-label={caption}>
      <table>
        <caption className="sr-only">{caption}</caption>
        <thead>
          <tr>
            {columns.map((c) => (
              <th key={c.head} scope="col" className={c.num ? 'num' : undefined}>
                {c.quiet ? <span className="sr-only">{c.head}</span> : c.head}
              </th>
            ))}
          </tr>
        </thead>
        <tbody>
          {rows.map((row) => (
            <tr key={rowKey(row)}>
              {columns.map((c, i) =>
                i === 0 ? (
                  <th key={c.head} scope="row">
                    {c.cell(row)}
                  </th>
                ) : (
                  <td key={c.head} className={c.num ? 'num' : undefined}>
                    {c.cell(row)}
                  </td>
                ),
              )}
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  );
}

export function Empty({ title, children, action }: { title: string; children?: ReactNode; action?: ReactNode }) {
  return (
    <div className="empty">
      <h3>{title}</h3>
      {children ? <p>{children}</p> : null}
      {action}
    </div>
  );
}

export function Notice({
  tone,
  title,
  children,
}: {
  tone: 'warn' | 'bad' | 'ok';
  title: string;
  children?: ReactNode;
}) {
  const Icon = tone === 'ok' ? Check : tone === 'warn' ? TriangleAlert : CircleAlert;
  return (
    <div className={`notice notice-${tone}`} role={tone === 'bad' ? 'alert' : 'status'}>
      <Icon size={18} aria-hidden />
      <div>
        <strong>{title}</strong>
        {children ? <div>{children}</div> : null}
      </div>
    </div>
  );
}

export function ErrorNotice({ error, title, retry }: { error: unknown; title: string; retry?: () => void }) {
  if (!error) return null;
  const text = error instanceof Error ? error.message : 'Something went wrong.';
  const retryable = retry && !(error instanceof ApiError && [403, 404].includes(error.status));
  return (
    <Notice tone="bad" title={title}>
      <p>{text}</p>
      {retryable ? (
        <Button small onClick={retry}>
          Try again
        </Button>
      ) : null}
    </Notice>
  );
}

export function Skeleton({ rows = 4 }: { rows?: number }) {
  return (
    <div className="skeleton" role="status" aria-label="Loading">
      {Array.from({ length: rows }, (_, i) => (
        <span key={i} />
      ))}
    </div>
  );
}

interface QueryLike<T> {
  data: T | undefined;
  error: unknown;
  refetch: () => unknown;
}

/** One place for the loading, failed and loaded states of a request. */
export function Loaded<T>({
  query,
  what,
  rows,
  children,
}: {
  query: QueryLike<T>;
  /** What is being loaded, as in "Could not load {what}". */
  what: string;
  rows?: number;
  children: (data: T) => ReactNode;
}) {
  if (query.data !== undefined) return <>{children(query.data)}</>;
  if (query.error)
    return <ErrorNotice error={query.error} title={`Could not load ${what}`} retry={() => void query.refetch()} />;
  return <Skeleton rows={rows} />;
}

export function CopyButton({ value, label = 'Copy' }: { value: string; label?: string }) {
  const [state, setState] = useState<'idle' | 'done' | 'failed'>('idle');
  const copy = async () => {
    try {
      await navigator.clipboard.writeText(value);
      setState('done');
    } catch {
      setState('failed');
    }
    setTimeout(() => setState('idle'), 2000);
  };
  return (
    <Button small onClick={() => void copy()}>
      {state === 'done' ? <Check size={14} aria-hidden /> : <Copy size={14} aria-hidden />}
      <span aria-live="polite">
        {state === 'done' ? 'Copied' : state === 'failed' ? 'Select the text to copy it' : label}
      </span>
    </Button>
  );
}

export function Code({ children, label, light }: { children: string; label: string; light?: boolean }) {
  return (
    // A long value scrolls inside the block, so it has to be reachable from the keyboard.
    // eslint-disable-next-line jsx-a11y/no-noninteractive-tabindex
    <pre className={light ? 'code code-light' : 'code'} tabIndex={0} role="region" aria-label={label}>
      <code>{children}</code>
    </pre>
  );
}

export function Facts({ items }: { items: [string, ReactNode][] }) {
  return (
    <dl className="facts">
      {items.map(([k, v]) => (
        <div key={k}>
          <dt>{k}</dt>
          <dd>{v}</dd>
        </div>
      ))}
    </dl>
  );
}

export function Stats({ items }: { items: { label: string; value: ReactNode; note?: ReactNode }[] }) {
  return (
    <dl className="card stats">
      {items.map((s) => (
        <div key={s.label}>
          <dt>{s.label}</dt>
          <dd>
            {s.value}
            {s.note ? <small>{s.note}</small> : null}
          </dd>
        </div>
      ))}
    </dl>
  );
}

/** Comma-separated values, edited as one line of text. */
export function ListField({
  value,
  onChange,
  ...rest
}: Omit<TextInputProps, 'value' | 'onChange'> & { value: string[]; onChange: (value: string[]) => void }) {
  const [text, setText] = useState(value.join(', '));
  return (
    <TextField
      value={text}
      onChange={(v) => {
        setText(v);
        onChange([...new Set(v.split(',').map((s) => s.trim()))].filter(Boolean));
      }}
      {...rest}
    />
  );
}
