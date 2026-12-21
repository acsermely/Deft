// Appearance and Home & dock: accent swatches, dark mode and display switches, text size, recents, dock wallpaper.
import { html, ref, repeat } from '/_barebone/v1/dom.js';
import { prompt, toast } from '/_barebone/v1/app.js';
import { request } from './client.js';
import { group, icon, page, plain, run, section, segmented, toggle } from './ui.js';

const APPEARANCE = [['auto', 'Auto'], ['light', 'Light'], ['dark', 'Dark']];
const HEX = /^#([0-9a-fA-F]{3}|[0-9a-fA-F]{6}|[0-9a-fA-F]{8})$/;

export async function appearance() {
  const t = (await request('state.get')).theme;
  const isOn = (p) => t.accent === p.name || t.accent === p.value;
  const swatches = html`<div class="set-swatches" data-key="accent" role="group" aria-label="Accent color">${repeat(t.presets, (p) => p.name, (p) => html`<button class="set-swatch" type="button" aria-label=${p.name} aria-pressed=${isOn(p) ? 'true' : 'false'} data-color=${p.value} @click=${() => run('theme.set', { accent: p.name })}></button>`)}</div>`;
  const wallpaper = html`<div class="set-pad"><button class="bb-chip" type="button" aria-pressed=${t.accent === t.wallpaperValue ? 'true' : 'false'} @click=${() => run('theme.set', { accent: t.wallpaperValue })}>Use wallpaper colours</button></div>`;
  return {
    title: 'Appearance',
    back: true,
    body: page('Appearance', html`
      ${section('Accent color', group([swatches, wallpaper]))}
      ${section('Theme', segmented('Appearance', APPEARANCE, t.appearance, (v) => run('theme.set', { appearance: v }), 'appearance'))}
      ${section('Display', group([
        toggle({ title: 'Reduce transparency', sub: 'Solid surfaces instead of blur', key: 'reduce-transparency', on: t.reduceTransparency, change: (on) => run('theme.reduceTransparency', { on }) }),
        toggle({ title: 'Monochrome icons', sub: 'Draw launcher icons in grey', key: 'monochrome', on: t.monochromeIcons, change: (on) => run('theme.monochromeIcons', { on }) }),
      ]))}`),
    after: (root) => {
      for (const el of root.querySelectorAll('[data-color]')) el.style.setProperty('--set-color', el.dataset.color);
    },
  };
}

export async function home() {
  const h = (await request('state.get')).home;
  const pct = Math.round(h.typeScale * 100);
  const out = ref();
  const size = html`<div class="bb-cell set-ctl" data-key="text-size"><span class="bb-cell-body"><span class="bb-body bb-cell-title">Text size</span></span><output class="bb-subhead bb-cell-value" ref=${out}>${pct}%</output><input class="bb-slider" type="range" min="80" max="140" step="5" aria-label="Text size" .value=${String(pct)} @input=${(e) => { out.current.textContent = `${e.target.value}%`; }} @change=${(e) => run('home.set', { typeScale: Number(e.target.value) / 100 })} /></div>`;
  const n = h.recentsCount;
  const recents = html`<div class="bb-cell" data-key="recents"><span class="bb-cell-body"><span class="bb-body bb-cell-title">Recent apps</span><span class="bb-footnote bb-cell-sub">Shown on the dock</span></span><div class="bb-stepper"><button type="button" aria-label="Show fewer recent apps" ?disabled=${n <= 0} @click=${() => run('home.set', { recentsCount: n - 1 })}>${icon('minus')}</button><output class="bb-tile-value">${n}</output><button type="button" aria-label="Show more recent apps" ?disabled=${n >= 8} @click=${() => run('home.set', { recentsCount: n + 1 })}>${icon('plus')}</button></div></div>`;
  const wall = h.wallpaper;
  const wallRow = plain({
    title: 'Wallpaper colour',
    sub: `Dock background ${wall}`,
    key: 'wallpaper',
    end: html`<span class="set-chip-color" aria-hidden="true" data-color=${wall}></span><button class="bb-btn bb-btn-soft" type="button" @click=${() => setWallpaper(wall)}>Change</button>`,
  });
  return {
    title: 'Home & dock',
    back: true,
    body: page('Home & dock', html`
      ${section('Text', group([size]))}
      ${section('Dock', group([
        recents,
        wallRow,
        toggle({ title: 'Search at the centre', sub: 'Move the search bar to the middle', key: 'search-center', on: h.searchCenter, change: (on) => run('home.set', { searchCenter: on }) }),
      ]))}
      `),
    after: (root) => {
      for (const el of root.querySelectorAll('[data-color]')) el.style.setProperty('--set-color', el.dataset.color);
    },
  };
}

async function setWallpaper(current) {
  const v = await prompt('Dock colour as hex', { value: current, ok: 'Save' });
  if (v === null) return;
  if (!HEX.test(v.trim())) {
    toast('Use a hex colour like #1b1d22', { tone: 'error' });
    return;
  }
  run('home.set', { wallpaper: v.trim() }, { done: 'Saved' });
}
