// Message channel to the native host. Replies and events come back through the page's onmessage handler.
// Outside the app (no window.bbSettings) the page talks to an in-memory mock so it can be previewed in a desktop browser.
import { createMock } from './mock.js';

const pending = new Map();
const listeners = new Set();
let nextId = 1;

const native = self.bbSettings;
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
  if (msg.event === 'changed') {
    for (const fn of listeners) fn(msg.topic);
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

/** Subscribes to live changes; fn receives the topic: config, apps, grants, agent or log. */
export function onChanged(fn) {
  listeners.add(fn);
  return () => listeners.delete(fn);
}
