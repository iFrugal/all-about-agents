'use strict';
// aeval web UI. No framework and no HTML string parsing: every value from the API goes through textContent, so data in
// traces, outputs and judge reasons can never run as code. The page's CSP allows only this script.

const app = document.getElementById('app');
const TOKEN_KEY = 'aeval.token';
let me = null;

// ---- helpers ------------------------------------------------------------------------------------
function h(tag, attrs, ...kids) {
  const el = document.createElement(tag);
  for (const [k, v] of Object.entries(attrs || {})) {
    if (v == null || v === false) continue;
    if (k === 'class') el.className = v;
    else if (k.startsWith('on')) el.addEventListener(k.slice(2), v);
    else el.setAttribute(k, v === true ? '' : v);
  }
  for (const kid of kids.flat()) {
    if (kid == null || kid === false) continue;
    el.append(kid instanceof Node ? kid : document.createTextNode(String(kid)));
  }
  return el;
}
const svg = (tag, attrs) => { const e = document.createElementNS('http://www.w3.org/2000/svg', tag); for (const [k, v] of Object.entries(attrs)) e.setAttribute(k, v); return e; };
const pct = (x, d = 1) => x == null || isNaN(x) ? '–' : (x * 100).toFixed(d) + '%';
const when = (t) => t ? new Date(t).toLocaleString(undefined, { month: 'short', day: 'numeric', hour: '2-digit', minute: '2-digit' }) : '';
const pill = (ok, yes = 'pass', no = 'fail') => h('span', { class: 'pill ' + (ok ? 'pass' : 'fail') }, ok ? yes : no);
const text = (v) => v == null ? '' : typeof v === 'string' ? v : JSON.stringify(v, null, 2);

async function api(path, opts = {}) {
  const headers = { 'Content-Type': 'application/json' };
  const t = sessionStorage.getItem(TOKEN_KEY);
  if (t) headers.Authorization = 'Bearer ' + t;
  const res = await fetch('/api/v1' + path, { ...opts, headers, body: opts.body ? JSON.stringify(opts.body) : undefined });
  if (res.status === 401) {
    sessionStorage.removeItem(TOKEN_KEY);
    if (path !== '/me' && me) { me = null; route(); }
    throw new Error('Signed out');
  }
  const ct = res.headers.get('content-type') || '';
  const data = ct.includes('json') ? await res.json() : await res.text();
  if (!res.ok && res.status !== 409) throw new Error((data && data.error) || ('Request failed: ' + res.status));
  return data;
}

const clean = (nodes) => nodes.flat().filter(n => n != null && n !== false);
function render(...nodes) { app.replaceChildren(...clean(nodes)); app.focus({ preventScroll: true }); }
function fail(e) { render(h('p', { class: 'error' }, e.message)); }

function sparkline(values, w = 96, hgt = 22) {
  const s = svg('svg', { width: w, height: hgt, class: 'spark', 'aria-hidden': 'true' });
  if (values.length < 2) return s;
  const min = Math.min(...values, 0.5), max = Math.max(...values, 1);
  const x = (i) => 2 + i * (w - 4) / (values.length - 1);
  const y = (v) => hgt - 3 - (v - min) / ((max - min) || 1) * (hgt - 6);
  s.append(svg('path', { d: values.map((v, i) => (i ? 'L' : 'M') + x(i).toFixed(1) + ' ' + y(v).toFixed(1)).join(' ') }));
  s.append(svg('circle', { cx: x(values.length - 1), cy: y(values[values.length - 1]), r: 2.5 }));
  return s;
}

// ---- sign-in -------------------------------------------------------------------------------------
async function whoami() {
  try { me = await api('/me'); } catch { me = null; }
  document.getElementById('nav').hidden = !me;
  document.getElementById('who').textContent = me ? `${me.name} · ${me.tenant} · ${me.role.toLowerCase()}` : '';
  return me;
}

function loginView() {
  const input = h('input', { type: 'password', autocomplete: 'off', placeholder: 'aev_…', 'aria-label': 'API key' });
  const err = h('p', { class: 'error' });
  const go = async (ev) => {
    ev.preventDefault();
    sessionStorage.setItem(TOKEN_KEY, input.value.trim());
    if (await whoami()) route(); else { sessionStorage.removeItem(TOKEN_KEY); err.textContent = 'That key was not accepted.'; }
  };
  render(h('form', { class: 'login', onsubmit: go },
    h('h1', {}, 'Sign in'),
    h('p', { class: 'sub' }, 'Paste an API key. It stays in this tab only and is cleared when you close it. With single sign-on, your proxy signs you in instead.'),
    input, h('button', { class: 'primary', type: 'submit' }, 'Sign in'), err));
  input.focus();
}

// ---- runs ----------------------------------------------------------------------------------------
async function runsView() {
  const [rows, alerts, open] = await Promise.all([api('/experiments?limit=300'), api('/alerts?limit=5'), api('/reviews?limit=500').catch(() => [])]);
  const byName = new Map();
  for (const r of rows) { if (!byName.has(r.name)) byName.set(r.name, []); byName.get(r.name).push(r); }
  const latest = rows[0];
  const figures = h('div', { class: 'figures' },
    h('div', { class: 'fig lead' }, h('div', { class: 'k' }, 'Latest run'), h('div', { class: 'v' }, latest ? pct(latest.passRate) : '–', latest ? h('small', {}, latest.name) : null)),
    h('div', { class: 'fig' }, h('div', { class: 'k' }, 'Drift alerts'), h('div', { class: 'v' }, alerts.length ? String(alerts.length) : '0', h('small', {}, 'recent'))),
    h('div', { class: 'fig' }, h('div', { class: 'k' }, 'Waiting for review'), h('div', { class: 'v' }, String(open.length))),
    h('div', { class: 'fig' }, h('div', { class: 'k' }, 'Suites'), h('div', { class: 'v' }, String(byName.size))));
  const alertBlock = alerts.length ? [h('h2', {}, 'Latest drift alert'),
    h('p', {}, h('span', { class: 'pill ' + (alerts[0].label === 'external' || alerts[0].label === 'EXTERNAL' ? 'warn' : 'fail') }, String(alerts[0].label || '').toLowerCase()), ' ',
      alerts[0].headline, ' ', h('a', { href: `#/compare?b=${alerts[0].baseline_id}&c=${alerts[0].experiment_id}` }, 'Compare'))] : [];
  const suites = h('table', {}, h('thead', {}, h('tr', {}, h('th', {}, 'Suite'), h('th', {}, 'Trend'), h('th', { class: 'num' }, 'Pass rate'), h('th', {}, 'Agent'), h('th', {}, 'Last run'), h('th', {}, ''))),
    h('tbody', {}, [...byName.entries()].map(([name, rs]) => h('tr', { class: 'click', onclick: () => location.hash = '#/exp/' + rs[0].id },
      h('td', {}, h('strong', {}, name)), h('td', {}, sparkline(rs.slice(0, 20).reverse().map(r => r.passRate))),
      h('td', { class: 'num' }, pct(rs[0].passRate)), h('td', { class: 'mono' }, rs[0].agentVersion || ''), h('td', { class: 'muted' }, when(rs[0].startedAt)),
      h('td', {}, pill(rs[0].passed, 'meets bar', 'below bar'))))));
  const recent = h('table', {}, h('thead', {}, h('tr', {}, h('th', {}, 'Run'), h('th', {}, 'Suite'), h('th', { class: 'num' }, 'Pass rate'), h('th', {}, 'Agent'), h('th', {}, 'Started'))),
    h('tbody', {}, rows.slice(0, 25).map(r => h('tr', { class: 'click', onclick: () => location.hash = '#/exp/' + r.id },
      h('td', { class: 'mono' }, r.id), h('td', {}, r.name), h('td', { class: 'num' }, pct(r.passRate)), h('td', { class: 'mono' }, r.agentVersion || ''), h('td', { class: 'muted' }, when(r.startedAt))))));
  render(h('h1', {}, 'Runs'), h('p', { class: 'sub' }, 'Every suite, its trend and the latest result.'), figures, ...alertBlock,
    h('h2', {}, 'Suites'), rows.length ? suites : h('div', { class: 'empty' }, 'No runs yet. Run "aeval run -c <config>" or POST /api/v1/runs.'),
    rows.length ? h('h2', {}, 'Recent runs') : null, rows.length ? recent : null);
}

async function experimentView(id) {
  const [e, results] = await Promise.all([api('/experiments/' + encodeURIComponent(id)), api('/experiments/' + encodeURIComponent(id) + '/results')]);
  const s = e.summary;
  let onlyFailed = true;
  const tbody = h('tbody');
  const fill = () => {
    const shown = results.filter(r => !onlyFailed || r.outcome !== 'pass');
    tbody.replaceChildren(...(shown.length ? shown.flatMap(caseRows) : [h('tr', {}, h('td', { colspan: 5, class: 'muted' }, 'No failing cases.'))]));
  };
  const toggle = h('label', {}, h('input', { type: 'checkbox', checked: true, onchange: (ev) => { onlyFailed = ev.target.checked; fill(); } }), ' Only failing cases');
  const download = h('button', { onclick: async () => {
    const html = await api('/experiments/' + encodeURIComponent(id) + '/report');
    const a = h('a', { href: URL.createObjectURL(new Blob([html], { type: 'text/html' })), download: id + '.html' }); a.click();
  } }, 'Download report');
  render(
    h('p', { class: 'muted' }, h('a', { href: '#/' }, 'Runs'), ' / ', e.name),
    h('h1', {}, e.name, ' ', pill(e.passed, 'meets bar', 'below bar')),
    h('p', { class: 'sub mono' }, e.id, ' · ', e.stamp.agentVersion || '', ' · models: ', (e.stamp.observedModels || []).join(', ') || 'not reported'),
    h('div', { class: 'figures' },
      h('div', { class: 'fig lead' }, h('div', { class: 'k' }, 'Pass rate'), h('div', { class: 'v' }, pct(s.passRate), h('small', {}, `95% CI ${pct(s.passRateCiLow, 0)}–${pct(s.passRateCiHigh, 0)}`))),
      h('div', { class: 'fig' }, h('div', { class: 'k' }, 'Case runs'), h('div', { class: 'v' }, String(s.total), h('small', {}, `${s.failed} failed, ${s.errors} errors`))),
      h('div', { class: 'fig' }, h('div', { class: 'k' }, 'Flaky cases'), h('div', { class: 'v' }, String((s.flakyCases || []).length))),
      h('div', { class: 'fig' }, h('div', { class: 'k' }, 'Security events'), h('div', { class: 'v' }, String(s.securityEvents))),
      h('div', { class: 'fig' }, h('div', { class: 'k' }, 'Mean latency'), h('div', { class: 'v' }, Math.round(s.meanLatencyMs) + '', h('small', {}, 'ms'))),
      h('div', { class: 'fig' }, h('div', { class: 'k' }, 'Cost'), h('div', { class: 'v' }, '$' + (s.totalCostUsd || 0).toFixed(4)))),
    h('h2', {}, 'Scorers'),
    h('table', {}, h('thead', {}, h('tr', {}, h('th', {}, 'Scorer'), h('th', {}, 'Mean'), h('th', { class: 'num' }, ''))),
      h('tbody', {}, Object.entries(s.scorerMeans || {}).map(([k, v]) => h('tr', {}, h('td', {}, k), h('td', {}, h('span', { class: 'bar' }, h('i', { style: null, 'data-w': v }))), h('td', { class: 'num' }, pct(v)))))),
    h('h2', {}, 'Cases'), h('div', { class: 'toolbar' }, toggle, download),
    h('table', {}, h('thead', {}, h('tr', {}, h('th', {}, 'Case'), h('th', {}, 'Trial'), h('th', {}, 'Outcome'), h('th', {}, 'Gate failed'), h('th', { class: 'num' }, 'Score'))), tbody));
  app.querySelectorAll('.bar > i').forEach(i => { i.style.width = (Number(i.dataset.w) * 100) + '%'; });
  fill();
}

function caseRows(r) {
  const detail = h('tr', { class: 'detail', hidden: true }, h('td', { colspan: 5 },
    h('div', { class: 'scores' }, Object.entries(r.scores || {}).flatMap(([k, sc]) => [
      h('strong', {}, k), h('span', { class: 'pill ' + (sc.label === 'pass' ? 'pass' : sc.label === 'fail' ? 'fail' : 'plain') }, sc.label + (sc.metadata && sc.metadata.advisory ? ' · advisory' : '')),
      h('span', {}, sc.reason || '')])),
    h('pre', {}, text(r.trace && r.trace.output)),
    r.trace && r.trace.toolCalls && r.trace.toolCalls.length ? h('pre', { class: 'muted' }, r.trace.toolCalls.map(c => `${c.decision.padEnd(8)} ${c.name} ${JSON.stringify(c.arguments)}`).join('\n')) : null));
  const row = h('tr', { class: 'click', onclick: () => { detail.hidden = !detail.hidden; } },
    h('td', { class: 'mono' }, r.caseId), h('td', {}, String(r.trial)), h('td', {}, pill(r.outcome === 'pass', 'pass', r.outcome)),
    h('td', {}, r.gateFailed || ''), h('td', { class: 'num' }, r.weightedScore.toFixed(2)));
  return [row, detail];
}

// ---- compare -------------------------------------------------------------------------------------
async function compareView(params) {
  const rows = await api('/experiments?limit=200');
  const opt = (sel) => rows.map(r => h('option', { value: r.id, selected: r.id === sel }, `${r.name} · ${r.id} · ${pct(r.passRate)}`));
  const b = h('select', { 'aria-label': 'Baseline' }, opt(params.get('b') || (rows[1] && rows[1].id)));
  const c = h('select', { 'aria-label': 'Current' }, opt(params.get('c') || (rows[0] && rows[0].id)));
  const out = h('div');
  const run = async () => {
    location.replace(`#/compare?b=${b.value}&c=${c.value}`);
    out.replaceChildren(h('p', { class: 'muted' }, 'Comparing…'));
    try {
      const r = await api(`/compare?baseline=${encodeURIComponent(b.value)}&current=${encodeURIComponent(c.value)}`);
      const label = String(r.attribution.label || '').toLowerCase();
      out.replaceChildren(...clean([
        h('p', { class: 'headline' }, r.headline),
        h('p', {}, r.alert ? h('span', { class: 'pill ' + (label === 'external' ? 'warn' : 'fail') }, label) : h('span', { class: 'pill plain' }, 'no significant change'), ' ',
          [...(r.attribution.internalChanges || []), ...(r.attribution.judgeChanges || []), ...(r.attribution.externalEvidence || [])].join('; ')),
        h('div', { class: 'split' },
          h('div', {}, h('h2', {}, `Regressed (${r.regressed.length})`), deltaTable(r.regressed)),
          h('div', {}, h('h2', {}, `Improved (${r.improved.length})`), deltaTable(r.improved))),
        h('h2', {}, 'Scorer changes'),
        h('table', {}, h('tbody', {}, Object.entries(r.scorerDeltas || {}).map(([k, v]) => h('tr', {}, h('td', {}, k), h('td', { class: 'num' }, (v > 0 ? '+' : '') + (v * 100).toFixed(1) + ' pts'))))),
        (r.dependencyDrift || []).some(d => d.changedResults > 0) ? h('div', {}, h('h2', {}, 'Tools whose results changed for identical calls'),
          h('table', {}, h('tbody', {}, r.dependencyDrift.filter(d => d.changedResults > 0).map(d => h('tr', {}, h('td', { class: 'mono' }, d.tool),
            h('td', { class: 'num' }, `${d.changedResults} of ${d.comparedCalls}`), h('td', { class: 'mono muted' }, (d.examples || [])[0] || '')))))) : null]));
    } catch (e) { out.replaceChildren(h('p', { class: 'error' }, e.message)); }
  };
  render(h('h1', {}, 'Compare runs'), h('p', { class: 'sub' }, 'Which cases changed, whether the change is significant, and whose change it was: yours, the judge’s, or the provider’s.'),
    h('div', { class: 'toolbar' }, 'Baseline', b, 'Current', c, h('button', { class: 'primary', onclick: run }, 'Compare')), out);
  if (rows.length >= 2) run();
}

function deltaTable(list) {
  if (!list.length) return h('p', { class: 'muted' }, 'None.');
  return h('table', {}, h('thead', {}, h('tr', {}, h('th', {}, 'Case'), h('th', { class: 'num' }, 'Before'), h('th', { class: 'num' }, 'After'))),
    h('tbody', {}, list.map(d => h('tr', { title: d.currentReason || '' }, h('td', { class: 'mono' }, d.caseId), h('td', { class: 'num' }, pct(d.baselineRate, 0)), h('td', { class: 'num' }, pct(d.currentRate, 0))))));
}

// ---- review --------------------------------------------------------------------------------------
async function reviewsView() {
  const items = await api('/reviews?limit=200');
  if (!items.length) return render(h('h1', {}, 'Review'), h('div', { class: 'empty' }, 'Nothing waiting. Queue judge verdicts with "aeval review enqueue".'));
  render(h('h1', {}, 'Review'), h('p', { class: 'sub' }, `${items.length} judge verdicts waiting. Your labels measure how far each judge can be trusted.`),
    h('table', {}, h('thead', {}, h('tr', {}, h('th', {}, 'Case'), h('th', {}, 'Scorer'), h('th', {}, 'Judge said'), h('th', {}, 'Why queued'))),
      h('tbody', {}, items.map(i => h('tr', { class: 'click', onclick: () => location.hash = '#/review/' + i.id },
        h('td', { class: 'mono' }, `${i.caseId} #${i.trial}`), h('td', {}, i.scorer), h('td', {}, pill(i.judgePass)), h('td', { class: 'muted' }, i.reason))))));
}

async function reviewItemView(id) {
  const d = await api('/reviews/' + encodeURIComponent(id));
  const i = d.item;
  const comment = h('textarea', { placeholder: 'What did the judge get right or wrong? (optional)', 'aria-label': 'Comment' });
  const send = (pass) => async () => {
    await api(`/reviews/${encodeURIComponent(id)}/label`, { method: 'PUT', body: { pass, comment: comment.value || null } });
    const next = (await api('/reviews?limit=1'))[0];
    location.hash = next ? '#/review/' + next.id : '#/reviews';
  };
  render(h('p', { class: 'muted' }, h('a', { href: '#/reviews' }, 'Review'), ' / ', i.caseId),
    h('h1', {}, `${i.caseId} · trial ${i.trial}`),
    h('p', { class: 'sub' }, `Scorer ${i.scorer}. The judge said `, pill(i.judgePass), `. Queued because: ${i.reason}.`),
    h('h2', {}, 'Judge reasoning'), h('p', {}, (d.judge && d.judge.reason) || 'No reasoning stored.'),
    h('h2', {}, 'Agent output'), h('pre', { class: 'detail' }, text(d.output)),
    d.toolCalls && d.toolCalls.length ? [h('h2', {}, 'Tool calls'), h('pre', { class: 'detail' }, d.toolCalls.map(c => `${c.decision.padEnd(8)} ${c.name} ${JSON.stringify(c.arguments)}`).join('\n'))] : null,
    d.endState ? [h('h2', {}, 'End state'), h('pre', { class: 'detail' }, text(d.endState))] : null,
    h('h2', {}, 'Your verdict'), comment,
    h('div', { class: 'toolbar' }, h('button', { class: 'good', onclick: send(true) }, 'Should pass'), h('button', { class: 'bad', onclick: send(false) }, 'Should fail'),
      h('span', { class: 'muted' }, (d.labels || []).length ? `${d.labels.length} earlier label(s)` : '')));
}

// ---- alerts, judges, usage -----------------------------------------------------------------------
async function alertsView() {
  const [alerts, schedules] = await Promise.all([api('/alerts?limit=100'), api('/schedules')]);
  render(h('h1', {}, 'Alerts'), h('p', { class: 'sub' }, 'Drift found by scheduled canaries, labelled by whose change caused it.'),
    alerts.length ? h('table', {}, h('thead', {}, h('tr', {}, h('th', {}, 'When'), h('th', {}, 'Cause'), h('th', {}, 'What changed'), h('th', {}, ''))),
      h('tbody', {}, alerts.map(a => h('tr', {}, h('td', { class: 'muted' }, when(a.created_at)),
        h('td', {}, h('span', { class: 'pill ' + (String(a.label).toLowerCase() === 'external' ? 'warn' : 'fail') }, String(a.label || '').toLowerCase())),
        h('td', {}, a.headline), h('td', {}, h('a', { href: `#/compare?b=${a.baseline_id}&c=${a.experiment_id}` }, 'Compare'))))))
      : h('div', { class: 'empty' }, 'No drift alerts.'),
    h('h2', {}, 'Scheduled canaries'),
    schedules.length ? h('table', {}, h('thead', {}, h('tr', {}, h('th', {}, 'Name'), h('th', {}, 'Cron'), h('th', {}, 'Baseline'), h('th', {}, 'Last run'), h('th', {}, ''))),
      h('tbody', {}, schedules.map(s => h('tr', {}, h('td', {}, s.name), h('td', { class: 'mono' }, s.cron), h('td', { class: 'mono' }, s.baseline), h('td', { class: 'muted' }, when(s.lastRunAt)),
        h('td', {}, s.enabled ? h('span', { class: 'pill plain' }, 'on') : h('span', { class: 'pill plain' }, 'off'))))))
      : h('div', { class: 'empty' }, 'No schedules. Add one with "aeval schedule add".'));
}

async function judgesView() {
  const cals = await api('/calibrations');
  const latest = new Map();
  for (const c of cals) if (!latest.has(c.judgeKey)) latest.set(c.judgeKey, c);
  render(h('h1', {}, 'Judges'), h('p', { class: 'sub' }, 'How often each LLM judge agrees with your reviewers (Cohen’s kappa). A judge below 0.70, or never measured, reports but does not gate.'),
    latest.size ? h('table', {}, h('thead', {}, h('tr', {}, h('th', {}, 'Judge'), h('th', { class: 'num' }, 'Labels'), h('th', { class: 'num' }, 'Agreement'), h('th', { class: 'num' }, 'Kappa'), h('th', {}, 'Status'), h('th', {}, 'Measured'))),
      h('tbody', {}, [...latest.values()].map(c => h('tr', {}, h('td', { class: 'mono' }, c.judgeKey), h('td', { class: 'num' }, String(c.n)), h('td', { class: 'num' }, pct(c.accuracy)),
        h('td', { class: 'num' }, c.kappa.toFixed(2)), h('td', {}, pill(c.canGate, 'gates', 'advisory')), h('td', { class: 'muted' }, `${c.kind}, ${when(c.createdAt)}`)))))
      : h('div', { class: 'empty' }, 'No judge has been calibrated. Label review items, then run "aeval calibrate".'));
}

async function usageView() {
  const u = await api('/usage?days=30');
  render(h('h1', {}, 'Usage'), h('p', { class: 'sub' }, `Daily limits: ${u.limits.caseRunsPerDay || 'none'} case runs, ${u.limits.costUsdPerDay ? '$' + u.limits.costUsdPerDay : 'no'} cost cap.`),
    u.days.length ? h('table', {}, h('thead', {}, h('tr', {}, h('th', {}, 'Day'), h('th', { class: 'num' }, 'Runs'), h('th', { class: 'num' }, 'Case runs'), h('th', { class: 'num' }, 'Input tokens'), h('th', { class: 'num' }, 'Output tokens'), h('th', { class: 'num' }, 'Cost'))),
      h('tbody', {}, u.days.map(d => h('tr', {}, h('td', {}, d.usageDay), h('td', { class: 'num' }, String(d.runs)), h('td', { class: 'num' }, String(d.caseRuns)),
        h('td', { class: 'num' }, d.inputTokens.toLocaleString()), h('td', { class: 'num' }, d.outputTokens.toLocaleString()), h('td', { class: 'num' }, '$' + d.costUsd.toFixed(4))))))
      : h('div', { class: 'empty' }, 'No usage in the last 30 days.'));
}

// ---- router --------------------------------------------------------------------------------------
async function route() {
  if (!me && !(await whoami())) return loginView();
  const [path, query] = location.hash.slice(1).split('?');
  const params = new URLSearchParams(query || '');
  const parts = (path || '/').split('/').filter(Boolean);
  const section = { exp: 'runs', review: 'reviews' }[parts[0]] || parts[0] || 'runs';
  document.querySelectorAll('[data-nav]').forEach(a => { if (a.dataset.nav === section) a.setAttribute('aria-current', 'page'); else a.removeAttribute('aria-current'); });
  try {
    switch (parts[0]) {
      case undefined: return await runsView();
      case 'exp': return await experimentView(parts[1]);
      case 'compare': return await compareView(params);
      case 'reviews': return await reviewsView();
      case 'review': return await reviewItemView(parts[1]);
      case 'alerts': return await alertsView();
      case 'judges': return await judgesView();
      case 'usage': return await usageView();
      default: render(h('div', { class: 'empty' }, 'Page not found.'));
    }
  } catch (e) { fail(e); }
}
window.addEventListener('hashchange', route);
route();
