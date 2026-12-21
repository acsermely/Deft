// Top level of Settings: a search field, the areas with live summaries, and search results.
import { html, repeat } from '/_barebone/v1/dom.js';
import { request } from './client.js';
import { accentName, action, bytes, group, link, note, page, refresh, run } from './ui.js';
import { SEARCH, matches } from './search.js';

const APPEARANCE = { auto: 'Auto', light: 'Light', dark: 'Dark' };
let query = '';

const onSearch = (e) => { query = e.target.value; refresh(); };

function results(q) {
  const hits = SEARCH.filter((e) => matches(e, q));
  if (!hits.length) return note(`No settings match "${q}".`);
  return group(repeat(hits, (e) => e.k, (e) => link({ title: e.t, sub: e.g, href: `#/${e.r}?hl=${e.k}` })));
}

export async function view() {
  const [st, apps, log] = await Promise.all([request('state.get'), request('apps.list'), request('log.list', { limit: 1 })]);
  const calls = log.summary.reduce((n, s) => n + s.count, 0);
  const model = st.agent.models.find((m) => m.id === st.agent.model)?.label || st.agent.model;
  const body = query.trim()
    ? results(query.trim())
    : html`${group([
      link({ ico: 'layout-grid', title: 'Apps & permissions', sub: `${apps.length} apps`, href: '#/apps' }),
      link({ ico: 'sun', title: 'Appearance', sub: `${accentName(st.theme)} · ${APPEARANCE[st.theme.appearance]}`, href: '#/appearance' }),
      link({ ico: 'house', title: 'Home & dock', sub: `Text ${Math.round(st.home.typeScale * 100)}% · ${st.home.recentsCount} recent apps`, href: '#/home' }),
      link({ ico: 'link', title: 'Default apps & links', sub: `Home ${st.roles.home ? 'set' : 'not set'} · Browser ${st.roles.browser ? 'set' : 'not set'}`, href: '#/defaults' }),
      link({ ico: 'sparkles', title: 'Agent', sub: st.agent.signedIn ? `Signed in · ${model}` : 'Not signed in', href: '#/agent' }),
      link({ ico: 'activity', title: 'Privacy & activity', sub: `${calls} calls today`, href: '#/privacy' }),
      link({ ico: 'gauge', title: 'Storage & limits', sub: `Text files up to ${bytes(st.limits.maxTextBytes)}`, href: '#/storage' }),
      link({ ico: 'cpu', title: 'Advanced', sub: 'Config files and reset', href: '#/advanced' }),
    ])}${group([
      action({ ico: 'settings', title: 'Android settings', sub: 'Opens the system settings', onClick: () => run('open.androidSettings') }),
      link({ ico: 'info', title: 'About', sub: `Version ${st.version}`, href: '#/about' }),
    ])}`;
  return {
    title: 'Settings',
    back: false,
    body: page('Settings', html`<div class="set-pad"><input id="search" class="bb-input" type="search" placeholder="Search settings" aria-label="Search settings" .value=${query} @input=${onSearch} /></div>${body}`),
  };
}
