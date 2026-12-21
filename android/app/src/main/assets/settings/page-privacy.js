// Privacy & activity: 24-hour totals per app, then the call log. Opened scoped to one app from its detail page.
import { html, repeat } from '/_barebone/v1/dom.js';
import { request } from './client.js';
import { notice, enc, group, link, note, page, plain, section, when } from './ui.js';

function summaryRow(s) {
  const href = s.appId ? `#/privacy?app=${enc(s.appId)}` : '#/privacy';
  return link({ title: s.appName, sub: `${s.count} call${s.count === 1 ? '' : 's'}`, href });
}

function entryRow(e) {
  const sub = [e.method, e.detail, e.result].filter(Boolean).join(' · ');
  return plain({ title: `${e.appName} · ${e.capability}`, sub, end: html`<span class="bb-caption">${when(e.at)}</span>` });
}

export async function view(_m, q) {
  const app = q.get('app') || '';
  const log = await request('log.list', app ? { id: app, limit: 200 } : { limit: 200 });
  const name = log.entries[0]?.appName || log.summary[0]?.appName || 'App';
  const title = app ? `${name} activity` : 'Privacy & activity';
  const summary = app ? null : section('Last 24 hours', log.summary.length
    ? group(repeat(log.summary, (s) => s.appId, summaryRow))
    : note('No calls in the last 24 hours.'));
  const entries = section('Recent calls', log.entries.length
    ? group(repeat(log.entries, (e, i) => i, entryRow))
    : note('Nothing logged yet.'));
  return {
    title,
    back: true,
    body: page(title, html`${log.gmsNote ? notice('info', 'info', log.gmsNote) : null}${summary}${entries}`),
  };
}
