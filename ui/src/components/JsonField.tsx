import { useState } from 'react';
import { parseLoose, unparsed } from '../lib/schema';
import { text } from '../lib/format';
import { TextArea } from './ui';

interface Props {
  label: string;
  hint?: string;
  rows?: number;
  value: unknown;
  /** Gets the parsed value, or the raw text while it is not valid JSON (see parseLoose). */
  onChange: (value: unknown) => void;
}

export function JsonField({ label, hint, rows = 10, value, onChange }: Props) {
  const [draft, setDraft] = useState(() => text(value));
  return (
    <TextArea
      label={label}
      hint={hint}
      rows={rows}
      mono
      value={draft}
      error={unparsed(value) && 'This is not valid JSON yet. Check for a missing quote, comma or bracket.'}
      onChange={(v) => {
        setDraft(v);
        onChange(parseLoose(v));
      }}
    />
  );
}
