/**
 * Barebone JS client: the bridge protocol only (invoke, subscribe, ready, discovery, typed errors), with nothing
 * platform-specific in it. The host injects this at document start, followed by its own platform shims.
 * Do not <script src> it from a sample — that would double-install.
 */
(function (global) {
  if (global.barebone && global.barebone.__barebonePort) return;

  var READY_MS = 5000;

  // Every failure is an Error whose name is one of a fixed platform-neutral set and whose code is the detail.
  // The host sends the name; the codes the client raises itself are mapped here.
  var NAMES = { not_granted: 'NotAllowedError', bridge_not_ready: 'UnavailableError', unsupported: 'NotSupportedError' };

  function fail(code, message, name) {
    var err = new Error(message || code || 'bridge error');
    err.code = code || 'unsupported';
    err.name = name || NAMES[err.code] || 'OperationError';
    return err;
  }

  // Binary: an ArrayBuffer or typed array in the arguments travels as {"$bytes": base64}, and every such object in
  // a result or event comes back as a Uint8Array. Base64 is only the wire form; app code never sees it.
  var BYTES = '$bytes';

  function isBuffer(v) { return Object.prototype.toString.call(v) === '[object ArrayBuffer]'; }

  function bytesToWire(u) {
    var s = '';
    for (var i = 0; i < u.length; i += 0x8000) s += String.fromCharCode.apply(null, u.subarray(i, i + 0x8000));
    var out = {};
    out[BYTES] = global.btoa(s);
    return out;
  }

  function encodeArgs(v) {
    if (isBuffer(v)) return bytesToWire(new Uint8Array(v));
    if (ArrayBuffer.isView(v)) return bytesToWire(new Uint8Array(v.buffer, v.byteOffset, v.byteLength));
    if (Array.isArray(v)) return v.map(encodeArgs);
    if (v && typeof v === 'object') {
      var proto = Object.getPrototypeOf(v);
      if (proto !== Object.prototype && proto !== null) return v;
      var o = {};
      Object.keys(v).forEach(function (k) { o[k] = encodeArgs(v[k]); });
      return o;
    }
    return v;
  }

  function decodeValue(v) {
    if (Array.isArray(v)) return v.map(decodeValue);
    if (v && typeof v === 'object') {
      var keys = Object.keys(v);
      if (keys.length === 1 && keys[0] === BYTES && typeof v[BYTES] === 'string') {
        var s = global.atob(v[BYTES]);
        var u = new Uint8Array(s.length);
        for (var i = 0; i < s.length; i++) u[i] = s.charCodeAt(i);
        return u;
      }
      keys.forEach(function (k) { v[k] = decodeValue(v[k]); });
    }
    return v;
  }

  var port = global.jsBridge;
  if (!port || typeof port.postMessage !== 'function') return;

  var readyResolve;
  var ready = new Promise(function (res) { readyResolve = res; });
  var isReady = false;
  var allowed = new Set();
  // Methods a foreground call may send so the host can ask at the point of use (never decided or not a user denial).
  var askable = new Set();
  var caps = new Set();
  // What this build and platform offer, and the grant state of each capability (supports / capabilities).
  var build = { platform: '', capabilities: [], methods: [], events: [] };
  var known = new Set();
  var states = {};
  var pending = new Map();
  var queued = [];
  var handlers = new Map();
  var eventSubs = new Map();

  function send(obj) {
    port.postMessage(JSON.stringify(obj));
  }

  function flushQueue() {
    var batch = queued.slice();
    queued = [];
    batch.forEach(function (item) { item.go(); });
  }

  function whenReady(fn) {
    if (isReady) return fn();
    return new Promise(function (resolve, reject) {
      var timer = setTimeout(function () {
        reject(fail('bridge_not_ready', 'Bridge not ready'));
      }, READY_MS);
      queued.push({
        go: function () {
          clearTimeout(timer);
          try { resolve(fn()); } catch (e) { reject(e); }
        },
      });
    });
  }

  function onMessage(ev) {
    var raw = ev && ev.data;
    var msg = {};
    try { msg = typeof raw === 'string' ? JSON.parse(raw) : (raw || {}); } catch (e) { return; }
    if (msg.type === 'ready') {
      allowed = new Set(msg.allowed || []);
      askable = new Set(msg.askable || []);
      caps = new Set(msg.caps || []);
      states = msg.states || {};
      if (msg.build) {
        build = msg.build;
        known = new Set([].concat(build.capabilities || [], build.methods || [], build.events || []));
      }
      isReady = true;
      readyResolve();
      flushQueue();
      return;
    }
    if (msg.type === 'grants') {
      allowed = new Set(msg.allowed || []);
      askable = new Set(msg.askable || []);
      caps = new Set(msg.caps || []);
      states = msg.states || states;
      return;
    }
    if (msg.type === 'result') {
      var p = pending.get(msg.id);
      if (!p) return;
      pending.delete(msg.id);
      if (msg.ok) p.resolve(decodeValue(msg.value));
      else {
        var errBody = msg.error || {};
        p.reject(fail(errBody.code, errBody.message, errBody.name));
      }
      return;
    }
    if (msg.type === 'event') {
      var ids = eventSubs.get(msg.name);
      if (!ids) return;
      var payload = msg.payload;
      if (typeof payload === 'string') {
        try { payload = JSON.parse(payload); } catch (e) {}
      }
      payload = decodeValue(payload);
      ids.forEach(function (id) {
        var fn = handlers.get(id);
        if (fn) fn(payload);
      });
    }
  }

  if (typeof port.addEventListener === 'function') port.addEventListener('message', onMessage);
  else port.onmessage = onMessage;

  global.barebone = {
    __barebonePort: true,
    ready: ready,
    get allowed() { return allowed; },
    /** Capability ids granted now (strict). */
    get caps() { return caps; },
    get platform() { return build.platform; },
    /** Whether this build on this platform has a capability, method or event with this id. False before ready. */
    supports: function (id) { return known.has(String(id)); },
    /** The build's capabilities with their grant state: granted, prompt, denied or undeclared. */
    capabilities: function () {
      return ready.then(function () {
        return (build.capabilities || []).map(function (id) { return { id: id, state: states[id] || 'undeclared' }; });
      });
    },
    ping: function () {
      return whenReady(function () {
        return new Promise(function (resolve, reject) {
          var id = 'p-' + Math.random().toString(36).slice(2) + Date.now();
          pending.set(id, { resolve: resolve, reject: reject });
          send({ type: 'ping', v: 1, id: id });
        });
      });
    },
    invoke: function (method, args) {
      return whenReady(function () {
        if (allowed.size && !allowed.has(method) && !askable.has(method)) {
          return Promise.reject(fail('not_granted', 'Not granted'));
        }
        return new Promise(function (resolve, reject) {
          var id = 'r-' + Math.random().toString(36).slice(2) + Date.now();
          pending.set(id, { resolve: resolve, reject: reject });
          send({ type: 'invoke', v: 1, id: id, method: method, args: encodeArgs(args || {}) });
        });
      });
    },
    subscribe: function (event, handler) {
      var id = 's-' + Math.random().toString(36).slice(2);
      handlers.set(id, handler);
      var start = function () {
        var set = eventSubs.get(event) || new Set();
        set.add(id);
        eventSubs.set(event, set);
        send({ type: 'subscribe', v: 1, id: id, event: event });
      };
      if (isReady) start();
      else queued.push({ go: start });
      return function () {
        handlers.delete(id);
        var set = eventSubs.get(event);
        if (set) set.delete(id);
        send({ type: 'unsubscribe', v: 1, id: id, event: event });
      };
    },
  };

  send({ type: 'hello', v: 1 });
})(typeof window !== 'undefined' ? window : this);
