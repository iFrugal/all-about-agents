import type { AgentDefinition } from '../api/types';

/**
 * Unsaved agent edits, kept in this browser so a refresh or a closed tab does not lose them. Definitions never hold
 * secrets: tools name the environment variables that do. Drafts are removed on save, on discard and on sign-out.
 */
export interface Draft {
  def: AgentDefinition;
  /** The saved version the edits started from; null for an agent that has never been saved. */
  basedOn: string | null;
}

const prefix = (tenant: string) => `agents.draft.${tenant}.`;

export function readDraft(tenant: string, name: string): Draft | null {
  try {
    const raw = localStorage.getItem(prefix(tenant) + name);
    const draft = raw ? (JSON.parse(raw) as Draft) : null;
    return draft?.def?.kind ? draft : null;
  } catch {
    return null;
  }
}

/** False when the browser refuses to store it (private mode, full storage); the edits then live only in the page. */
export function writeDraft(tenant: string, name: string, draft: Draft | null): boolean {
  try {
    if (draft) localStorage.setItem(prefix(tenant) + name, JSON.stringify(draft));
    else localStorage.removeItem(prefix(tenant) + name);
    return true;
  } catch {
    return false;
  }
}

const names = (tenant: string) =>
  Object.keys(localStorage)
    .filter((k) => k.startsWith(prefix(tenant)))
    .map((k) => k.slice(prefix(tenant).length));

export const listDrafts = (tenant: string) =>
  names(tenant).flatMap((name) => {
    const draft = readDraft(tenant, name);
    return draft ? [{ name, draft }] : [];
  });

export const clearDrafts = (tenant: string) => names(tenant).forEach((name) => writeDraft(tenant, name, null));
