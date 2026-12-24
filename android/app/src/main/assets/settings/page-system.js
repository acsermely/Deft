// Default apps & links, Storage & limits, Advanced (config files and resets), and About.
import { html, repeat, ref } from '/_barebone/v1/dom.js';
import { confirm, prompt, toast } from '/_barebone/v1/app.js';
import { request } from './client.js';
import { action, askNumber, bytes, dangerButton, group, link, note, page, plain, run, section, sure, toggle } from './ui.js';

export async function defaults() {
  const st = await request('state.get');
  const r = st.roles;
  const fallback = async () => {
    const v = await prompt('Fallback browser package', { value: st.links.fallbackBrowser, ok: 'Save' });
    if (v !== null) run('links.set', { fallbackBrowser: v.trim() }, { done: 'Saved' });
  };
  return {
    title: 'Default apps & links',
    back: true,
    body: page('Default apps & links', html`
      ${section('Launcher', group([
        action({ ico: 'house', title: 'Home app', sub: r.home ? 'This launcher opens from the Home button' : 'Another app opens from the Home button', value: 'Set up', key: 'home-app', onClick: () => run('open.setup') }),
        plain({ ico: 'globe', title: 'Browser', sub: r.browser ? 'This launcher is the default browser' : 'Not set to this launcher' }),
        action({ ico: 'layout-grid', title: 'Default apps', sub: 'Browser, text messages, phone and more', key: 'default-apps', onClick: () => run('open.defaultApps') }),
      ]))}
      ${section('Links', group([
        toggle({ ico: 'external-link', title: 'Open links in Custom Tabs', sub: 'Keeps web links inside a browser tab', key: 'custom-tabs', on: st.links.customTabs, change: (on) => run('links.set', { customTabs: on }) }),
        action({ ico: 'link', title: 'Fallback browser', sub: 'Used when no default browser is set', value: st.links.fallbackBrowser || 'Android default', key: 'fallback-browser', onClick: fallback }),
      ]))}`),
  };
}

function limit(key, title, sub, value, unit, label, shown) {
  return action({
    title,
    sub,
    value: shown,
    key,
    onClick: async () => {
      const n = await askNumber(`${title} in ${label}`, Math.round(value / unit));
      if (n !== null) run('limits.set', { [key]: n * unit }, { done: 'Saved' });
    },
  });
}

export async function storage() {
  const st = await request('state.get');
  const L = st.limits;
  return {
    title: 'Storage & limits',
    back: true,
    body: page('Storage & limits', html`
      ${section('Limits for apps', group([
        limit('maxTextBytes', 'Text file size', 'Largest text file an app can save', L.maxTextBytes, 1024, 'KB', bytes(L.maxTextBytes)),
        limit('maxBinaryBytes', 'Binary file size', 'Largest image, audio or other binary file', L.maxBinaryBytes, 1048576, 'MB', bytes(L.maxBinaryBytes)),
        limit('maxFiles', 'Files per app', 'Most files an app can keep', L.maxFiles, 1, 'files', `${L.maxFiles}`),
        limit('maxPackageBytes', 'App size', 'Largest total size of one app', L.maxPackageBytes, 1048576, 'MB', bytes(L.maxPackageBytes)),
      ]))}
      ${section('Folders', group([plain({ title: 'Shared folders', sub: 'Apps can save to a folder you can see in Files', end: html`<span class="bb-subhead">${st.sharedFolders ? 'Allowed' : 'Off'}</span>` })]))}
      ${section('Note', note('Limits apply to apps the agent writes and to new saves. Existing files are not changed.'))}`),
  };
}

export async function advanced() {
  const files = await request('config.files');
  return {
    title: 'Advanced',
    back: true,
    body: page('Advanced', html`
      ${section('Configuration', group([
        link({ ico: 'file-text', title: 'Edit config files', sub: 'Raw TOML for every settings file', key: 'config-files', href: '#/advanced/toml' }),
        action({ ico: 'cpu', title: 'Reset device tier probe', sub: 'Measure this phone again', key: 'probe', onClick: () => run('device.resetTier', {}, { done: 'Probe reset' }) }),
      ]))}
      ${section('Reset a file', group(repeat(files, (f) => f, (f) => action({
        ico: 'refresh-cw',
        title: `Reset ${f}`,
        sub: 'Back to the defaults. A backup is kept.',
        key: 'reset',
        onClick: () => sure(`Reset ${f} to its defaults? The current file is backed up first.`, { destructive: true, ok: 'Reset' }, () => run('config.reset', { file: f }, { done: 'Reset' })),
      }))))}
      ${section('Everything', group([plain({
        ico: 'trash-2',
        title: 'Reset all settings',
        sub: 'Every settings file goes back to the defaults',
        end: dangerButton('Reset all', 'trash-2', () => sure('Reset all settings files to the defaults? Each file is backed up first.', { destructive: true, ok: 'Reset all' }, () => run('config.reset', {}, { done: 'Settings reset' }))),
      })]))}`),
  };
}

export async function toml(_m, q) {
  const files = await request('config.files');
  const wanted = q.get('file');
  const path = wanted && files.includes(wanted) ? wanted : files[0];
  const text = await request('config.read', { path });
  const box = ref();
  const switchFile = async (e) => {
    const next = e.target.value;
    if (box.current.value !== text && !(await confirm('Discard unsaved changes?', { destructive: true, ok: 'Discard' }))) {
      e.target.value = path;
      return;
    }
    location.hash = `#/advanced/toml?file=${encodeURIComponent(next)}`;
  };
  return {
    title: 'Config files',
    back: true,
    body: page('Config files', html`
      <div class="set-pad"><select class="bb-select" aria-label="Config file" @change=${switchFile}>${repeat(files, (f) => f, (f) => html`<option value=${f} ?selected=${f === path}>${f}</option>`)}</select></div>
      <div class="set-pad"><textarea class="bb-textarea bb-mono" rows="20" spellcheck="false" aria-label=${path} ref=${box} .value=${text}></textarea></div>
      <div class="set-pad"><p class="bb-footnote">Low-level knobs such as dock_radius and agent_snap are only editable here. Wrong values can break the launcher.</p></div>
      <div class="bb-cluster set-pad"><button class="bb-btn" data-primary type="button" @click=${() => run('config.write', { path, body: box.current.value }, { done: 'Saved' })}>Save</button></div>`),
  };
}

// Downloads, then Android's own screen asks. A yes there ends Barebone, so there is no "done" to show.
async function installUpdate() {
  toast('Downloading the update…');
  await run('update.install');
}

async function checkUpdate() {
  const found = await run('update.check');
  if (found && !found.version) toast('Barebone is up to date', { tone: 'success' });
}

function updateRow({ version }) {
  return version
    ? action({ ico: 'refresh-cw', title: `Update to ${version}`, sub: 'Downloads it, then Android asks to install it', key: 'update', onClick: installUpdate })
    : action({ ico: 'refresh-cw', title: 'Check for updates', sub: 'Barebone also looks once a day', key: 'update', onClick: checkUpdate });
}

export async function about() {
  const st = await request('state.get');
  return {
    title: 'About',
    back: true,
    body: page('About', html`
      ${group([
        plain({ title: 'Version', key: 'version', end: html`<span class="bb-subhead">${st.version}</span>` }),
        plain({ title: 'Build', sub: st.debug ? 'Debug build' : 'Release build' }),
        ...(st.update.supported ? [updateRow(st.update)] : []),
      ])}
      ${section('About', note('Barebone turns websites and agent-made apps into first-class apps on Android.'))}`),
  };
}
