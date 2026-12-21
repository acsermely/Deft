// Hash router: maps #/route?query to a page, paints it into <main>, and keeps the top bar in step.
import { render } from '/_barebone/v1/dom.js';
import { request, onChanged } from './client.js';
import { notice, page, setRefresh } from './ui.js';
import * as top from './page-top.js';
import * as apps from './page-apps.js';
import * as look from './page-look.js';
import * as system from './page-system.js';
import * as agent from './page-agent.js';
import * as privacy from './page-privacy.js';

const dec = (s) => decodeURIComponent(s);
const ROUTES = [
  [/^$/, top.view],
  [/^apps$/, apps.list],
  [/^apps\/p\/([^/]+)$/, (m) => apps.detail({ slug: dec(m[1]) })],
  [/^apps\/([^/]+)$/, (m) => apps.detail({ id: dec(m[1]) })],
  [/^appearance$/, look.appearance],
  [/^home$/, look.home],
  [/^defaults$/, system.defaults],
  [/^agent$/, agent.view],
  [/^privacy$/, privacy.view],
  [/^storage$/, system.storage],
  [/^advanced$/, system.advanced],
  [/^advanced\/toml$/, system.toml],
  [/^about$/, system.about],
];

const main = document.getElementById('main');
const bar = document.getElementById('bar');
const barTitle = document.getElementById('bar-title');
let seq = 0;
let last = null;
let visits = 0;
let parent = '';

function parse() {
  const raw = location.hash.replace(/^#\/?/, '');
  const i = raw.indexOf('?');
  const path = (i < 0 ? raw : raw.slice(0, i)).replace(/\/+$/, '');
  return { path, query: new URLSearchParams(i < 0 ? '' : raw.slice(i + 1)) };
}

/** The page one level up, used by the back arrow when there is no in-app history to return to. */
function parentOf(path, query) {
  if (path === '') return null;
  if (path === 'privacy' && query.get('app')) return `apps/${encodeURIComponent(query.get('app'))}`;
  if (path.startsWith('apps/')) return 'apps';
  if (path === 'advanced/toml') return 'advanced';
  return '';
}

function highlight(key) {
  if (!key) return;
  const el = main.querySelector(`[data-key="${CSS.escape(key)}"]`);
  if (!el) return;
  el.classList.add('set-hl');
  el.scrollIntoView?.({ block: 'center' });
}

async function paint() {
  const n = ++seq;
  const { path, query } = parse();
  const hit = ROUTES.find(([re]) => re.test(path)) || ROUTES[0];
  const m = path.match(hit[0]) || [];
  const changed = path !== last;
  last = path;
  parent = parentOf(path, query) ?? '';
  let out;
  try {
    out = await hit[1](m, query);
  } catch (e) {
    out = { title: 'Settings', back: path !== '', body: page('Settings', notice('error', 'circle-alert', e.message || 'Could not load this page')) };
  }
  if (n !== seq) return;
  bar.hidden = path === '';
  barTitle.textContent = out.title;
  document.title = out.title;
  render(main, out.body);
  if (changed) main.scrollTop = 0;
  out.after?.(main);
  highlight(query.get('hl'));
}

function goBack() {
  if (visits > 1) history.back();
  else location.hash = `#/${parent}`;
}

/** Starts the page: asks the host for state first (it sends nothing until the page speaks), then paints. */
export function start() {
  setRefresh(paint);
  onChanged(() => { if (!location.hash.startsWith('#/advanced/toml')) paint(); });
  addEventListener('hashchange', () => { visits += 1; paint(); });
  document.getElementById('back').addEventListener('click', goBack);
  request('state.get').catch(() => undefined).then(paint);
}
