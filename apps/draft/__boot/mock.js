// The sample phone behind window.barebone in the draft frame. probe.js checks the arguments and hands each call here;
// this file answers it with invented data, kept in memory until the frame closes. The values follow what the real
// launcher's Kotlin modules answer (each area names its file), so an app built against Preview works on the phone:
// the same id types, enum words, units, sort orders, default limits, optional fields and error codes.
// Loads as a classic script with no DOM at load time, so bun can run it in tests (scripts/draft-mock.test.ts).
(() => {
  const root = typeof self !== 'undefined' ? self : globalThis;
  const NOT_HERE = 'does not run in the preview';
  // BridgeErrors name for each code (core/.../BridgeErrors, and docs/js-bridge/basics).
  const NAMES = {
    unsupported: 'NotSupportedError', not_granted: 'NotAllowedError', denied: 'NotAllowedError', os_permission_missing: 'NotAllowedError',
    role_missing: 'NotAllowedError', origin_mismatch: 'NotAllowedError', needs_foreground: 'NotAllowedError', unavailable: 'UnavailableError',
    in_use: 'UnavailableError', network_error: 'UnavailableError', bridge_not_ready: 'UnavailableError', invalid_args: 'InvalidArgumentError',
    cancelled: 'AbortError', failed: 'OperationError', rate_limited: 'OperationError',
  };
  const fail = (code, message) => Object.assign(new Error(message), { code, name: NAMES[code] || 'OperationError' });
  const invalid = (message) => fail('invalid_args', message);
  const copy = (v) => (v === undefined ? undefined : structuredClone(v));
  const clean = (o) => { for (const k of Object.keys(o)) if (o[k] === undefined) delete o[k]; return o; };
  const enc = new TextEncoder();
  const dec = new TextDecoder();
  const HOUR = 3600000;
  const DAY = 24 * HOUR;
  const ROOT = '/storage/emulated/0';
  // A 1x1 PNG for when there is no OffscreenCanvas to draw the sample pictures with.
  const PNG = Uint8Array.from(atob('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNkYAAAAAYAAjCB0C8AAAAASUVORK5CYII='), (c) => c.charCodeAt(0));
  /** A sample picture: a plain colour with the label on it, drawn when OffscreenCanvas exists. JPEG for thumbnails, PNG otherwise. */
  const picture = async (label, w = 320, h = 240, hue = 200, type = 'image/png') => {
    if (!root.OffscreenCanvas) return PNG.slice();
    const c = new root.OffscreenCanvas(w, h);
    const g = c.getContext('2d');
    g.fillStyle = `hsl(${hue} 55% 50%)`;
    g.fillRect(0, 0, w, h);
    g.fillStyle = '#fff';
    g.font = `${Math.round(h / 8)}px sans-serif`;
    g.textAlign = 'center';
    g.textBaseline = 'middle';
    g.fillText(label, w / 2, h / 2);
    return new Uint8Array(await (await c.convertToBlob({ type })).arrayBuffer());
  };
  const LETTERS = Array.from({ length: 26 }, (_, i) => String.fromCharCode(65 + i));
  const pad2 = (n) => String(n).padStart(2, '0');
  const dayStart = (t) => { const d = new Date(t); d.setHours(0, 0, 0, 0); return d.getTime(); };
  const utcMidnight = (t) => { const d = new Date(t); return Date.UTC(d.getFullYear(), d.getMonth(), d.getDate()); };
  const hex = (n) => Array.from(root.crypto.getRandomValues(new Uint8Array(n)), (b) => b.toString(16).padStart(2, '0')).join('');
  const uuid16 = (short) => `0000${short.toLowerCase()}-0000-1000-8000-00805f9b34fb`;
  /** A 4- or 8-character UUID is the Bluetooth base UUID; any form becomes the full lower-case 36 characters (BleJson.kt parseUuid). */
  const fullUuid = (raw) => {
    const s = String(raw).trim().toLowerCase();
    if (s.length === 4) return uuid16(s);
    if (s.length === 8) return `${s}-0000-1000-8000-00805f9b34fb`;
    if (/^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/.test(s)) return s;
    return null;
  };
  const mac = (raw) => String(raw ?? '').toUpperCase();
  const MAC_RE = /^[0-9A-F]{2}(:[0-9A-F]{2}){5}$/;

  /** The sample phone. opts: outcome, check, real, allowed, gated, capabilities, choose, callReal, now, later. */
  const make = (opts = {}) => {
    const now = opts.now || (() => Date.now());
    const later = opts.later || ((fn, ms) => setTimeout(fn, ms));
    const check = !!opts.check;
    const real = check ? [] : opts.real || [];
    const allowed = new Set(opts.allowed || []);
    const gated = new Set(opts.gated || []);
    // Capability ids the manifest declares. A capability with no bridge method (payments.request) is only here.
    const declared = (cap) => !opts.capabilities || opts.capabilities.includes(cap);
    const subs = new Map();
    const once = new Set();
    let queue = Promise.resolve();

    const emit = (name, payload) => {
      for (const cb of [...(subs.get(name) || [])]) {
        try { cb(copy(payload)); } catch (e) { root.console?.error?.(e); }
      }
    };
    /** `android.ble.*` belongs to the BLE family too (the real launcher gives it the same radio). */
    const norm = (m) => (m.startsWith('android.ble.') ? m.slice(8) : m);
    const realFor = (m) => real.some((p) => norm(m).startsWith(p));
    const first = (name, fn) => { if (!once.has(name)) { once.add(name); fn(); } };

    // Questions go to the user one after another; checks never ask and take the outcome the config names.
    const ask = (title, detail, labels) => {
      if (check) return Promise.resolve(opts.outcome === 'fail' ? 'fail' : 'succeed');
      const IDS = ['succeed', 'fail', 'cancel'];
      const options = labels.map((label, i) => ({ id: IDS[i], label }));
      const run = queue.then(() => opts.choose(title, detail, options));
      queue = run.then(() => {}, () => {});
      return run.then((id) => (IDS.includes(id) ? id : 'cancel'));
    };
    const denied = () => fail('denied', 'User denied this action');

    // ---- Contacts (ContactsModule.kt): ids are the Contacts._ID numbers as text, rows sorted by display name.
    const contacts = LETTERS.map((L, i) => ({
      id: String(i + 1),
      name: `Contact ${L}`,
      phones: i % 5 === 4 ? [] : [`+155501${pad2(i)}`],
      emails: i % 7 === 6 ? [] : [`${L.toLowerCase()}.contact@example.com`],
      org: i % 3 === 0 ? `Example Org ${(i % 4) + 1}` : '',
    }));
    let rawSeq = 1;
    const sortContacts = () => contacts.sort((a, b) => a.name.localeCompare(b.name));
    const contactsChanged = () => emit('contacts.changed', {});
    const findContact = (id) => {
      const c = contacts.find((x) => x.id === String(id));
      if (!c) throw invalid('not found');
      return c;
    };

    // ---- Calendar (CalendarModule.kt): calendar and event ids are numbers; instances sorted by start.
    const calendars = [
      { id: 1, name: 'Work', writable: true },
      { id: 2, name: 'Personal', writable: true },
      { id: 3, name: 'Holidays', writable: false },
    ];
    const events = [];
    let eventSeq = 1;
    const addEvent = (e) => { events.push({ eventId: eventSeq++, description: '', allDay: false, recurring: false, ...e }); };
    const seedCalendar = (t) => {
      const day = dayStart(t);
      const midnight = utcMidnight(t);
      addEvent({ calendarId: 1, title: 'Standup', dtStart: day - DAY + 9 * HOUR, dtEnd: day - DAY + 9.5 * HOUR, description: 'Yesterday' });
      addEvent({ calendarId: 1, title: 'Call the bank', dtStart: t - HOUR / 2, dtEnd: t + HOUR / 2 });
      addEvent({ calendarId: 1, title: 'Review draft', dtStart: t + 2 * HOUR, dtEnd: t + 3 * HOUR });
      addEvent({ calendarId: 2, title: 'Lunch with Contact B', dtStart: day + 12 * HOUR, dtEnd: day + 13 * HOUR });
      addEvent({ calendarId: 3, title: 'Public holiday', dtStart: midnight, dtEnd: midnight + DAY, allDay: true });
      addEvent({ calendarId: 1, title: 'Weekly sync', dtStart: day - 7 * DAY + 10 * HOUR, dtEnd: day - 7 * DAY + 11 * HOUR, recurring: true, every: 7 * DAY, description: 'Every week' });
      addEvent({ calendarId: 2, title: 'Gym', dtStart: day + 7 * HOUR, dtEnd: day + 8 * HOUR, recurring: true, every: DAY });
      addEvent({ calendarId: 1, title: 'Planning', dtStart: day + 3 * DAY + 14 * HOUR, dtEnd: day + 3 * DAY + 15 * HOUR });
      addEvent({ calendarId: 2, title: 'Dentist', dtStart: day + 6 * DAY + 11 * HOUR, dtEnd: day + 6 * DAY + 12 * HOUR });
      addEvent({ calendarId: 2, title: 'Trip to the coast', dtStart: utcMidnight(t + 10 * DAY), dtEnd: utcMidnight(t + 10 * DAY) + 3 * DAY, allDay: true });
      addEvent({ calendarId: 1, title: 'Workshop', dtStart: day + 5 * DAY + 13 * HOUR, dtEnd: day + 5 * DAY + 17 * HOUR });
      addEvent({ calendarId: 3, title: 'Birthday', dtStart: utcMidnight(t + 14 * DAY), dtEnd: utcMidnight(t + 14 * DAY) + DAY, allDay: true });
      addEvent({ calendarId: 1, title: 'Launch day', dtStart: day + 20 * DAY + 9 * HOUR, dtEnd: day + 20 * DAY + 10 * HOUR });
      addEvent({ calendarId: 2, title: 'Call Contact D', dtStart: day + 2 * DAY + 18 * HOUR, dtEnd: day + 2 * DAY + 18.5 * HOUR });
      addEvent({ calendarId: 1, title: 'Expense report', dtStart: day + 9 * DAY + 16 * HOUR, dtEnd: day + 9 * DAY + 17 * HOUR });
    };

    // ---- SMS (SmsModule.kt): ids are text, type is 1 (inbox) or 2 (sent), threads are the Android thread ids.
    const messages = [];
    let smsSeq = 1;
    const threadFor = (address) => {
      const hit = messages.find((m) => m.address === address);
      return hit ? hit.threadId : String(new Set(messages.map((m) => m.threadId)).size + 1);
    };
    const addMessage = (address, body, type, extra = {}) => {
      const m = { id: String(smsSeq++), address, body, date: now(), type, read: type === 2, threadId: threadFor(address), isMms: false, ...extra };
      messages.push(m);
      return m;
    };
    const seedSms = (t) => {
      const c = (i) => contacts[i].phones[0];
      const script = [
        [c(0), 'Are we still on for tonight?', 4 * HOUR, 1, true],
        [c(0), 'Yes, see you at seven.', 3.9 * HOUR, 2],
        [c(0), 'Bring the tickets please', 3 * HOUR, 1, true],
        [c(0), 'Done', 2 * HOUR, 2],
        [c(2), 'Package arrived at the office', 26 * HOUR, 1, false],
        [c(2), 'Thanks, I will pick it up', 25 * HOUR, 2],
        [c(2), 'Great, see you tomorrow', 24 * HOUR, 1, true],
        [c(7), 'Happy birthday!', 5 * DAY, 1, true],
        [c(7), 'Thank you so much', 5 * DAY - HOUR, 2],
        [c(7), 'Dinner next week?', 2 * DAY, 1, true],
        [c(7), 'Sure, Tuesday works', 2 * DAY - HOUR, 2],
        [c(7), 'Tuesday it is', 2 * DAY - 2 * HOUR, 1, true],
        [c(7), 'Locked in', 2 * DAY - 3 * HOUR, 2],
        [c(12), 'Can you call me back?', 8 * HOUR, 1, false],
        [c(12), 'Calling now', 7.9 * HOUR, 2],
        [c(12), 'Missed you, call later', 7 * HOUR, 1, true],
        ['+15550177', 'Your code is 4411. Do not share it.', 9 * HOUR, 1, false],
        ['+15550177', 'Reply STOP to unsubscribe', 8.5 * HOUR, 1, false],
        [c(17), 'Here is the photo from the trip', 12 * HOUR, 1, true, true],
        [c(17), 'Lovely, thank you', 11 * HOUR, 2],
        [c(17), 'Next time we go to the sea', 10 * HOUR, 1, true],
      ];
      for (const [address, body, ago, type, read = true, isMms = false] of script) {
        const m = addMessage(address, body, type, { read, isMms });
        m.date = t - ago;
      }
    };
    const phoneOf = (i) => contacts[i].phones[0] || '+15550190';

    // ---- Calls (TelephonyModule.kt, CallEvents.kt): call types are numbers (CallLog.Calls.*), states are words.
    const callLog = Array.from({ length: 15 }, (_, i) => ({
      id: String(i + 1),
      number: i % 4 === 0 ? '+15550177' : phoneOf((i * 3) % 26),
      type: (i % 7) + 1,
      date: now() - (i + 1) * 3 * HOUR,
      duration: [1, 2].includes((i % 7) + 1) ? 60 + i * 17 : 0,
    }));
    const sims = [
      { subscriptionId: 1, displayName: 'Sample SIM', carrierName: 'Sample Mobile', slot: 0 },
      { subscriptionId: 2, displayName: 'Work SIM', carrierName: 'Example Telecom', slot: 1 },
    ];
    const blocked = new Set(['+15550190']);
    let activeCall = false;
    const callState = (state) => emit('android.calls.state', { state });
    const endCall = () => { activeCall = false; callState('disconnected'); emit('android.calls.ended', {}); };

    // ---- Files (FilesModule.kt): absolute paths under the phone's storage; data is bytes; sorted newest first by glob.
    const files = new Map(); // relative path -> { data, mime, mtime }
    const dirs = new Set(['Documents', 'Download', 'Pictures', 'Music']);
    const mimeOf = (name) => ({ md: 'text/markdown', txt: 'text/plain', csv: 'text/csv', json: 'application/json', png: 'image/png', jpg: 'image/jpeg', jpeg: 'image/jpeg', mp4: 'video/mp4', mp3: 'audio/mpeg' }[name.split('.').pop().toLowerCase()] || 'application/octet-stream');
    const isText = (mime) => /^text\/|json$/.test(mime);
    const parentOf = (p) => (p.includes('/') ? p.slice(0, p.lastIndexOf('/')) : '');
    const ancestors = (p) => { const out = []; for (let q = parentOf(p); q; q = parentOf(q)) out.unshift(q); return out; };
    /** `/storage/emulated/0/Documents/x` -> `Documents/x`. Anything outside the storage is not in the granted tree. */
    const rel = (path) => {
      const p = String(path ?? '');
      if (p !== ROOT && !p.startsWith(`${ROOT}/`)) throw fail('not_granted', 'path not in granted tree');
      const r = p.slice(ROOT.length).split('/').filter(Boolean);
      if (r.includes('..')) throw invalid('path must not contain ..');
      return r.join('/');
    };
    const abs = (p) => (p ? `${ROOT}/${p}` : ROOT);
    const put = (p, data, mime = mimeOf(p.split('/').pop()), mtime = now()) => {
      if (!p) throw invalid('a file needs a name');
      if (dirs.has(p)) throw invalid('is a directory');
      for (const a of ancestors(p)) dirs.add(a);
      files.set(p, { data: copy(data), mime, mtime });
    };
    const isDir = (p) => p === '' || dirs.has(p) || [...files.keys()].some((k) => k.startsWith(`${p}/`));
    const exists = (p) => p === '' || dirs.has(p) || files.has(p);
    const fileAt = (p) => {
      if (isDir(p) && !files.has(p)) throw invalid('not a file');
      const f = files.get(p);
      if (!f) throw invalid('path not found');
      return f;
    };
    const sizeOf = (p) => (files.has(p) ? files.get(p).data.byteLength : 0);
    const entriesOf = (p) => {
      const out = new Map();
      const prefix = p ? `${p}/` : '';
      for (const d of dirs) if (d.startsWith(prefix) && d !== p && !d.slice(prefix.length).includes('/')) out.set(d.slice(prefix.length), { name: d.slice(prefix.length), path: abs(d), isDir: true, size: 0 });
      for (const k of files.keys()) if (k.startsWith(prefix) && !k.slice(prefix.length).includes('/')) out.set(k.slice(prefix.length), { name: k.slice(prefix.length), path: abs(k), isDir: false, size: sizeOf(k) });
      return [...out.values()].sort((a, b) => a.name.localeCompare(b.name));
    };
    /** Moves or copies a file or folder (with everything under it). Never replaces what is at `to`. */
    const relocate = (from, to, keep) => {
      if (!exists(from)) throw invalid('path not found');
      if (exists(to)) throw invalid('the target already exists; delete it first');
      for (const k of [...files.keys()]) {
        if (k === from || k.startsWith(`${from}/`)) {
          const v = files.get(k);
          put(to + k.slice(from.length), v.data, v.mime, v.mtime);
          if (!keep) files.delete(k);
        }
      }
      for (const d of [...dirs]) {
        if (d === from || d.startsWith(`${from}/`)) {
          dirs.add(to + d.slice(from.length));
          if (!keep) dirs.delete(d);
        }
      }
    };
    /** Glob as Downloads and folders read it (FilesText.globRegex): a pattern without '/' matches at any depth. */
    const globRe = (pattern) => {
      const p = pattern.trim().replace(/^\/+/, '');
      let s = p.includes('/') ? '' : '(?:.*/)?';
      for (let i = 0; i < p.length; i++) {
        const c = p[i];
        if (c === '*' && p.startsWith('**/', i)) { s += '(?:.*/)?'; i += 2; } else if (c === '*' && p.startsWith('**', i)) { s += '.*'; i++; } else if (c === '*') s += '[^/]*';
        else if (c === '?') s += '[^/]';
        else if (c === '{') {
          const close = p.indexOf('}', i);
          if (close > i) { s += `(?:${p.slice(i + 1, close).split(',').map((x) => x.replace(/[.+^${}()|[\]\\]/g, '\\$&')).join('|')})`; i = close; } else s += '\\{';
        } else s += c.replace(/[.+^${}()|[\]\\]/g, '\\$&');
      }
      return new RegExp(`^${s}$`);
    };
    const walk = (p) => {
      const prefix = p ? `${p}/` : '';
      return [...files.keys()].filter((k) => !p || k.startsWith(prefix)).sort();
    };
    const hiddenPath = (k) => k.split('/').some((s) => s.startsWith('.'));
    const pictureCache = new Map();

    // ---- Media (MediaModule.kt, MediaSpec.kt): ids are numbers as text; query sorts newest added first.
    const photos = Array.from({ length: 12 }, (_, i) => ({
      id: String(i + 1), name: `IMG_${String(i + 1).padStart(4, '0')}.png`, mime: 'image/png', size: 4096 + i * 100, width: 1024, height: 768,
      dateTaken: now() - (i + 1) * DAY, album: 'Camera', kind: 'images', label: `Photo ${i + 1}`,
    }));
    const videos = [1, 2].map((i) => ({
      id: String(i), name: `CLIP_${i}.mp4`, mime: 'video/mp4', size: 2e6 * i, width: 1280, height: 720, durationMs: 12000 * i, dateTaken: now() - i * DAY, album: 'Camera', kind: 'video',
    }));

    // ---- Apps, notifications, alarms, widgets, channels, accounts.
    const APPS = [
      ['com.example.notes', 'Notes'], ['com.example.mail', 'Mail'], ['com.example.maps', 'Maps'], ['com.example.music', 'Music'],
      ['com.example.camera', 'Camera'], ['com.example.clock', 'Clock'], ['com.example.bank', 'Bank'], ['com.example.fitness', 'Fitness'],
      ['com.example.weather', 'Weather'], ['com.android.settings', 'Settings'],
    ].map(([pkg, label], i) => ({ package: pkg, label, system: pkg === 'com.android.settings', usageMs: (i + 2) * 600000, lastUsed: now() - (i + 1) * HOUR * 3 }));
    const notes = [
      { key: '0|com.example.mail|1|sample1', package: 'com.example.mail', appLabel: 'Mail', title: 'Contact A', text: 'Are we still on for tonight?', time: now() - 20 * 60000 },
      { key: '0|com.example.weather|2|sample2', package: 'com.example.weather', appLabel: 'Weather', title: 'Rain expected', text: 'Light rain from 6 pm', time: now() - 2 * HOUR },
    ];
    const posted = new Map();
    const channels = new Map([['default', { id: 'default', name: 'Sample channel' }]]);
    const alarms = new Map();
    const widgets = new Map();
    const accounts = new Map([['you@example.com', { periodicSeconds: 0 }]]);
    let notifSeq = 1;

    // ---- Sensors (SensorSpec.kt): the names are camelCase; readings are rate-limited to 1-50 Hz (default 5); at most four.
    const sensorList = [
      ['stepCounter', 'Sample step counter', 'Example', 0, 1e9, 1], ['stepDetector', 'Sample step detector', 'Example', 0, 1, 1],
      ['light', 'Sample light sensor', 'Example', 1e6 / 200000, 10000, 1], ['pressure', 'Sample barometer', 'Example', 1e6 / 200000, 1100, 0.01],
      ['proximity', 'Sample proximity', 'Example', 0, 5, 1], ['magnetometer', 'Sample magnetometer', 'Example', 1e6 / 20000, 2000, 0.1],
      ['humidity', 'Sample humidity', 'Example', 1e6 / 200000, 100, 1], ['ambientTemperature', 'Sample thermometer', 'Example', 1e6 / 200000, 80, 0.1],
      ['accelerometer', 'Sample accelerometer', 'Example', 1e6 / 5000, 19.6, 0.01], ['gravity', 'Sample gravity', 'Example', 1e6 / 5000, 9.8, 0.01],
      ['linearAcceleration', 'Sample linear acceleration', 'Example', 1e6 / 5000, 19.6, 0.01], ['rotationVector', 'Sample rotation', 'Example', 1e6 / 5000, 1, 0.0001],
    ].map(([type, name, vendor, maxRate, maxRange, resolution]) => ({ type, name, vendor, maxRate, maxRange, resolution }));
    const sensorSubs = new Map();
    let sensorSeq = 1;
    const sensorValues = (type, t) => {
      if (type === 'accelerometer' || type === 'gravity' || type === 'linearAcceleration') return [Math.sin(t / 1000) * 0.3, 0.1, 9.8];
      if (type === 'magnetometer') return [20, -5, 40];
      if (type === 'light') return [120 + 10 * Math.sin(t / 5000)];
      if (type === 'pressure') return [1013.2];
      if (type === 'proximity') return [5];
      if (type === 'humidity') return [45];
      if (type === 'ambientTemperature') return [21.5];
      if (type === 'rotationVector') return [0, 0, 0.1, 0.99];
      return [Math.round((t - dayStart(t)) / 60000) * 4];
    };

    // ---- Location (LocationSpec.kt, GeofenceSpec.kt): a slow walk round a fixed public square (Trafalgar Square), ~25 m from its centre.
    const SQUARE = { lat: 51.508, lng: -0.1281 };
    const walkAt = (t) => {
      const R = 25;
      const angle = ((1.2 / R) * t) / 1000;
      const lat = SQUARE.lat + (R * Math.sin(angle)) / 111320;
      const lng = SQUARE.lng + (R * Math.cos(angle)) / (111320 * Math.cos((SQUARE.lat * Math.PI) / 180));
      const bearing = ((((angle * 180) / Math.PI + 90) % 360) + 360) % 360;
      return { lat, lng, accuracy: 6, altitude: 15, speed: 1.2, bearing: Math.round(bearing * 10) / 10 };
    };
    const watches = new Map();
    const geofences = new Map();
    let watchSeq = 1;
    let locationSession = false;

    // ---- Keys, BLE, Wi-Fi, speech, nfc, auth and the rest.
    const keys = new Map();
    const volumes = { music: { value: 6, max: 15 }, ring: { value: 5, max: 7 }, alarm: { value: 6, max: 7 }, notification: { value: 4, max: 7 }, voiceCall: { value: 3, max: 5 } };
    let ringer = 'normal';
    const dnd = { filter: 'all' };
    let torchOn = false;
    let listening = null;
    let nfcScanning = null;
    const nfcTags = new Set();
    const SAMPLE_TAG = { tagId: 'tag-sample', idHex: '04A2B3C4D5' };
    const suggested = new Set();
    const authNonces = new Map(); // nonce -> redirect URI prefix
    // 32 lower-case hex characters, as DeviceIdSpec.kt gives them (an HMAC of the origin).
    const deviceIdValue = hex(16);
    let bleScanToken = null;
    const bleNotify = new Map(); // deviceId/service/characteristic -> token

    // Devices as the scan sees them. deviceId is the address, upper case (BluetoothMac.kt).
    const BLE_DEVICES = [
      { deviceId: 'C0:DE:00:00:00:01', name: 'Heart rate monitor', rssi: -58, connectable: true, serviceUuids: ['180d'], manufacturerData: { 89: [1, 2, 3] }, kind: 'hr' },
      { deviceId: 'C0:DE:00:00:00:02', name: 'Thermometer', rssi: -66, connectable: true, serviceUuids: ['1809'], manufacturerData: {}, kind: 'therm' },
      { deviceId: 'C0:DE:00:00:00:03', name: 'Light bulb', rssi: -71, connectable: true, serviceUuids: ['fff0'], manufacturerData: { 76: [0x10, 0x05] }, kind: 'bulb' },
      { deviceId: 'C0:DE:00:00:00:04', name: 'Headphones', rssi: -62, connectable: false, serviceUuids: ['110b'], manufacturerData: {}, kind: null },
      { deviceId: 'C0:DE:00:00:00:05', name: 'Sample tag', rssi: -80, connectable: false, serviceUuids: ['feaa'], manufacturerData: {}, kind: null },
      { deviceId: 'C0:DE:00:00:00:06', name: '', rssi: -89, connectable: false, serviceUuids: [], manufacturerData: {}, kind: null },
    ];
    const bleBy = (raw) => {
      if (!MAC_RE.test(mac(raw))) throw invalid('deviceId must match AA:BB:CC:DD:EE:FF');
      const d = BLE_DEVICES.find((x) => x.deviceId === mac(raw));
      if (!d) throw invalid('not connected');
      return d;
    };
    const bleConnected = new Set();
    const bleBulb = { on: 0, brightness: 128 };
    // Characteristics by device kind: [service, characteristic] -> { properties (bit mask), permissions, descriptors }.
    const PROP = { read: 0x02, writeNoResponse: 0x04, write: 0x08, notify: 0x10, indicate: 0x20 };
    const CCCD = '00002902-0000-1000-8000-00805f9b34fb';
    const BLE_CHARS = {
      hr: { '180a/2a29': [PROP.read, 1, []], '180d/2a37': [PROP.notify, 0, [CCCD]], '180d/2a38': [PROP.read, 1, []] },
      therm: { '180a/2a29': [PROP.read, 1, []], '1809/2a6e': [PROP.read, 1, []], '1809/2a1c': [PROP.indicate, 0, [CCCD]] },
      bulb: { '180a/2a29': [PROP.read, 1, []], 'fff0/fff1': [PROP.read | PROP.write, 0x11, []] },
    };
    const bleServices = (kind) => {
      const byService = new Map();
      for (const [key, [properties, permissions, descriptors]] of Object.entries(BLE_CHARS[kind])) {
        const [svc, ch] = key.split('/');
        const uuid = fullUuid(svc);
        if (!byService.has(uuid)) byService.set(uuid, []);
        byService.get(uuid).push({ uuid: fullUuid(ch), instanceId: byService.get(uuid).length, properties, permissions, descriptors: descriptors.slice() });
      }
      return [...byService].map(([uuid, characteristics]) => ({ uuid, type: 'primary', included: [], characteristics }));
    };
    /** The characteristic a call names, or invalid_args. The launcher answers a missing one as a failed read/write (BleCentral.charOf). */
    const bleChar = (d, service, characteristic) => {
      const s = fullUuid(service);
      const c = fullUuid(characteristic);
      if (!s || !c) throw invalid('service and characteristic must be UUIDs');
      if (!d.kind) return null;
      const entry = bleServices(d.kind).find((x) => x.uuid === s)?.characteristics.find((x) => x.uuid === c);
      return entry ? { service: s, characteristic: c, ...entry } : null;
    };
    const bleNeedLink = (raw) => {
      const d = bleBy(raw);
      if (!bleConnected.has(d.deviceId)) throw invalid('not connected');
      return d;
    };
    const bleNotifyPayload = (d, t) => {
      if (d.kind === 'hr') return new Uint8Array([0, 66 + Math.round(8 * Math.sin(t / 3000))]);
      const v = 2400 + Math.round(10 * Math.sin(t / 4000));
      return new Uint8Array([v & 0xff, (v >> 8) & 0xff]);
    };
    /** scanStart filters (BleCentral.filterOf and startScan): a device passes if it matches any filter. */
    const bleMatches = (d, filters) => {
      if (!filters.length) return true;
      return filters.some((f) => {
        if (f.name !== undefined && d.name !== f.name) return false;
        if (f.namePrefix !== undefined && !(d.name || '').startsWith(f.namePrefix)) return false;
        if (f.address !== undefined && mac(f.address) !== d.deviceId) return false;
        if (f.services?.length && !f.services.every((s) => d.serviceUuids.includes(fullUuid(s)) || d.serviceUuids.includes(s))) return false;
        if (f.manufacturerId !== undefined) {
          const data = d.manufacturerData[f.manufacturerId];
          if (!data) return false;
          if (f.manufacturerData && !f.manufacturerData.every((b, i) => data[i] === b)) return false;
        }
        return true;
      });
    };
    const bleScanJson = (d, t) => clean({
      deviceId: d.deviceId,
      address: d.deviceId,
      name: d.name,
      rssi: d.rssi + Math.round(3 * Math.sin(t / 5000 + d.rssi)),
      txPower: -8,
      isConnectable: d.connectable,
      primaryPhy: 1,
      secondaryPhy: 0,
      serviceUuids: d.serviceUuids.map(fullUuid),
      serviceData: {},
      manufacturerData: Object.fromEntries(Object.entries(d.manufacturerData).map(([k, v]) => [k, new Uint8Array(v)])),
    });
    const bleScanStart = (args) => {
      if (bleScanToken) return;
      const filters = [...(args.filters || []), ...(args.serviceUuids || []).map((s) => ({ services: [s] }))];
      const token = {};
      bleScanToken = token;
      const pass = () => {
        if (bleScanToken !== token) return;
        const t = now();
        for (const d of BLE_DEVICES) if (bleMatches(d, filters)) emit('ble.scanResult', bleScanJson(d, t));
        later(pass, 2000);
      };
      later(pass, 300);
    };

    // Payments: the sample payer, for the answers that ask for it.
    const PAYER = { name: 'Sample Payer', email: 'payer@example.com', phone: '+15550100', address: { country: 'US', addressLine: ['1 Example Street'], city: 'Example City', region: 'EX', postalCode: '12345', recipient: 'Sample Payer' } };

    // ---- Handlers: one per method the phone answers. Anything else is refused as NOT_HERE.
    const H = {
      // contacts.read / contacts.write (ContactsModule.kt). The name filter is on the display name only, limit 100.
      'contacts.list': (a) => pageList(contacts.filter((c) => !a.query || c.name.toLowerCase().includes(a.query.toLowerCase())).map(copy), a.limit ?? 100),
      'contacts.search': (a) => pageList(contacts.filter((c) => c.name.toLowerCase().includes(a.query.toLowerCase())).map(copy), a.limit ?? 100),
      'contacts.get': (a) => copy(findContact(a.id)),
      'contacts.create': (a) => {
        const c = { id: String(contacts.length + 1), name: a.name, phones: a.phone ? [a.phone] : [], emails: a.email ? [a.email] : [], org: a.org || '' };
        contacts.push(c);
        sortContacts();
        contactsChanged();
        return { rawContactUri: `content://com.android.contacts/raw_contacts/${rawSeq++}` };
      },
      'contacts.update': (a) => {
        const c = findContact(a.id);
        if (a.name !== undefined) c.name = a.name;
        if (a.phone !== undefined) c.phones = [a.phone];
        if (a.email !== undefined) c.emails = [a.email];
        if (a.org !== undefined) c.org = a.org;
        sortContacts();
        contactsChanged();
        return null;
      },
      'contacts.delete': (a) => {
        const i = contacts.findIndex((c) => c.id === String(a.id));
        if (i < 0) throw invalid('not found');
        contacts.splice(i, 1);
        contactsChanged();
        return null;
      },

      // calendar.read / calendar.write (CalendarModule.kt). Instances sorted by start, at most 100 (default and cap).
      'calendar.listCalendars': () => calendars.map(copy),
      'calendar.listEvents': (a) => {
        const calId = a.calendarId === undefined ? null : Number(a.calendarId);
        const rows = [];
        for (const e of events) {
          if (calId !== null && e.calendarId !== calId) continue;
          const dur = e.dtEnd - e.dtStart;
          const count = e.recurring ? Math.max(0, Math.ceil((a.end - e.dtStart) / e.every)) : 1;
          for (let k = 0; k < Math.min(count, 1000); k++) {
            const s = e.recurring ? e.dtStart + k * e.every : e.dtStart;
            if (s >= a.end) break;
            if (s + dur <= a.start) continue;
            rows.push({ eventId: e.eventId, title: e.title, dtStart: s, dtEnd: s + dur, calendarId: e.calendarId, description: e.description, allDay: e.allDay, recurring: e.recurring });
          }
        }
        rows.sort((x, y) => x.dtStart - y.dtStart);
        return rows.slice(0, Math.min(Math.max(a.limit ?? 100, 1), 100));
      },
      'calendar.create': (a) => {
        const cal = calendars.find((c) => c.id === Number(a.calendarId));
        if (!cal) throw invalid('calendarId is not a calendar on this phone');
        // The provider refuses inserts into a calendar that cannot be written (CalendarModule.create).
        if (!cal.writable) throw invalid('could not create event');
        const e = { eventId: eventSeq++, calendarId: cal.id, title: a.title, dtStart: a.dtStart, dtEnd: a.dtEnd, description: a.description || '', allDay: !!a.allDay, recurring: false };
        events.push(e);
        return { eventId: e.eventId };
      },
      'calendar.update': (a) => {
        const e = events.find((x) => x.eventId === Number(a.eventId));
        if (!e) throw invalid('event not found');
        if (a.title === undefined && a.dtStart === undefined && a.dtEnd === undefined && a.description === undefined && a.allDay === undefined) throw invalid('nothing to update');
        if (e.recurring && (a.dtStart !== undefined || a.dtEnd !== undefined || a.allDay !== undefined)) throw invalid('this event repeats: its times cannot be changed');
        if (a.title !== undefined) e.title = a.title;
        if (a.description !== undefined) e.description = a.description;
        if (a.dtStart !== undefined) e.dtStart = a.dtStart;
        if (a.dtEnd !== undefined) e.dtEnd = a.dtEnd;
        if (a.allDay !== undefined) e.allDay = a.allDay;
        return { eventId: e.eventId };
      },
      'calendar.delete': (a) => {
        const i = events.findIndex((x) => x.eventId === Number(a.eventId));
        if (i < 0) throw invalid('event not found');
        events.splice(i, 1);
        return null;
      },

      // android.sms.read / write / send (SmsModule.kt). Text ids; newest first; limits 1..50000, offset + limit at most 10000.
      'android.sms.listThreads': (a) => {
        const byThread = new Map();
        for (const m of messages) {
          const t = byThread.get(m.threadId) || { threadId: m.threadId, snippet: '', count: 0, last: -Infinity };
          t.count++;
          if (m.date >= t.last) { t.last = m.date; t.snippet = m.body; }
          byThread.set(m.threadId, t);
        }
        const rows = [...byThread.values()].sort((x, y) => y.last - x.last).map(({ threadId, snippet, count }) => ({ threadId, snippet, count }));
        return page(rows, a, 100);
      },
      'android.sms.listMessages': (a) => {
        const rows = messages.filter((m) => !a.threadId || m.threadId === a.threadId).sort((x, y) => y.date - x.date).map(copy);
        if ((a.offset ?? 0) + (a.limit ?? 50) > 10000) throw invalid('offset + limit must be at most 10000; use a smaller offset');
        return page(rows, a, 50);
      },
      'android.sms.markRead': (a) => {
        const m = messages.find((x) => x.id === String(a.id));
        if (!m) throw invalid('id required');
        m.read = true;
        return null;
      },
      'android.sms.delete': (a) => {
        const i = messages.findIndex((x) => x.id === String(a.id));
        if (i < 0) throw invalid('id required');
        messages.splice(i, 1);
        return null;
      },
      'android.sms.send': async (a) => {
        if (/^(\*|#)/.test(a.to) || /[*#]/.test(a.to)) throw invalid('refusing MMI');
        const r = await ask(`Send a text to ${a.to}?`, a.body, ['Sent', 'Could not send', 'User said no']);
        if (r === 'cancel') throw denied();
        if (r === 'fail') throw fail('failed', 'Could not send the text');
        addMessage(a.to, a.body, 2, { read: true });
        return null;
      },
      'android.sms.sendMms': async (a) => {
        if (a.body === undefined && a.data === undefined) throw invalid('body or data required');
        if (a.data && a.data.byteLength > 512 * 1024) throw invalid('MMS attachment larger than 512KB');
        const detail = a.body || `${a.mime || 'attachment'}, ${a.data ? a.data.byteLength : 0} bytes`;
        const r = await ask(`Send a picture message to ${a.to}?`, detail, ['Sent', 'Could not send', 'User said no']);
        if (r === 'cancel') throw denied();
        if (r === 'fail') throw fail('failed', 'Could not send the message');
        addMessage(a.to, a.body || '', 2, { read: true, isMms: true });
        return null;
      },

      // android.calls.* and android.calllog.* (TelephonyModule.kt). Call types are numbers; newest first.
      'android.calls.place': async (a) => {
        if (!/^\+[1-9]\d{6,14}$|^\d{7,15}$/.test(a.e164)) throw invalid('Refusing MMI/USSD or non E.164 number');
        const r = await ask(`Call ${a.e164}?`, 'Placed with the phone app', ['Answered', 'No answer', 'User said no']);
        if (r === 'cancel') throw denied();
        activeCall = true;
        callState('dialing');
        if (r === 'succeed') {
          later(() => { if (activeCall) callState('active'); }, 1000);
          later(() => { if (activeCall) endCall(); }, 5000);
        } else {
          later(() => { if (activeCall) endCall(); }, 2000);
        }
        return null;
      },
      'android.calls.listSims': () => sims.map(copy),
      'android.calls.blockedList': () => [...blocked].map((number) => ({ number })),
      'android.calls.block': (a) => { blocked.add(e164Of(a.e164)); return null; },
      'android.calls.unblock': (a) => { blocked.delete(e164Of(a.e164)); return null; },
      'android.telephony.ussd': async (a) => {
        if (/^(\*\*|##|\*#)/.test(a.code) || /^\*(21|30|31|33|43|67|72|73|77|90)\b|^#31#/.test(a.code)) throw invalid('code must be a carrier code like *100#; call settings codes are not allowed');
        const r = await ask(`Send ${a.code}?`, 'The carrier answers with a text', ['Sent', 'Could not send', 'User said no']);
        if (r === 'cancel') throw denied();
        if (r === 'fail') throw fail('unavailable', 'The carrier did not answer (code 1)');
        return { response: 'Your balance is 12.50 USD.' };
      },
      'android.calls.answer': () => { requireCall(); return null; },
      'android.calls.reject': () => { requireCall(); activeCall = false; endCall(); return null; },
      'android.calls.end': () => { requireCall(); endCall(); return null; },
      'android.calls.hold': (a) => { requireCall(); callState(a.hold ? 'holding' : 'active'); return null; },
      'android.calls.dtmf': (a) => { requireCall(); if (!/^[0-9*#]$/.test(a.digit)) throw invalid('digit must be one of 0-9*#'); return null; },
      'android.calls.screenRespond': (a) => ({ action: a.action, applied: true }),
      'android.calllog.list': (a) => page(callLog.slice().sort((x, y) => y.date - x.date).map(copy), a, 50),
      'android.calllog.delete': (a) => {
        const i = callLog.findIndex((x) => x.id === String(a.id));
        if (i < 0) throw invalid('id required');
        callLog.splice(i, 1);
        return null;
      },

      // files.* (FilesModule.kt). Absolute paths under /storage/emulated/0; read returns bytes.
      'files.allowAll': () => ({ granted: true }),
      'files.listVolumes': () => [{ path: ROOT, name: 'Internal storage' }],
      'files.pickTree': async () => {
        const r = await ask('Pick a folder for this app?', 'The app can read and change what is inside it', ['Picked', 'Could not open', 'Cancelled']);
        if (r === 'cancel') throw fail('cancelled', 'Folder picker cancelled');
        if (r === 'fail') throw fail('failed', 'Could not open the folder');
        return { handle: 'preview-folder' };
      },
      'files.pickMedia': async (a) => {
        if (a.mime !== undefined && (!/^(image|video|audio)\/[^/]+$|^(image|video|audio)\/\*$/.test(a.mime) || /svg/.test(a.mime))) throw invalid('mime must be image/*, video/*, audio/* or a type under them');
        const kind = a.mime ? a.mime.split('/')[0] : 'image';
        const r = await ask('Pick a picture or file?', a.mime || 'Any picture, video or audio', ['Picked', 'Could not open', 'Cancelled']);
        if (r === 'cancel') throw fail('cancelled', 'Media picker cancelled');
        if (r === 'fail') throw fail('failed', 'Could not open the file');
        // Pictures are a real sample; video and audio are not in the preview.
        if (kind !== 'image') throw fail('unavailable', `files.pickMedia ${kind} ${NOT_HERE}`);
        const bytes = await picture('Picked', 640, 480, 150);
        const mime = a.mime && a.mime !== 'image/*' ? a.mime : 'image/png';
        // A blob URL on this frame's origin: the launcher serves a picked file from its own route, which the preview has not got.
        const url = root.URL?.createObjectURL && root.Blob ? root.URL.createObjectURL(new root.Blob([bytes], { type: mime })) : '';
        return { mime, url };
      },
      'files.listDir': (a) => {
        const p = rel(a.path);
        if (!isDir(p)) throw invalid('not a directory');
        return entriesOf(p).map(copy);
      },
      'files.stat': (a) => {
        const p = rel(a.path);
        return { path: a.path, exists: exists(p), isDir: isDir(p) && exists(p), size: sizeOf(p) };
      },
      'files.read': (a) => {
        const f = fileAt(rel(a.path));
        const name = a.path.split('/').pop();
        if (a.offset === undefined && a.limit === undefined) {
          if (f.data.byteLength > 5 * 1024 * 1024) throw invalid('file larger than 5MB');
          return { data: copy(f.data), mime: mimeOf(name) };
        }
        if (!isText(f.mime)) throw invalid('a line range of a binary file is not read');
        if ((a.offset ?? 1) < 1 || (a.limit ?? 1) < 1) throw invalid('offset and limit must be 1 or more');
        const lines = dec.decode(f.data).split('\n');
        const from = (a.offset ?? 1) - 1;
        const n = a.limit ?? lines.length;
        return { data: enc.encode(lines.slice(from, from + n).join('\n')), mime: mimeOf(name), totalLines: lines.length, truncated: from + n < lines.length };
      },
      'files.grep': (a) => grepFiles(a),
      'files.glob': (a) => {
        const base = rel(a.path);
        if (!exists(base)) throw invalid('path not found');
        const re = globRe(a.pattern);
        const prefix = base ? `${base}/` : '';
        const hits = walk(base).filter((k) => (a.hidden || !hiddenPath(k.slice(prefix.length))) && re.test(k.slice(prefix.length)));
        // Newest first by last change (FilesText.glob), at most 500 by default and 5000.
        hits.sort((x, y) => files.get(y).mtime - files.get(x).mtime);
        const max = Math.min(a.maxResults ?? 500, 5000);
        return { paths: hits.slice(0, max).map(abs), truncated: hits.length > max };
      },
      'files.write': (a) => {
        const p = rel(a.path);
        const bytes = a.content !== undefined ? enc.encode(a.content) : a.data;
        if (bytes === undefined) throw invalid('content or data required');
        if (bytes.byteLength > 5 * 1024 * 1024) throw invalid('file larger than 5242880 bytes');
        put(p, bytes);
        return null;
      },
      'files.edit': (a) => {
        const p = rel(a.path);
        const f = fileAt(p);
        if (!isText(f.mime)) throw invalid('edit works on text files');
        if (!a.oldText) throw invalid('oldText is empty');
        const text = dec.decode(f.data);
        const count = text.split(a.oldText).length - 1;
        if (count === 0) throw invalid('oldText was not found');
        if (count > 1 && !a.replaceAll) throw invalid(`oldText was found ${count} times; pass replaceAll`);
        put(p, enc.encode(text.split(a.oldText).join(a.newText)), f.mime);
        return { replacements: count };
      },
      'files.append': (a) => {
        const p = rel(a.path);
        const old = files.get(p);
        if (old && !isText(old.mime)) throw invalid('append works on text files');
        put(p, enc.encode((old ? dec.decode(old.data) : '') + a.content), old?.mime);
        return null;
      },
      'files.mkdir': (a) => {
        const p = rel(a.path);
        if (files.has(p)) throw invalid('a file is in the way');
        dirs.add(p);
        for (const x of ancestors(p)) dirs.add(x);
        return null;
      },
      'files.copy': (a) => { relocate(rel(a.from), rel(a.to), true); return null; },
      'files.move': (a) => { relocate(rel(a.from), rel(a.to), false); return null; },
      'files.rename': (a) => {
        if (!a.name || a.name.includes('/')) throw invalid('name is one file name');
        const p = rel(a.path);
        relocate(p, parentOf(p) ? `${parentOf(p)}/${a.name}` : a.name, false);
        return null;
      },
      'files.delete': (a) => {
        const p = rel(a.path);
        if (!exists(p) || p === '') throw invalid('path not found');
        for (const k of [...files.keys()]) if (k === p || k.startsWith(`${p}/`)) files.delete(k);
        for (const d of [...dirs]) if (d === p || d.startsWith(`${p}/`)) dirs.delete(d);
        return null;
      },
      'files.share': (a) => { fileAt(rel(a.path)); return null; },
      'files.openWith': (a) => { fileAt(rel(a.path)); return null; },
      'files.saveAs': async (a) => {
        if (a.data === undefined) throw invalid('data (bytes) required');
        if (a.data.byteLength > 5 * 1024 * 1024) throw invalid('file larger than 5242880 bytes');
        const r = await ask(`Save ${a.name}?`, `${a.data.byteLength} bytes`, ['Saved', 'Could not save', 'Cancelled']);
        if (r === 'cancel') throw fail('cancelled', 'Save cancelled');
        if (r === 'fail') throw fail('failed', 'Could not save the file');
        put(`Download/${a.name}`, a.data, a.mime || mimeOf(a.name));
        return { name: a.name };
      },

      // media.read (MediaModule.kt): query newest first (default 100, at most 500); thumbnails are JPEG.
      'media.query': (a) => {
        if (!['images', 'video', 'audio'].includes(a.kind)) throw invalid('kind must be images, video or audio; limit 1 to 500; since and offset whole numbers');
        const all = a.kind === 'images' ? photos : a.kind === 'video' ? videos : [];
        const rows = all.filter((m) => a.since === undefined || m.dateTaken >= a.since).sort((x, y) => y.dateTaken - x.dateTaken);
        const limit = a.limit ?? 100;
        if (limit < 1 || limit > 500) throw invalid('kind must be images, video or audio; limit 1 to 500; since and offset whole numbers');
        return rows.slice(a.offset ?? 0, (a.offset ?? 0) + limit).map(mediaRow);
      },
      'media.thumbnail': async (a) => {
        const size = a.size ?? 256;
        if (!Number.isInteger(size) || size < 64 || size > 512) throw invalid('size must be 64 to 512');
        const item = mediaItem(a);
        return { data: await pictureFor(item, size) };
      },
      'media.read': async (a) => {
        const item = mediaItem(a);
        if (item.kind === 'video') throw fail('unavailable', `media.read ${NOT_HERE}`);
        return { data: await pictureFor(item, 1024), mime: 'image/png' };
      },

      // android.notifications.* (NotificationsSpec.kt) and notifications.* (NotifyModule.kt).
      'android.notifications.active': () => notes.map((n) => ({
        key: n.key, package: n.package, appLabel: n.appLabel, title: n.title, text: n.text, time: n.time, ongoing: false, redacted: false,
        actions: [{ index: 0, title: 'Reply', reply: true }],
      })),
      'android.notifications.dismiss': (a) => {
        const i = notes.findIndex((x) => x.key === a.key);
        if (i < 0) throw invalid('no such notification');
        const [n] = notes.splice(i, 1);
        emit('android.notifications.removed', { key: n.key, reason: 'dismissed' });
        return null;
      },
      'android.notifications.reply': (a) => {
        if (!notes.some((x) => x.key === a.key)) throw invalid('no such notification');
        return null;
      },
      'android.notifications.open': (a) => {
        if (!notes.some((x) => x.key === a.key)) throw invalid('no such notification');
        return null;
      },
      'notifications.post': (a) => {
        const id = a.id || `n${notifSeq++}`;
        posted.set(id, { id, title: a.title, body: a.body });
        return a.live ? { id, promoted: false } : { id };
      },
      'notifications.update': (a) => {
        if (!posted.has(a.id)) throw invalid('notifications.update needs the id of a posted notification');
        posted.set(a.id, { id: a.id, title: a.title, body: a.body });
        return a.live ? { id: a.id, promoted: false } : { id: a.id };
      },
      'notifications.cancel': (a) => { posted.delete(a.id); return null; },
      'notifications.list': () => [...posted.keys()],
      'notifications.createChannel': (a) => {
        if (a.importance !== undefined && !['min', 'low', 'default', 'high'].includes(a.importance)) throw invalid('importance must be min, low, default or high');
        channels.set(a.id, { id: a.id, name: a.name });
        return null;
      },
      'notifications.deleteChannel': (a) => { channels.delete(a.id); return null; },
      'notifications.listChannels': () => [...channels.values()].map(copy),

      // alarms (AlarmsModule.kt): ids are UUIDs, times must be in the future, at most 100 per app.
      'alarms.schedule': (a) => {
        if (typeof a.triggerAt !== 'number') throw invalid('triggerAt required (epoch ms)');
        if (a.triggerAt <= now()) throw invalid('triggerAt must be in the future');
        if (alarms.size >= 100) throw invalid('at most 100 alarms at a time; cancel some first');
        const id = root.crypto.randomUUID ? root.crypto.randomUUID() : hex(16);
        alarms.set(id, clean({ id, triggerAt: a.triggerAt, title: a.title, body: a.body, url: a.url }));
        later(() => {
          const x = alarms.get(id);
          if (!x) return;
          alarms.delete(id);
          emit('alarms.fired', x);
        }, a.triggerAt - now());
        return { id, exact: true };
      },
      'alarms.cancel': (a) => {
        if (!alarms.delete(a.id)) throw invalid('alarm not found');
        return null;
      },
      'alarms.list': () => [...alarms.values()].map(copy),

      // apps (AppsModule.kt) and usage and accounts.
      'apps.list': () => APPS.map(({ package: p, label, system }) => ({ package: p, label, system })),
      'apps.icon': async (a) => {
        const app = APPS.find((x) => x.package === a.package);
        if (!app) throw fail('unavailable', 'No app with that package on this phone');
        if (!pictureCache.has(a.package)) pictureCache.set(a.package, await picture(app.label, 192, 192, [...a.package].reduce((s, c) => s + c.charCodeAt(0), 0) % 360));
        return copy(pictureCache.get(a.package));
      },
      'apps.launch': (a) => {
        if (!/^[a-zA-Z][\w]*(\.[\w]+)+$/.test(a.package)) throw invalid('package must be an Android package name');
        if (!APPS.some((x) => x.package === a.package)) throw fail('unavailable', 'No app with that package on this phone');
        return null;
      },
      'apps.webInstalled': () => [],
      'android.usage.stats': (a) => APPS.filter((x) => x.usageMs > 0 && x.lastUsed >= a.sinceMs && x.lastUsed <= a.untilMs).map((x) => ({ package: x.package, foregroundMs: x.usageMs, lastUsed: x.lastUsed })),
      'android.accounts.listAll': () => [{ name: 'you@example.com', type: 'com.google' }, { name: 'Work', type: 'com.example.work' }],
      'android.accounts.add': (a) => { accounts.set(a.name, { periodicSeconds: 0 }); return { name: a.name, shownAs: a.name }; },
      'android.accounts.list': () => [...accounts].map(([name, v]) => ({ name, periodicSeconds: v.periodicSeconds })),
      'android.accounts.remove': (a) => { if (!accounts.delete(a.name)) throw invalid('no such account'); return null; },
      'android.accounts.requestSync': (a) => { if (!accounts.has(a.name)) throw invalid('no such account'); return null; },
      'android.accounts.setPeriodicSync': (a) => {
        if (!accounts.has(a.name)) throw invalid('no such account');
        accounts.get(a.name).periodicSeconds = a.seconds;
        return null;
      },

      // clipboard, device, system (SystemStatsModule.kt, DeviceIdSpec.kt).
      'clipboard.readText': () => ({ text: 'Sample clipboard text' }),
      'clipboard.watchStart': () => null,
      'clipboard.watchStop': () => null,
      'device.id': () => deviceIdValue,
      'system.stats': () => ({
        memory: { total: 8e9, available: 3e9, low: false },
        thermal: { status: 'none', headroom: 0.4 },
        battery: { level: 82, charging: false, tempC: 29.5, currentMa: -210 },
        storage: { total: 128e9, free: 41e9 },
        cpuFreq: [1800000, 1800000],
      }),

      // audio (AudioModule.kt, AudioSpec.kt): streams and ringer modes are words; device types are words too.
      'audio.getVolumes': () => copy(volumes),
      'audio.setVolume': (a) => {
        const v = volumes[a.stream];
        if (!v) throw invalid('stream must be one of music, ring, alarm, notification, voiceCall');
        if (!Number.isInteger(a.value)) throw invalid('value must be a whole number');
        v.value = Math.min(v.max, Math.max(0, a.value));
        return { value: v.value, max: v.max };
      },
      'audio.getRingerMode': () => ({ mode: ringer }),
      'audio.setRingerMode': (a) => {
        if (!['normal', 'vibrate', 'silent'].includes(a.mode)) throw invalid('mode must be normal, vibrate or silent');
        ringer = a.mode;
        return { mode: ringer };
      },
      'audio.devices': () => [
        { id: '1', type: 'speaker', name: 'Phone speaker' },
        { id: '2', type: 'bluetooth', name: 'Sample headphones' },
      ],
      'audio.route': (a) => {
        if (!['speaker', 'earpiece', 'bluetooth', 'default'].includes(a.target)) throw invalid('target must be speaker, earpiece, bluetooth or default');
        return { target: a.target };
      },

      // torch (TorchModule.kt): one brightness level on this sample phone.
      'torch.state': () => ({ available: true, on: torchOn, maxLevel: 1 }),
      'torch.set': (a) => {
        if (a.level !== undefined && (a.level < 1 || a.level > 1)) throw invalid('level must be 1 to 1');
        torchOn = !!a.on;
        return { on: torchOn, level: a.level ?? 1, maxLevel: 1 };
      },
      // dnd (DndSpec.kt).
      'dnd.state': () => ({ filter: dnd.filter, accessGranted: true }),
      'dnd.set': (a) => {
        if (!['all', 'priority', 'alarms', 'none'].includes(a.filter)) throw invalid('filter must be all, priority, alarms or none');
        dnd.filter = a.filter;
        return { filter: dnd.filter };
      },
      'dnd.requestAccess': () => ({ accessGranted: true }),
      // display (DisplayModule.kt).
      'display.keepScreenOn': () => null,
      'display.setOrientation': (a) => {
        if (!['any', 'natural', 'portrait', 'landscape', 'portrait-primary', 'portrait-secondary', 'landscape-primary', 'landscape-secondary'].includes(a.orientation)) {
          throw invalid('orientation must be any, natural, portrait, landscape, portrait-primary, portrait-secondary, landscape-primary or landscape-secondary');
        }
        return null;
      },
      'display.print': () => null,
      'android.display.secure': () => null,
      'android.display.hideOverlays': () => null,

      // wifi (WifiModule.kt, WifiSpec.kt): security words, band names, strongest first.
      'wifi.info': () => ({ ssid: 'Sample Home', bssid: '02:00:00:00:00:01', rssi: -48, linkSpeed: 86 }),
      'wifi.scan': () => ({
        fresh: true,
        networks: [
          { ssid: 'Sample Home', bssid: '02:00:00:00:00:01', level: -48, frequency: 5180, band: '5 GHz', security: 'wpa2' },
          { ssid: 'Example Guest', bssid: '02:00:00:00:00:02', level: -61, frequency: 2437, band: '2.4 GHz', security: 'wpa2' },
          { ssid: 'Cafe Sample', bssid: '02:00:00:00:00:03', level: -74, frequency: 2412, band: '2.4 GHz', security: 'open' },
        ],
      }),
      'wifi.openPanel': () => null,
      'wifi.suggest': (a) => {
        if (!a.ssid) throw invalid('ssid must be 1 to 32 bytes');
        if (suggested.has(a.ssid)) return { status: 'duplicate' };
        suggested.add(a.ssid);
        return { status: 'added' };
      },

      // sensors (SensorSpec.kt, StepStore.kt).
      'sensors.list': () => sensorList.map(copy),
      'sensors.subscribe': (a) => {
        if (!sensorList.some((s) => s.type === a.type)) throw invalid('type must be a sensor from sensors.list; rateHz a number');
        if (a.rateHz !== undefined && !Number.isFinite(a.rateHz)) throw invalid('type must be a sensor from sensors.list; rateHz a number');
        if (sensorSubs.size >= 4) throw fail('in_use', 'At most 4 sensors at a time');
        const rate = Math.min(50, Math.max(1, Math.round(a.rateHz ?? 5)));
        const id = `s${sensorSeq++}`;
        sensorSubs.set(id, a.type);
        const tick = () => {
          if (!sensorSubs.has(id)) return;
          emit('sensors.reading', { id, type: a.type, values: sensorValues(a.type, now()), timestamp: now() });
          later(tick, 1000 / rate);
        };
        later(tick, 1000 / rate);
        return { id };
      },
      'sensors.unsubscribe': (a) => { sensorSubs.delete(a.id); return null; },
      'sensors.stepsToday': () => {
        const t = now();
        const minutes = Math.round((t - dayStart(t)) / 60000);
        return {
          today: minutes * 4,
          days: Array.from({ length: 7 }, (_, i) => {
            const d = new Date(dayStart(t) - i * DAY);
            return { date: `${d.getFullYear()}-${pad2(d.getMonth() + 1)}-${pad2(d.getDate())}`, steps: 4000 + ((i * 731) % 5000) };
          }),
        };
      },

      // location (LocationModule.kt, LocationSpec.kt, GeofenceSpec.kt): watches need a location foreground session.
      'location.watchBackground': (a) => {
        if (!locationSession) throw fail('failed', 'start a location foreground session first (foreground.start type location)');
        if (a.intervalMs < 10000 || a.intervalMs > 3600000) throw invalid('intervalMs must be from 10000 to 3600000');
        if (a.minDistanceM !== undefined && (a.minDistanceM < 0 || a.minDistanceM > 100000)) throw invalid('minDistanceM must be from 0 to 100000');
        if (watches.size >= 4) throw fail('in_use', 'at most 4 watches; stop one first');
        const watchId = `w${watchSeq++}`;
        watches.set(watchId, true);
        const tick = () => {
          if (!watches.has(watchId)) return;
          emit('location.fix', { watchId, ...walkAt(now()), time: now(), provider: 'gps' });
          later(tick, a.intervalMs);
        };
        later(tick, a.intervalMs);
        return { watchId };
      },
      'location.watchStop': (a) => {
        if (!watches.delete(a.watchId)) throw invalid('no such watch');
        return null;
      },
      'location.geofenceAdd': (a) => {
        if (geofences.size >= 20) throw fail('in_use', 'at most 20 geofences; remove one first');
        geofences.set(a.id, { id: a.id, lat: a.lat, lng: a.lng, radiusM: a.radiusM, expiresAt: a.expiresMs ? now() + a.expiresMs : 0 });
        return null;
      },
      'location.geofenceRemove': (a) => {
        if (!geofences.delete(a.id)) throw invalid('no such geofence');
        return null;
      },
      'location.geofenceList': () => [...geofences.values()].map(copy),

      // speech (SpeechModule.kt): ids are text; the answer is the id.
      'speech.speak': (a) => {
        if (!a.text) throw invalid('text must not be empty');
        if (a.lang !== undefined && !/^[a-z]{2,3}(-[A-Za-z0-9]{2,8})*$/.test(a.lang)) throw invalid('lang must look like en-US');
        const id = a.id || `sp${sensorSeq++}`;
        const ss = root.speechSynthesis;
        const U = root.SpeechSynthesisUtterance;
        if (ss && U) {
          const u = new U(a.text);
          if (a.lang) u.lang = a.lang;
          if (a.rate) u.rate = a.rate;
          if (a.pitch) u.pitch = a.pitch;
          u.onend = () => emit('speech.done', { id });
          u.onerror = (e) => emit('speech.error', { id, code: String(e.error || 'failed') });
          ss.speak(u);
        } else {
          later(() => emit('speech.done', { id }), 800 + a.text.length * 60);
        }
        return { id };
      },
      'speech.stop': () => { root.speechSynthesis?.cancel?.(); return null; },
      // Listening, a partial text, then what the user chose. finish keeps the words heard so far, cancel drops them (SpeechModule.kt).
      'speech.recognize': (a) => {
        if (a.lang !== undefined && !/^[A-Za-z]{2,3}(-[A-Za-z0-9]{2,8})*$/.test(a.lang)) throw invalid('lang must look like en-US');
        if (listening) throw fail('in_use', 'Already listening');
        return new Promise((resolve, reject) => {
          const end = (settle) => (v) => { if (listening === mine) { listening = null; settle(v); } };
          const mine = { text: '', done: end(resolve), stop: end(reject) };
          listening = mine;
          ask('Listen for speech', 'The app listens for one sentence', ['Heard something', 'Heard nothing', 'Cancelled']).then((r) => {
            if (listening !== mine) return;
            if (r === 'cancel') { mine.stop(fail('cancelled', 'Listening was cancelled')); return; }
            emit('speech.listening', {});
            if (r === 'fail') { later(() => mine.done({ text: '', alternatives: [] }), 1500); return; }
            later(() => { if (listening === mine) { mine.text = 'Remind me to'; emit('speech.partial', { text: mine.text }); } }, 700);
            later(() => mine.done({ text: 'Remind me to buy milk', alternatives: ['Remind me to buy silk'] }), 1800);
          }, mine.stop);
        });
      },
      'speech.finish': () => {
        if (listening?.text) listening.done({ text: listening.text, alternatives: [] });
        else listening?.done({ text: '', alternatives: [] });
        return null;
      },
      'speech.cancel': () => { listening?.stop(fail('cancelled', 'Listening was cancelled')); return null; },
      'speech.voices': () => [{ name: 'Sample voice', lang: 'en-US', offline: true }],

      // keystore (KeystoreModule.kt): EC_P256 signs (DER, SHA-256), AES_256 encrypts (AES-GCM). Keys stay in this frame.
      'keystore.generate': async (a) => {
        if (!/^[A-Za-z0-9_-]{1,64}$/.test(a.alias)) throw invalid('alias must be 1 to 64 letters, digits, _ or -');
        if (!['EC_P256', 'AES_256'].includes(a.alg)) throw invalid('alg must be EC_P256 or AES_256');
        if (keys.has(a.alias)) throw fail('in_use', `A key named ${a.alias} already exists`);
        if (a.alg === 'EC_P256') {
          const kp = await root.crypto.subtle.generateKey({ name: 'ECDSA', namedCurve: 'P-256' }, true, ['sign', 'verify']);
          keys.set(a.alias, { alg: a.alg, key: kp.privateKey });
          return { alias: a.alias, publicKeySpki: new Uint8Array(await root.crypto.subtle.exportKey('spki', kp.publicKey)) };
        }
        keys.set(a.alias, { alg: a.alg, key: await root.crypto.subtle.generateKey({ name: 'AES-GCM', length: 256 }, false, ['encrypt', 'decrypt']) });
        return { alias: a.alias };
      },
      'keystore.sign': async (a) => {
        const k = keyBy(a.alias, 'EC_P256');
        const raw = new Uint8Array(await root.crypto.subtle.sign({ name: 'ECDSA', hash: 'SHA-256' }, k.key, a.data));
        return { signature: rawToDer(raw) };
      },
      'keystore.encrypt': async (a) => {
        const k = keyBy(a.alias, 'AES_256');
        const iv = root.crypto.getRandomValues(new Uint8Array(12));
        return { iv, ciphertext: new Uint8Array(await root.crypto.subtle.encrypt({ name: 'AES-GCM', iv }, k.key, a.data)) };
      },
      'keystore.decrypt': async (a) => {
        const k = keyBy(a.alias, 'AES_256');
        try {
          return { data: new Uint8Array(await root.crypto.subtle.decrypt({ name: 'AES-GCM', iv: a.iv }, k.key, a.ciphertext)) };
        } catch (e) {
          throw invalid('The data does not match this key');
        }
      },
      'keystore.list': () => [...keys.keys()],
      'keystore.delete': (a) => { keys.delete(a.alias); return null; },

      // ble.* and android.ble.* (BluetoothModule.kt, BleCentral.kt, BleAdapter.kt). Real radio answers when "ble." is real.
      'ble.state': () => clean({
        available: true, enabled: true, emulator: false, leSupported: true, advertisingSupported: true,
        offloadedFiltering: false, offloadedScanBatching: false, multipleAdvertisement: true,
      }),
      'android.ble.enable': () => ({ enabled: true }),
      'android.ble.bonded': () => [{
        deviceId: 'C0:DE:00:00:00:01', address: 'C0:DE:00:00:00:01', name: 'Heart rate monitor', alias: '', bondState: 'bonded', type: 'le',
      }],
      'android.ble.createBond': (a) => { bleBy(a.deviceId); return null; },
      'android.ble.removeBond': (a) => { bleBy(a.deviceId); return null; },
      'ble.scanStart': (a) => { bleScanStart(a); return null; },
      'ble.scanStop': () => { bleScanToken = null; return null; },
      'ble.connect': (a) => {
        const d = bleBy(a.deviceId);
        if (!d.connectable) throw fail('unsupported', 'connect failed');
        later(() => { bleConnected.add(d.deviceId); emit('ble.connection', { deviceId: d.deviceId, connected: true, status: 0 }); }, 300);
        return null;
      },
      'ble.disconnect': (a) => {
        const d = bleBy(a.deviceId);
        bleConnected.delete(d.deviceId);
        for (const key of [...bleNotify.keys()]) if (key.startsWith(`${d.deviceId}/`)) bleNotify.delete(key);
        later(() => emit('ble.connection', { deviceId: d.deviceId, connected: false, status: 0 }), 100);
        return null;
      },
      'ble.discover': (a) => { bleNeedLink(a.deviceId); return null; },
      'ble.services': (a) => {
        const d = bleNeedLink(a.deviceId);
        return { services: d.kind ? bleServices(d.kind) : [] };
      },
      'ble.read': (a) => {
        const d = bleNeedLink(a.deviceId);
        const c = bleChar(d, a.service, a.characteristic);
        if (!c || !(c.properties & PROP.read)) throw fail('unsupported', 'read failed');
        if (d.kind === 'bulb') return { data: new Uint8Array([bleBulb.on, bleBulb.brightness]) };
        if (d.kind === 'therm') return { data: new Uint8Array([0x60, 0x09]) };
        if (d.kind === 'hr' && c.uuid === fullUuid('2a38')) return { data: new Uint8Array([1]) };
        return { data: enc.encode('Sample Co') };
      },
      'ble.write': (a) => {
        const d = bleNeedLink(a.deviceId);
        const c = bleChar(d, a.service, a.characteristic);
        if (!c || !(c.properties & (PROP.write | PROP.writeNoResponse))) throw fail('unsupported', 'write failed');
        bleBulb.on = a.data[0] ? 1 : 0;
        bleBulb.brightness = a.data[1] ?? bleBulb.brightness;
        return null;
      },
      'ble.notifyStart': (a) => {
        const d = bleNeedLink(a.deviceId);
        const c = bleChar(d, a.service, a.characteristic);
        if (!c || !(c.properties & (PROP.notify | PROP.indicate))) throw fail('unsupported', 'notify failed');
        const key = `${d.deviceId}/${c.service}/${c.characteristic}`;
        if (bleNotify.has(key)) return null;
        const token = {};
        bleNotify.set(key, token);
        const every = d.kind === 'hr' ? 1000 : 2000;
        const tick = () => {
          if (bleNotify.get(key) !== token) return;
          emit('ble.characteristic', { deviceId: d.deviceId, service: c.service, characteristic: c.characteristic, data: bleNotifyPayload(d, now()) });
          later(tick, every);
        };
        later(tick, every);
        return null;
      },
      'ble.notifyStop': (a) => {
        const d = bleNeedLink(a.deviceId);
        const c = bleChar(d, a.service, a.characteristic);
        if (c) bleNotify.delete(`${d.deviceId}/${c.service}/${c.characteristic}`);
        return null;
      },
      'ble.readRssi': (a) => ({ rssi: bleNeedLink(a.deviceId).rssi }),
      'android.ble.requestMtu': (a) => { bleNeedLink(a.deviceId); return { mtu: Math.min(517, a.mtu ?? 23) }; },
      'android.ble.connectionPriority': (a) => { bleNeedLink(a.deviceId); return null; },
      'android.ble.setPhy': (a) => { bleNeedLink(a.deviceId); return { txPhy: a.txPhy ?? 1, rxPhy: a.rxPhy ?? 1 }; },
      'android.ble.refreshCache': (a) => { bleNeedLink(a.deviceId); return { refreshed: true }; },
      'android.ble.reliableWriteBegin': (a) => { bleNeedLink(a.deviceId); return null; },
      'android.ble.reliableWriteExecute': (a) => { bleNeedLink(a.deviceId); return null; },
      'android.ble.reliableWriteAbort': (a) => { bleNeedLink(a.deviceId); return null; },

      // auth (AuthModule.kt, AuthSpec): the redirect is <scheme>:/cb/<nonce>; a started sign-in needs a prepared nonce.
      'auth.prepare': (a) => {
        const mode = a.redirect ?? 'scheme';
        if (mode !== 'scheme' && mode !== 'loopback') throw invalid('redirect must be "scheme" or "loopback"');
        const nonce = hex(16);
        const prefix = mode === 'loopback' ? 'http://localhost:53535' : 'app.barebone.auth:';
        authNonces.set(nonce, `${prefix}/cb/${nonce}`);
        return { nonce, redirectUri: authNonces.get(nonce) };
      },
      'auth.start': async (a) => {
        if (a.url.length > 8192) throw invalid('url is too long');
        let u;
        try { u = new URL(a.url); } catch (e) { throw invalid('url must use https'); }
        if (u.protocol !== 'https:') throw invalid('url must use https');
        if (!/^[0-9a-f]{32}$/.test(a.nonce)) throw invalid('nonce is not valid');
        const redirect = authNonces.get(a.nonce);
        if (!redirect) throw invalid('Sign-in was not prepared, or it already ran or expired');
        authNonces.delete(a.nonce);
        const state = u.searchParams.get('state') || a.nonce;
        const r = await ask(`Sign in at ${u.host}?`, 'The sign-in page opens in the app', ['Signed in', 'Sign-in failed', 'Closed']);
        if (r === 'cancel') throw fail('cancelled', 'Sign-in was closed or timed out');
        if (r === 'fail') return { url: `${redirect}?error=access_denied&state=${encodeURIComponent(state)}` };
        return { url: `${redirect}?code=sample-code&state=${encodeURIComponent(state)}` };
      },

      // intents (IntentsModule.kt): resultCode is the word ok or cancelled; a cancel is an answer, not an error.
      'android.intents.open': (a) => {
        if (!a.url) throw invalid('url required');
        let u;
        try { u = new URL(a.url); } catch (e) { throw invalid('invalid url'); }
        if (!['https:', 'http:', 'mailto:', 'tel:', 'sms:'].includes(u.protocol)) throw invalid('scheme not allowed');
        return null;
      },
      'android.intents.share': (a) => {
        if (!a.text && !a.url && !(a.files && a.files.length)) throw invalid('nothing to share');
        for (const f of a.files || []) {
          if (f.data === undefined) throw invalid('file 0 has no data (bytes)');
          if (f.data.byteLength > 5 * 1024 * 1024) throw invalid('file 0 is too large');
        }
        return null;
      },
      'android.intents.start': () => null,
      'android.intents.startForResult': async (a) => {
        const r = await ask(`Start ${a.action}?`, a.data || a.type || 'An app will open', ['Came back with a result', 'Failed', 'Cancelled']);
        if (r === 'fail') throw fail('failed', 'The app could not give a result');
        if (r === 'cancel') return { resultCode: 'cancelled', items: [] };
        return { resultCode: 'ok', data: 'sample-result', items: [{ id: 'i1', name: 'sample.txt', mime: 'text/plain', size: 10 }] };
      },

      // nfc (NfcModule.kt): the tag ids are hex text; a read that gets no tag is a cancel.
      'nfc.read': async () => {
        const r = await ask('Read an NFC tag?', 'Hold a tag to the back of the phone', ['Tag read', 'No tag', 'Cancelled']);
        if (r !== 'succeed') throw fail('cancelled', 'NFC read cancelled or unavailable');
        return { idHex: SAMPLE_TAG.idHex, ndefText: 'Sample tag' };
      },
      'nfc.scanStart': () => {
        if (nfcScanning) return null;
        const token = {};
        nfcScanning = token;
        later(() => {
          if (nfcScanning !== token) return;
          nfcScanning = null;
          nfcTags.add(SAMPLE_TAG.tagId);
          emit('nfc.tag', { tagId: SAMPLE_TAG.tagId, idHex: SAMPLE_TAG.idHex, techs: ['NfcA', 'Ndef'], ndef: ndefSample() });
        }, 2000);
        return null;
      },
      'nfc.scanStop': () => { nfcScanning = null; return null; },
      'nfc.writeNdef': (a) => {
        if (!nfcTags.has(a.tagId)) throw invalid('unknown tag; call nfc.scanStart and tap a tag');
        const bytes = a.records.reduce((n, r) => n + (r.text ? enc.encode(r.text).length + 3 : r.url ? r.url.length + 1 : 0), 0);
        return { bytes, formatted: false };
      },
      'nfc.makeReadOnly': (a) => {
        if (!nfcTags.has(a.tagId)) throw invalid('unknown tag; call nfc.scanStart and tap a tag');
        return null;
      },

      // Foreground, pip, media session, tiles and widgets: remembered, and answered as the phone does.
      'foreground.start': (a) => { if (a.type === 'location') locationSession = true; return null; },
      'foreground.update': () => null,
      'foreground.stop': () => { locationSession = false; return null; },
      'foreground.visible': () => ({ visible: true }),
      'background.done': () => null,
      'pip.enter': () => null,
      'pip.setAuto': () => null,
      'media.setMetadata': (a) => ({ artwork: !!a.artworkUrl }),
      'media.setState': () => null,
      'media.setActions': () => null,
      'media.release': () => null,
      'android.tiles.request': () => ({ slot: 1, added: true }),
      'android.tiles.update': () => null,
      'android.tiles.release': () => null,
      'widgets.update': (a) => {
        const id = a.id || `w${widgets.size + 1}`;
        widgets.set(id, { id, title: a.title });
        return null;
      },
      'widgets.remove': (a) => {
        if (a.id === undefined) widgets.clear();
        else widgets.delete(a.id);
        return null;
      },
      'widgets.list': () => [...widgets.values()].map(copy),

      // Lists the phone has nothing in: an empty list, not a refusal.
      'usb.list': () => [],
      'develop.list': () => [],
    };

    /** Helpers used by the handlers. */
    function page(list, a, dflt) {
      const limit = a.limit ?? dflt;
      const offset = a.offset ?? 0;
      if (!Number.isInteger(limit) || limit < 1 || limit > 50000 || !Number.isInteger(offset) || offset < 0 || offset > 50000) throw invalid('limit must be 1 to 50000 and offset 0 to 50000');
      return list.slice(offset, offset + limit);
    }
    function pageList(list, limit) { return list.slice(0, limit); }
    function e164Of(raw) {
      if (!/^\+[1-9]\d{6,14}$|^\d{7,15}$/.test(raw)) throw invalid('Refusing MMI/USSD or non E.164 number');
      return raw;
    }
    function requireCall() {
      if (!activeCall) throw invalid('no active call');
    }
    function mediaRow(m) {
      return clean({
        id: m.id, name: m.name, mime: m.mime, size: m.size, width: m.width, height: m.height,
        durationMs: m.durationMs, dateTaken: m.dateTaken, album: m.album,
      });
    }
    function mediaItem(a) {
      const list = a.kind === 'video' ? videos : photos;
      if (!['images', 'video', 'audio'].includes(a.kind)) throw invalid('kind must be images, video or audio; limit 1 to 500; since and offset whole numbers');
      const item = list.find((x) => x.id === String(a.id));
      if (!item) throw invalid('No item with that id');
      return item;
    }
    async function pictureFor(item, size) {
      const key = `${item.id}/${item.kind}/${size}`;
      if (!pictureCache.has(key)) {
        const label = item.label || `Video ${item.id}`;
        pictureCache.set(key, await picture(label, size, size, 20 + Number(item.id) * 27, 'image/jpeg'));
      }
      return copy(pictureCache.get(key));
    }
    function keyBy(alias, alg) {
      const k = keys.get(alias);
      if (!k) throw invalid(`No key named ${alias}`);
      if (k.alg !== alg) throw invalid(`${alias} is not a ${alg} key`);
      return k;
    }
    /** WebCrypto gives an ECDSA signature as r||s; the launcher gives the DER form (SHA256withECDSA). */
    function rawToDer(raw) {
      const part = (x) => {
        let i = 0;
        while (i < x.length - 1 && x[i] === 0) i++;
        const v = x.slice(i);
        return v[0] & 0x80 ? [0, ...v] : [...v];
      };
      const r = part(raw.slice(0, raw.length / 2));
      const s = part(raw.slice(raw.length / 2));
      const body = [0x02, r.length, ...r, 0x02, s.length, ...s];
      return new Uint8Array([0x30, body.length, ...body]);
    }
    /** A tag with one text record, as NdefPayloads.kt reads it: TNF 1, type "T", status byte, language, text. */
    function ndefSample() {
      const text = enc.encode('Sample tag');
      return { writable: true, maxSize: 504, canMakeReadOnly: true, records: [{ tnf: 1, type: 'T', payload: new Uint8Array([2, ...enc.encode('en'), ...text]) }] };
    }
    function grepFiles(a) {
      const base = rel(a.path);
      if (!exists(base)) throw invalid('path not found');
      const context = a.context ?? 0;
      if (context < 0 || context > 5) throw invalid('context must be 0 to 5');
      const max = a.maxResults ?? 200;
      if (max < 1) throw invalid('maxResults must be 1 or more');
      const regex = a.regex ?? true;
      let re;
      try {
        re = new RegExp(regex ? a.pattern : a.pattern.replace(/[.*+?^${}()|[\]\\]/g, '\\$&'), a.ignoreCase ? 'i' : '');
      } catch (e) {
        throw invalid('invalid pattern');
      }
      const glob = a.glob ? globRe(a.glob) : null;
      const prefix = base ? `${base}/` : '';
      const matches = [];
      for (const k of walk(base)) {
        const r = k.slice(prefix.length);
        if (!a.hidden && hiddenPath(r)) continue;
        if (glob && !glob.test(r.split('/').pop())) continue;
        const f = files.get(k);
        if (!isText(f.mime)) continue;
        const lines = dec.decode(f.data).split('\n');
        lines.forEach((text, i) => {
          if (!re.test(text)) return;
          const row = { path: abs(k), line: i + 1, text };
          if (context) {
            const before = lines.slice(Math.max(0, i - context), i);
            const after = lines.slice(i + 1, i + 1 + context);
            if (before.length) row.before = before;
            if (after.length) row.after = after;
          }
          matches.push(row);
        });
      }
      return { matches: matches.slice(0, Math.min(max, 2000)), truncated: matches.length > Math.min(max, 2000) };
    }

    const ready = (async () => {
      const t = now();
      seedCalendar(t);
      seedSms(t);
      put('Pictures/sunset.png', await picture('sunset', 640, 480, 30), 'image/png', t - 2 * DAY);
      put('Pictures/cat.png', await picture('cat', 640, 480, 170), 'image/png', t - DAY);
      for (const p of photos) pictureCache.set(`${p.id}/images/1024`, await picture(p.label, 320, 240, 20 + Number(p.id) * 27));
      put('Documents/notes.md', enc.encode('# Notes\n\n- Buy milk\n- Call the dentist\n- Plan the trip\n'), 'text/markdown', t - 3 * HOUR);
      put('Documents/shopping.txt', enc.encode('milk\nbread\neggs\n'), 'text/plain', t - 5 * HOUR);
      put('Documents/budget.csv', enc.encode('month,spent\njan,420\nfeb,388\nmar,455\n'), 'text/csv', t - 6 * DAY);
      put('Documents/settings.json', enc.encode('{"theme":"light","units":"metric"}\n'), 'application/json', t - 9 * DAY);
      put('Download/todo.txt', enc.encode('Renew passport\nWater the plants\n'), 'text/plain', t - HOUR);
      put('Music/readme.txt', enc.encode('Put songs here.\n'), 'text/plain', t - 30 * DAY);
      for (const n of notes) posted.delete(n.key);
    })();

    const invoke = async (m, args = {}) => {
      args = copy(args || {});
      if (gated.has(m) && !allowed.has(m)) throw fail('not_granted', `${m} needs a capability the app does not declare`);
      if (realFor(m)) return opts.callReal(m, args);
      await ready;
      const h = H[m];
      if (!h) throw fail('unavailable', `${m} ${NOT_HERE}`);
      return copy(await h(args));
    };

    const subscribe = (event, cb) => {
      if (!subs.has(event)) subs.set(event, new Set());
      subs.get(event).add(cb);
      if (event === 'android.sms.received') {
        first('sms', () => later(() => {
          const m = addMessage(contacts[0].phones[0], 'See you at six?', 1, { read: false });
          emit('android.sms.received', { from: m.address, body: m.body, timestamp: m.date });
        }, 3000));
      }
      if (event === 'android.notifications.posted') {
        first('notes', () => later(() => {
          const n = { key: '0|com.example.bank|3|sample3', package: 'com.example.bank', appLabel: 'Bank', title: 'Payment received', text: 'A sample payment came in', time: now() };
          notes.push(n);
          emit('android.notifications.posted', { ...n, ongoing: false, redacted: false, actions: [] });
        }, 5000));
      }
      return () => { subs.get(event)?.delete(cb); };
    };

    /** A real BLE event from the Agent (`real-event`): only then do ble.* events come when "ble." is real. */
    const deliver = (name, payload) => emit(name, payload);
    const isReal = (m) => realFor(m);

    /** The sample PaymentRequest and geolocation, for the window the frame runs in. Only the ones the build's manifest declares. */
    function install(win) {
      const nav = win.navigator;
      // The WebView host turns Payment Request off unless the app declares payments.request: then the API is simply absent.
      if (!declared('payments.request')) {
        Object.defineProperty(win, 'PaymentRequest', { value: undefined, configurable: true, writable: true });
      } else {
        win.PaymentRequest = SamplePaymentRequest;
      }
      // Same track as location.watchBackground: navigator.geolocation answers with the walk round the square.
      const geoWatch = new Set();
      const position = (t) => {
        const p = walkAt(t);
        return { coords: { latitude: p.lat, longitude: p.lng, accuracy: p.accuracy, altitude: p.altitude, altitudeAccuracy: 4, heading: p.bearing, speed: p.speed }, timestamp: t };
      };
      const geo = {
        getCurrentPosition(ok) { later(() => ok(position(now())), 0); },
        watchPosition(ok) {
          const id = watchSeq++;
          const tick = () => { if (!geoWatch.has(id)) return; ok(position(now())); later(tick, 1000); };
          geoWatch.add(id);
          later(tick, 0);
          return id;
        },
        clearWatch(id) { geoWatch.delete(id); },
      };
      try { Object.defineProperty(nav, 'geolocation', { value: geo, configurable: true }); } catch (e) { /* no navigator here */ }
    }
    const domError = (name, message) => (root.DOMException ? new root.DOMException(message, name) : Object.assign(new Error(message), { name }));
    /** Payment Request as the WebView gives it: an EventTarget, with errors that are DOMExceptions, not bridge errors. */
    class SamplePaymentRequest extends (root.EventTarget || Object) {
      constructor(methodData, details, options = {}) {
        super();
        if (!Array.isArray(methodData) || methodData.length === 0) throw new TypeError('methodData is required');
        if (!details?.total?.amount) throw new TypeError('details.total is required');
        this.id = details.id || hex(8);
        this.details = details;
        this.options = options;
        this.shippingAddress = null;
        this.shippingOption = null;
        this.shippingType = null;
        this.shown = false;
        this.done = false;
        this.rejectShow = null;
      }
      canMakePayment() { return Promise.resolve(true); }
      hasEnrolledInstrument() { return Promise.resolve(true); }
      show() {
        if (this.shown) return Promise.reject(domError('InvalidStateError', 'show() was already called'));
        this.shown = true;
        const { currency, value } = this.details.total.amount;
        return new Promise((resolve, reject) => {
          this.rejectShow = reject;
          ask(`Pay ${currency} ${value}?`, this.details.total.label || this.details.id || 'Payment', ['Payment succeeded', 'Payment failed', 'User cancelled']).then((r) => {
            if (this.done) return;
            if (r === 'cancel') return reject(domError('AbortError', 'The payment was cancelled'));
            // A failed payment on Android rejects show() with an OperationError (the payment app reports it to the page).
            if (r === 'fail') return reject(domError('OperationError', 'The payment failed'));
            const o = this.options;
            const requestId = this.id;
            const methodName = 'https://sample.example/pay';
            this.done = true;
            resolve({
              requestId,
              methodName,
              details: { sample: true },
              payerName: o.requestPayerName ? PAYER.name : null,
              payerEmail: o.requestPayerEmail ? PAYER.email : null,
              payerPhone: o.requestPayerPhone ? PAYER.phone : null,
              shippingAddress: o.requestShipping ? PAYER.address : null,
              shippingOption: o.requestShipping ? 'standard' : null,
              complete: () => Promise.resolve(),
              retry: () => Promise.resolve(),
              toJSON: () => ({ requestId, methodName }),
            });
          }, reject);
        });
      }
      abort() {
        if (!this.shown || this.done) return Promise.reject(domError('InvalidStateError', 'The request cannot be aborted now'));
        this.done = true;
        this.rejectShow?.(domError('AbortError', 'The payment was aborted'));
        return Promise.resolve();
      }
    }

    return { invoke, subscribe, deliver, isReal, install };
  };

  const mock = (opts) => make(opts || {});
  mock.error = fail;
  root.__bareboneMock = mock;
})();
