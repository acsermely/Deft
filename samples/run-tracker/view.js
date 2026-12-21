// Run Tracker view: the live numbers, the route, and the finished runs. Text is set as template values only.
import { html, render, repeat } from '/_barebone/v1/dom.js';
import { layout, kmText, timeText, paceText } from './track.js';

const $ = (id) => document.getElementById(id);
const SVG = 'http://www.w3.org/2000/svg';
const when = (ms) => new Date(ms).toLocaleString(undefined, { weekday: 'short', month: 'short', day: 'numeric', hour: 'numeric', minute: '2-digit' });
const duration = (r) => r.endedAt - r.startedAt;
const drawn = new WeakMap();

function shape(name, attributes) {
  const node = document.createElementNS(SVG, name);
  for (const [k, v] of Object.entries(attributes)) node.setAttribute(k, v);
  return node;
}

// OpenStreetMap asks for this on every map made of its pictures.
function credit() {
  const node = shape('text', { class: 'credit', x: 294, y: 292, 'text-anchor': 'end' });
  node.textContent = '© OpenStreetMap contributors';
  return node;
}

/** Draws a route into an <svg>. With `tiles` the map pictures come from OpenStreetMap, else nothing leaves the phone. */
export function drawRoute(svg, points, tiles) {
  const key = `${points.length} ${points[points.length - 1]} ${tiles}`;
  if (drawn.get(svg) === key) return;
  drawn.set(svg, key);
  svg.toggleAttribute('data-map', tiles);
  const at = layout(points);
  if (!at) { svg.replaceChildren(); return; }
  svg.replaceChildren(
    ...(tiles ? at.tiles.map((t) => shape('image', { x: t.x, y: t.y, width: t.size, height: t.size, href: t.url })) : []),
    shape('polyline', { class: 'track', points: at.line }),
    shape('circle', { class: 'here', cx: at.here[0], cy: at.here[1], r: 5 }),
    ...(tiles ? [credit()] : []),
  );
}

export function showLive({ phase, run, note }, tiles) {
  const running = phase === 'running';
  const elapsed = running ? Date.now() - run.startedAt : 0;
  $('distance').setAttribute('value', kmText(run?.metres || 0));
  $('time').textContent = timeText(elapsed);
  $('pace').textContent = paceText(run?.metres || 0, elapsed);
  $('status').textContent = phase === 'starting' ? 'Starting' : !running ? 'Ready' : run.points.length ? 'Recording' : 'Waiting for GPS. It is quicker outdoors.';
  $('start').hidden = running;
  $('start').disabled = phase === 'starting';
  $('stop').hidden = !running;
  $('live').hidden = !running;
  $('note').hidden = !note;
  $('noteText').textContent = note;
  $('map').toggleAttribute('data-live', running);
  drawRoute($('map'), run?.points || [], tiles);
}

export function showRuns(runs, open) {
  $('past').hidden = !runs.length;
  $('hint').hidden = runs.length > 0;
  render($('runs'), html`${repeat(runs, (r) => r.startedAt, (r) => html`<button type="button" class="bb-cell" data-bb-press @click=${() => open(r)}><span class="bb-cell-body"><span class="bb-body bb-cell-title">${kmText(r.metres)} km</span><span class="bb-footnote bb-cell-sub">${when(r.startedAt)}</span></span><span class="bb-subhead bb-cell-value">${timeText(duration(r))}</span><bb-icon class="bb-chevron" name="chevron-right" aria-hidden="true"></bb-icon></button>`)}`);
}

export function showRun(r, tiles) {
  $('runTitle').textContent = when(r.startedAt);
  $('runDistance').textContent = `${kmText(r.metres)} km`;
  $('runTime').textContent = timeText(duration(r));
  $('runPace').textContent = paceText(r.metres, duration(r));
  drawRoute($('runMap'), r.points, tiles);
}
