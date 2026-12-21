// Message channel to the native host (the bbAgent channel). Replies come back through onmessage; the host also pushes events.
// Outside the app (no self.bbAgent) the page talks to an in-memory mock so it can be previewed in a desktop browser.
import { createMock } from './mock.js';

const pending = new Map();
const listeners = new Set();
let nextId = 1;

const native = self.bbAgent;
/** True when the page runs without the native host (desktop preview). */
export const isMock = !native;
const transport = native || createMock();

function parse(text) {
  try {
    return JSON.parse(text);
  } catch (e) {
    return { event: 'invalid', error: String(e) };
  }
}

function receive(text) {
  const msg = parse(text);
  if (msg.event) {
    for (const fn of listeners) fn(msg);
    return;
  }
  const p = pending.get(msg.id);
  if (!p) return;
  pending.delete(msg.id);
  if (msg.ok) p.resolve(msg.result);
  else p.reject(Object.assign(new Error(msg.error?.message || 'That did not work'), { code: msg.error?.code || 'failed' }));
}

transport.onmessage = (e) => receive(e.data);

/** Calls a native method. Resolves with the result, rejects with an Error carrying code and message. */
export function request(method, params = {}) {
  const id = nextId++;
  return new Promise((resolve, reject) => {
    pending.set(id, { resolve, reject });
    transport.postMessage(JSON.stringify({ id, method, params }));
  });
}

/** Subscribes to pushed events ({event, data}); returns an unsubscribe function. */
export function onEvent(fn) {
  listeners.add(fn);
  return () => listeners.delete(fn);
}
