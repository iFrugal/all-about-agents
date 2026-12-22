import type { ReactNode } from 'react';
import type { Comparison } from '../api/types';
import { headline } from '../lib/format';
import { Notice } from './ui';

const VERDICT = {
  DROPPED: { tone: 'bad', title: 'This is a real drop, not noise' },
  IMPROVED: { tone: 'ok', title: 'This is a real improvement, not noise' },
  INCONCLUSIVE: { tone: 'warn', title: 'Could not check for a change' },
  NONE: { tone: 'ok', title: 'No significant change' },
} as const;

/** What a comparison of two runs found, in the same words wherever one is shown. */
export function Verdict({ c, children }: { c: Pick<Comparison, 'verdict' | 'headline'>; children?: ReactNode }) {
  const { tone, title } = VERDICT[c.verdict];
  return (
    <Notice tone={tone} title={title}>
      <p>{headline(c.headline)}</p>
      {children}
    </Notice>
  );
}
