// Apps & permissions: the app list and one app's page (permissions, special access, background, files, danger zone).
import { html, repeat } from '/_barebone/v1/dom.js';
import { toast } from '/_barebone/v1/app.js';
import { request } from './client.js';
import { action, dangerButton, empty, enc, group, host, icon, link, note, page, plain, section, softButton, sure, toggle, run, notice, when } from './ui.js';

const kindIcon = (a) => (a.kind === 'mine' ? 'sparkles' : 'globe');

function appRow(a) {
  const href = a.id ? `#/apps/${enc(a.id)}` : `#/apps/p/${enc(a.slug)}`;
  const n = a.grantCount;
  const where = a.id ? host(a.origin) : 'Local project';
  const sub = [where, n ? `${n} permission${n === 1 ? '' : 's'}` : 'No permissions'].join(' · ');
  return link({ title: a.name, sub, href, ico: a.icon ? '' : kindIcon(a), img: a.icon || '' });
}

export async function list() {
  const apps = await request('apps.list');
  const mine = apps.filter((a) => a.kind === 'mine');
  const sites = apps.filter((a) => a.kind !== 'mine');
  const body = apps.length
    ? html`${mine.length ? section('My apps', group(repeat(mine, (a) => a.slug, appRow))) : null}${sites.length ? section('Installed websites', group(repeat(sites, (a) => a.origin, appRow))) : null}`
    : empty('layout-grid', 'No apps yet', 'Install a website or ask the agent to make one.');
  // Always here, even with no apps: the way to bring an app in from a file someone sent.
  const add = section('Add an app', group([action({ ico: 'folder', title: 'Install from file', sub: 'Open a .barebone app file', onClick: () => run('apps.installFile') })]));
  return { title: 'Apps & permissions', back: true, body: page('Apps & permissions', html`${body}${add}`) };
}

function header(a, who) {
  const big = a.icon
    ? html`<span class="set-big"><img alt="" src=${a.icon} /></span>`
    : html`<span class="set-big">${icon(kindIcon(a))}</span>`;
  return html`<article class="bb-card"><div class="bb-card-body set-head">${big}<div class="set-stack"><span class="bb-body">${a.id ? host(a.origin) : 'Local project'}</span><span class="bb-footnote">${a.kind === 'mine' ? 'Made with the agent' : 'Website'}</span></div></div>${a.insecure ? notice('warning', 'alert-triangle', 'This site is not secure (http).') : null}<div class="bb-card-actions"><button class="bb-btn" data-primary type="button" @click=${() => run('apps.open', who)}>Open</button></div></article>`;
}

function permissions(d, a) {
  if (!d.grants.length) return section('Permissions', note('This app asks for no permissions.'));
  return section('Permissions', group(repeat(d.grants, (g) => g.cap, (g) => toggle({
    title: g.title,
    sub: g.description,
    key: `grant-${g.cap}`,
    on: g.granted,
    change: (on) => run('apps.setGrant', { id: a.id, cap: g.cap, level: on ? 'WHILE_USING' : 'DENIED' }),
  }))));
}

function special(d, a) {
  if (!d.special.length) return null;
  return section('Special access', group(repeat(d.special, (s) => s.cap, (s) => [
    action({ title: s.title, sub: s.description, value: s.granted ? 'Granted' : 'Off', key: `special-${s.cap}`, onClick: () => run('apps.reviewSpecial', { id: a.id, cap: s.cap }) }),
    s.granted ? plain({ title: `Remove ${s.title.toLowerCase()}`, end: dangerButton('Remove', 'trash-2', () => run('apps.setGrant', { id: a.id, cap: s.cap, level: 'DENIED' }, { done: 'Access removed' })) }) : null,
  ])));
}

function background(d, a) {
  const b = d.background;
  if (!b || !b.declared) return null;
  return section('Background', group([
    toggle({ title: 'Run in background', sub: 'Runs at the times the app asks for', key: 'background', on: b.granted, change: (on) => run('apps.setGrant', { id: a.id, cap: 'background', level: on ? 'WHILE_USING' : 'DENIED' }) }),
    action({ title: 'Run now', sub: 'Runs the background job once', ico: 'play', key: 'run-now', onClick: () => run('apps.runBackground', { id: a.id }, { done: 'Ran in background' }) }),
    repeat(b.runs, (r) => r.at, (r) => plain({ title: when(r.at), sub: r.result })),
  ]));
}

function openWith(d, a) {
  return section('Opens without asking', d.openWith.length
    ? group(repeat(d.openWith, (o) => o.key, (o) => plain({
      title: o.label,
      end: softButton('Ask again', () => run('apps.forgetOpenWith', { id: a.id, key: o.key }, { done: 'It will ask again' })),
    })))
    : note('Nothing yet. Links this app opens after you choose "Always" are listed here.'));
}

function files(d, a) {
  if (!d.files) return null;
  const folder = d.files.folder;
  const sub = folder ? `Folder: ${folder}` : 'Saved to Downloads';
  return section('Files', group([plain({
    title: 'Files',
    sub,
    ico: 'folder',
    end: folder ? softButton('Clear', () => sure('Delete everything this app saved in its folder? This cannot be undone.', { destructive: true, ok: 'Delete files' }, () => run('apps.clearFolder', { id: a.id }, { done: 'Folder cleared' }))) : null,
  })]));
}

function cache(a) {
  if (!a.id || a.kind !== 'website') return null;
  return section('Cached files', group([plain({
    title: 'Cached files',
    sub: 'Frees the site\'s saved copies. Sign-in and data stay. An open page uses them until it reloads.',
    ico: 'refresh-cw',
    end: softButton('Clear', () => run('apps.clearCache', { id: a.id }, { done: 'Cached files cleared' })),
  })]));
}

function project(a) {
  if (!a.slug) return null;
  return section('Project', group([
    action({ ico: 'download', title: 'Export project', sub: 'Save a copy to Documents/barebone-export', onClick: async () => {
      const msg = await run('apps.exportProject', { slug: a.slug });
      if (msg) toast(String(msg), { tone: 'success' });
    } }),
    action({ ico: 'share-2', title: 'Share app', sub: 'Send a .barebone file to another device', onClick: () => run('apps.shareProject', { slug: a.slug }) }),
  ]));
}

function danger(a, debug) {
  const rows = [];
  if (a.id && a.kind === 'website') {
    rows.push(plain({ title: 'Remove from launcher', sub: 'The website stays online. Its permissions here are cleared.', end: dangerButton('Remove', 'trash-2', () => sure(`Remove ${a.name} from the launcher? Its permissions are cleared. The website itself is not deleted.`, { destructive: true, ok: 'Remove' }, () => run('apps.uninstall', { id: a.id }, { go: '#/apps' }))) }));
  }
  if (a.id && a.kind === 'mine') {
    rows.push(plain({ title: 'Uninstall', sub: 'Removes the app and its files from this phone', end: dangerButton('Uninstall', 'trash-2', () => sure(`Uninstall ${a.name}? Its files are deleted from this phone and cannot be recovered.`, { destructive: true, ok: 'Uninstall' }, () => run('apps.uninstall', { id: a.id }, { go: '#/apps' }))) }));
  }
  if (a.slug) {
    rows.push(plain({ title: 'Delete project', sub: 'Erases the project files. This cannot be undone.', end: dangerButton('Delete', 'trash-2', () => sure(`Delete project ${a.name}? Its files are erased and cannot be recovered.`, { destructive: true, ok: 'Delete project' }, () => run('apps.deleteProject', { slug: a.slug }, { go: '#/apps' }))) }));
  }
  if (debug && a.id) {
    rows.push(plain({ title: 'Reset permissions', sub: 'Debug builds only', end: softButton('Reset', () => sure('Reset every permission for this app?', { destructive: true, ok: 'Reset' }, () => run('apps.resetGrants', { id: a.id }, { done: 'Permissions reset' }))) }));
  }
  return rows.length ? section('Danger zone', group(rows)) : null;
}

export async function detail(p) {
  const [d, st] = await Promise.all([request('apps.detail', p), request('state.get')]);
  const a = d.app;
  return {
    title: a.name,
    back: true,
    body: page(a.name, html`${header(a, { ...(a.id ? { id: a.id } : { slug: a.slug }) })}${permissions(d, a)}${special(d, a)}${background(d, a)}${openWith(d, a)}${files(d, a)}${cache(a)}${a.id ? section('Activity', group([link({ ico: 'activity', title: 'Activity log', sub: 'Calls this app made in the last 24 hours', href: `#/privacy?app=${enc(a.id)}` })])) : null}${project(a)}${danger(a, st.debug)}`),
  };
}
