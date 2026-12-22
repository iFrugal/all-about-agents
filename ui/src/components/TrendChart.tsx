import { useState } from 'react';
import { pct, plural, when } from '../lib/format';

export interface Point {
  id: string;
  at: string | null;
  value: number;
  ok: boolean;
}

const W = 640;
const H = 180;
const PAD = { left: 44, right: 12, top: 12, bottom: 26 };

/** Pass rate over time, oldest first. The same numbers are in the runs table below it, for people who prefer that. */
export function TrendChart({ points, label }: { points: Point[]; label: string }) {
  const [active, setActive] = useState<number | null>(null);
  const low = Math.min(...points.map((p) => p.value));
  const floor = Math.max(0, Math.floor(low * 10 - 0.5) / 10);
  const x = (i: number) => PAD.left + (i * (W - PAD.left - PAD.right)) / Math.max(points.length - 1, 1);
  const y = (v: number) => PAD.top + ((1 - v) / (1 - floor || 1)) * (H - PAD.top - PAD.bottom);
  const ticks = [1, (1 + floor) / 2, floor];
  const shown = active === null ? undefined : points[active];
  const last = points.length - 1;
  return (
    <figure className="chart">
      <svg
        viewBox={`0 0 ${W} ${H}`}
        role="img"
        aria-label={`${label}. ${plural(points.length, 'run')}, from ${pct(points[0]?.value)} to ${pct(points[last]?.value)}, lowest ${pct(low)}.`}
        onPointerLeave={() => setActive(null)}
        onPointerMove={(e) => {
          const box = e.currentTarget.getBoundingClientRect();
          const px = ((e.clientX - box.left) / box.width) * W;
          const step = (W - PAD.left - PAD.right) / Math.max(last, 1);
          setActive(Math.min(last, Math.max(0, Math.round((px - PAD.left) / step))));
        }}
      >
        {ticks.map((t) => (
          <g key={t}>
            <line className="grid" x1={PAD.left} x2={W - PAD.right} y1={y(t)} y2={y(t)} />
            <text x={PAD.left - 8} y={y(t) + 4} textAnchor="end">
              {pct(t, 0)}
            </text>
          </g>
        ))}
        {shown && active !== null ? (
          <line className="crosshair" x1={x(active)} x2={x(active)} y1={PAD.top} y2={H - PAD.bottom} />
        ) : null}
        <polyline points={points.map((p, i) => `${x(i)},${y(p.value)}`).join(' ')} />
        {points.map((p, i) => (
          <circle
            key={p.id}
            className={p.ok ? '' : 'low'}
            cx={x(i)}
            cy={y(p.value)}
            r={i === active || !p.ok ? 5 : 4}
          />
        ))}
        <text x={PAD.left} y={H - 6}>
          {when(points[0]?.at)}
        </text>
        <text x={W - PAD.right} y={H - 6} textAnchor="end">
          {when(points[last]?.at)}
        </text>
      </svg>
      <figcaption className="hint">
        {shown
          ? `${when(shown.at)}: ${pct(shown.value)} passed, ${shown.ok ? 'meets the bar' : 'below the bar'}`
          : 'Orange points are runs below the bar. Point at the chart to read a run.'}
      </figcaption>
    </figure>
  );
}
