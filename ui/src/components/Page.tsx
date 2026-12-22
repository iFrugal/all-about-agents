import { Fragment, type ReactNode } from 'react';
import { Link } from 'react-router';

export interface Crumb {
  label: string;
  to?: string;
}

interface Props {
  title: string;
  lede?: ReactNode;
  crumbs: Crumb[];
  status?: ReactNode;
  actions?: ReactNode;
  children: ReactNode;
}

/** The frame every screen shares: where you are, its state, its main actions, then the content. */
export function Page({ title, lede, crumbs, status, actions, children }: Props) {
  return (
    <>
      <title>{`${title} · ${crumbs[0]?.label === title ? 'All About Agents' : `${crumbs.at(-1)?.label ?? ''} · All About Agents`}`}</title>
      <div className="topbar">
        <nav aria-label="Breadcrumb">
          {crumbs.map((c, i) => (
            <Fragment key={c.label + i}>
              {i > 0 ? (
                <span className="crumb-sep" aria-hidden>
                  /
                </span>
              ) : null}
              {c.to ? (
                <Link to={c.to}>{c.label}</Link>
              ) : (
                <span aria-current={i === crumbs.length - 1 ? 'page' : undefined}>{c.label}</span>
              )}
            </Fragment>
          ))}
        </nav>
        {status}
        {actions ? <div className="actions">{actions}</div> : null}
      </div>
      <div className="content">
        <div className="page-head">
          <h1>{title}</h1>
          {lede ? <p>{lede}</p> : null}
        </div>
        {children}
      </div>
    </>
  );
}
