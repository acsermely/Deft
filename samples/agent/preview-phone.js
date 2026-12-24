// The pure parts of Preview's sample phone (sandbox.js, view-preview.js): what the frame may ask of the Agent, the Bluetooth
// methods a Preview may really call, the caption under the header, the one-at-a-time queue of outcome dialogs, and the
// real Bluetooth session that is cleaned up when the Preview closes. No bridge or DOM here, so preview-phone.test.js checks it.
// Everything the frame sends is written by the app, so it is checked for type and length before anything uses it.

export const CHOICE_TITLE_MAX = 100;
export const CHOICE_DETAIL_MAX = 500;
export const CHOICE_OPTIONS_MAX = 4;
export const CHOICE_LABEL_MAX = 60;
const ID_MAX = 64;

// The Bluetooth LE methods a Preview may call on the real device: the bridge's own names, nothing else.
export const REAL_METHODS = Object.freeze([
  'ble.state', 'ble.scanStart', 'ble.scanStop', 'ble.connect', 'ble.disconnect', 'ble.discover', 'ble.services',
  'ble.read', 'ble.write', 'ble.readDescriptor', 'ble.writeDescriptor', 'ble.notifyStart', 'ble.notifyStop', 'ble.readRssi',
]);
// The events the Agent forwards to the frame while a Preview is open.
export const REAL_EVENTS = Object.freeze(['ble.scanResult', 'ble.connection', 'ble.characteristic', 'ble.mtu', 'ble.adapter']);

const str = (v, n) => (typeof v === 'string' ? v.slice(0, n) : '');
const okId = (v) => typeof v === 'string' && v.length > 0 && v.length <= ID_MAX;

/**
 * A `choose` message from the frame, checked: { id, title, detail, options: [{ id, label }] }, or null when it is not one.
 * Malformed options are dropped. More than four keep the first three and the last one, because the last is the
 * cancel-like one that closing the dialog answers.
 */
export function checkChoose(m) {
  if (!m || m.type !== 'choose' || !okId(m.id)) return null;
  const title = str(m.title, CHOICE_TITLE_MAX).trim();
  if (!title) return null;
  const seen = new Set();
  let options = (Array.isArray(m.options) ? m.options : []).flatMap((o) => {
    if (!o || typeof o !== 'object' || !okId(o.id) || seen.has(o.id)) return [];
    const label = str(o.label, CHOICE_LABEL_MAX).trim();
    if (!label) return [];
    seen.add(o.id);
    return [{ id: o.id, label }];
  });
  if (options.length > CHOICE_OPTIONS_MAX) options = [...options.slice(0, CHOICE_OPTIONS_MAX - 1), options[options.length - 1]];
  if (!options.length) return null;
  return { id: m.id, title, detail: str(m.detail, CHOICE_DETAIL_MAX), options };
}

/** A `real` message from the frame, checked: { id, method, args }, or null. Only REAL_METHODS get through. */
export function checkReal(m) {
  if (!m || m.type !== 'real' || !okId(m.id) || !REAL_METHODS.includes(m.method)) return null;
  const args = m.args === undefined ? {} : m.args;
  if (!args || typeof args !== 'object' || Array.isArray(args)) return null;
  return { id: m.id, method: m.method, args };
}

/**
 * What to send back for one frame message, or null. Only a Preview (`preview`) answers `choose` and `real`: a check ignores
 * them. `choose(choice)` resolves the option the user picked (null when the dialog went away); `phone` is the realPhone of
 * this Preview, or null when no real device is answered.
 */
export async function answerFrame(m, { preview, choose, phone }) {
  if (!preview || !m) return null;
  if (m.type === 'choose') {
    const c = checkChoose(m);
    if (!c || !choose) return null;
    const option = await choose(c);
    return option ? { type: 'chosen', id: c.id, option } : null;
  }
  if (m.type === 'real') {
    const r = checkReal(m);
    // A call that may not run for real is refused, not left without an answer: the app would wait for ever.
    if (!r || !phone) return okId(m.id) ? { type: 'real-result', id: m.id, ok: false, error: { code: 'unavailable', name: 'UnavailableError', message: `${str(m.method, 80)} does not run in the preview` } } : null;
    const reply = await phone.answer(r);
    return reply ? { type: 'real-result', id: r.id, ...reply } : null;
  }
  return null;
}

/**
 * The prefixes the frame may answer for real: ['ble.'] only when this Preview's app declares ble.central, the bridge is
 * there and can answer ble.state, and the Agent's own ble.central is granted or can still be asked for. Otherwise none,
 * and the frame uses its sample devices. `agentState` is the state of ble.central in capabilities().
 */
export function realPrefixes({ declaresBle, bridge, supportsBleState, agentState }) {
  const usable = agentState === 'granted' || agentState === 'prompt';
  return declaresBle && bridge && supportsBleState && usable ? ['ble.'] : [];
}

/**
 * The line under the Preview's header, or '' when the app declares no capability. The Bluetooth part says whether the
 * devices are real; it is left out when the app does not use Bluetooth at all.
 */
export function previewCaption({ capabilities, bluetooth, real }) {
  if (!capabilities) return '';
  let text = 'Sample data: nothing is really sent, called or paid.';
  if (real) text += ' Bluetooth is real.';
  else if (bluetooth) text += ' Bluetooth devices are samples.';
  return text;
}

/**
 * Shows one outcome dialog at a time, in the order they were asked. `show(choice, answer)` opens the dialog; calling
 * answer(option) closes it and shows the next. close() drops the open and waiting questions: they resolve null, and
 * nothing is sent back to the frame.
 */
export function choiceQueue(show) {
  const waiting = [];
  let current = null;
  let closed = false;
  const next = () => {
    if (current || closed || !waiting.length) return;
    const mine = waiting.shift();
    current = mine;
    show(mine.choice, (option) => {
      if (current !== mine) return; // answered once; a closed or replaced dialog answers nothing
      current = null;
      mine.resolve(option);
      next();
    });
  };
  return {
    ask(choice) {
      return new Promise((resolve) => {
        if (closed) { resolve(null); return; }
        waiting.push({ choice, resolve });
        next();
      });
    },
    close() {
      closed = true;
      const open = current;
      current = null;
      for (const w of waiting.splice(0)) w.resolve(null);
      open?.resolve(null);
    },
  };
}

/**
 * The real Bluetooth side of one Preview. `send` and `on` are the bridge's (send is its call); `forward` posts a message to the frame. It answers
 * one checked `real` request at a time as it comes ({ ok, value } or { ok: false, error }), forwards the ble events, and
 * close() undoes what it did: the subscriptions, the scan, and every device it connected. After close nothing is sent
 * and a late answer goes nowhere; a connect that finishes after close is disconnected at once.
 */
export function realPhone({ send, on, forward }) {
  let closed = false;
  const devices = new Set();
  const quiet = (run) => { Promise.resolve().then(run).catch(() => { /* already gone: nothing to undo */ }); };
  const offs = REAL_EVENTS.map((name) => on(name, (payload) => { if (!closed) forward({ type: 'real-event', name, payload }); }));
  return {
    async answer(req) {
      if (closed) return null;
      const { method, args } = req;
      try {
        const value = await send(method, args);
        if (method === 'ble.connect' && typeof args.deviceId === 'string') {
          if (closed) quiet(() => send('ble.disconnect', { deviceId: args.deviceId }));
          else devices.add(args.deviceId);
        }
        if (method === 'ble.disconnect' && typeof args.deviceId === 'string') devices.delete(args.deviceId);
        return closed ? null : { ok: true, value };
      } catch (e) {
        if (closed) return null;
        return { ok: false, error: { code: str(e?.code, 80), name: str(e?.name, 80), message: str(e?.message, 300) } };
      }
    },
    close() {
      if (closed) return;
      closed = true;
      for (const off of offs) if (typeof off === 'function') off();
      quiet(() => send('ble.scanStop', {}));
      for (const deviceId of devices) quiet(() => send('ble.disconnect', { deviceId }));
      devices.clear();
    },
  };
}
