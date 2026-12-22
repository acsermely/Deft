// Store: lists the sample apps from ./catalog.json (generated at build time). Install is a plain barebone.dev install link, which the launcher routes to its install sheet.
// DEVICE-UNCHECKED (store): installed from store.app.acsermely.hu, tap Install on a sample: Barebone's install sheet opens (not Chrome or the barebone.dev page), names the app and its capabilities, and installing adds it to all apps and closes the sheet back onto the Store, whose button then reads Open and opens the app (apps.web asked once). Opened in an ordinary browser, Install goes to the barebone.dev install page.
import '/_barebone/v1/motion.js';
import { origin, installedOrigins } from './installed.js';

const $ = (id) => document.getElementById(id);
const el = (tag, className, text) => {
  const node = document.createElement(tag);
  if (className) node.className = className;
  if (text !== undefined) node.textContent = text;
  return node;
};
// Installed apps show Open: a plain link to the app's address, which the launcher opens as that app.
let installed = new Set();
const action = (app) => (installed.has(origin(app)) ? ['Open', app.url] : ['Install', app.install]);
const icon = (src, cls = 'store-icon') => Object.assign(el('img', cls), { alt: '', src, width: 44, height: 44 });

function openSheet(app) {
  $('sheetIcon').src = app.icon;
  $('sheetTitle').textContent = app.name;
  $('sheetId').textContent = app.url;
  $('sheetDesc').textContent = app.description;
  const caps = app.capabilities || [];
  $('sheetCaps').replaceChildren(...(caps.length
    ? caps.map((c) => el('li', 'bb-body', c.reason || c.id))
    : [el('li', 'bb-body', 'Needs no phone features.')]));
  [$('sheetInstall').textContent, $('sheetInstall').href] = action(app);
  $('sheet').showModal();
}

function row(app) {
  const item = el('div', 'bb-cell store-row');
  const main = Object.assign(el('button', 'store-main'), { type: 'button' });
  main.setAttribute('aria-label', app.name + ': details');
  main.addEventListener('click', () => openSheet(app));
  const body = el('span', 'bb-cell-body');
  body.append(el('span', 'bb-body bb-cell-title', app.name), el('span', 'bb-footnote bb-cell-sub', app.description));
  main.append(icon(app.icon), body);
  const [label, href] = action(app);
  const install = Object.assign(el('a', 'bb-btn', label), { href });
  install.setAttribute('aria-label', label + ' ' + app.name);
  item.append(main, install);
  return item;
}

function paint(apps) {
  $('list').replaceChildren(...apps.map(row));
  const empty = $('empty');
  empty.replaceChildren();
  if (apps.length) return;
  const box = el('div', 'bb-empty');
  const glyph = el('bb-icon');
  glyph.setAttribute('name', 'shopping-bag');
  glyph.setAttribute('aria-hidden', 'true');
  box.append(glyph, el('h2', 'bb-title3', 'No apps yet'), el('p', 'bb-subhead', 'The store has no sample apps to show.'));
  empty.append(box);
}

const asApps = (data) => (Array.isArray(data?.apps) ? data.apps : []).filter((a) => a?.name && a?.install);

const markInstalled = (apps) => installedOrigins(apps).then((found) => { if (found) { installed = found; paint(apps); } });


(async () => {
  $('loading').hidden = false;
  try {
    const res = await fetch('./catalog.json', { cache: 'no-cache' });
    if (!res.ok) throw new Error('HTTP ' + res.status);
    const apps = asApps(await res.json());
    $('loading').hidden = true;
    paint(apps);
    await markInstalled(apps);
    // `#<app id>` opens that app's details: the launcher's agent bar sends people without the Agent to `#agent`.
    const linked = () => {
      const app = apps.find((a) => a.id && a.id === location.hash.slice(1));
      if (!app) return;
      history.replaceState(history.state, '', location.pathname + location.search);
      if (!$('sheet').open) openSheet(app);
    };
    linked();
    addEventListener('hashchange', linked);
    // Back from the install sheet (or after removing an app), ask again.
    document.addEventListener('visibilitychange', () => document.hidden || markInstalled(apps));
  } catch {
    $('loading').hidden = true;
    $('err').hidden = false;
  }
})();
