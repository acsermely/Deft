// The draft frame's sample phone (apps/draft/__boot/mock.js) under bun. Every catalog method answers with the fields its
// `returns` promises (or a proper refusal); the values are the ones the real launcher's Kotlin modules answer (each test
// names its file), so an app built against Preview works on the phone. Also: the capability gate, the dialogs, payments,
// the BLE sample and real forwarding, and that checks never ask. Time is injected (`later`, `now`), so nothing waits.
// Run with `bun test ./scripts/draft-mock.test.ts`.
import { readFileSync } from 'node:fs';
import { resolve } from 'node:path';
import { test, expect } from 'bun:test';

// mock.js is a classic script: it assigns `self.__bareboneMock` and touches no DOM at load time.
const g = globalThis as any;
g.self ??= globalThis;
(0, eval)(readFileSync(resolve(import.meta.dir, '../apps/draft/__boot/mock.js'), 'utf8'));
const makeMock: any = g.__bareboneMock;

const CATALOG = JSON.parse(readFileSync(resolve(import.meta.dir, '../android/app/src/main/assets/agent/bridge-catalog.json'), 'utf8'));
const T0 = Date.UTC(2026, 11, 24, 10, 0, 0);
const HOUR = 3600000;
const DAY = 24 * HOUR;
const ROOT = '/storage/emulated/0';
const DOCS = `${ROOT}/Documents`;
const HR = 'C0:DE:00:00:00:01';
const THERM = 'C0:DE:00:00:00:02';
const BULB = 'C0:DE:00:00:00:03';
const HEADPHONES = 'C0:DE:00:00:00:04';
const enc = new TextEncoder();
const dec = new TextDecoder();
const text = (bytes: Uint8Array) => dec.decode(bytes);

// A clock the tests move by hand: `later` queues work, `run(ms)` runs what is due, in 50 ms steps.
let clock = T0;
let timers: Array<{ at: number; fn: () => void }> = [];
const later = (fn: () => void, ms: number) => { timers.push({ at: clock + ms, fn }); };
const now = () => clock;
const run = (ms: number) => {
  for (let t = 0; t < ms; t += 50) {
    clock += 50;
    const due = timers.filter((x) => x.at <= clock).sort((a, b) => a.at - b.at);
    timers = timers.filter((x) => x.at > clock);
    for (const x of due) x.fn();
  }
};
const reset = () => { clock = T0; timers = []; };

/** The dialog answer: the first option ('succeed'), the second ('fail') or the last ('cancel'). */
const answer = (id: string) => async (_title: string, _detail: string, options: Array<{ id: string }>) => (id === 'last' ? options[options.length - 1].id : options.find((o) => o.id === id)?.id);

const phone = (o: Record<string, any> = {}) => { reset(); return makeMock({ now, later, choose: answer('succeed'), ...o }); };
const allCaps: string[] = Object.keys(CATALOG.capabilities);
const allMethods: string[] = allCaps.flatMap((c) => CATALOG.capabilities[c].methods || []);
const everything = () => phone({ allowed: allMethods, gated: allMethods, capabilities: allCaps });
/** The link-bound BLE calls answer only on a connected device, so the every-method run connects the two that can. */
const connectBle = async (p: any) => {
  for (const deviceId of [HR, BULB, THERM]) await p.invoke('ble.connect', { deviceId });
  run(400);
};

const refusalCodes = new Set(['unsupported', 'not_granted', 'denied', 'invalid_args', 'cancelled', 'failed', 'unavailable', 'os_permission_missing', 'needs_foreground', 'in_use']);
const expectErr = async (p: Promise<unknown>, code: string) => {
  let caught: any = null;
  try { await p; } catch (e) { caught = e; }
  expect(caught).not.toBeNull();
  expect(caught.code).toBe(code);
  return caught;
};

// ---- Shapes: the same reading of `returns` the Agent's docs use: `{a, b?: t}`, `T[]`, `string`, `bytes`, `null`.
const topKeys = (body: string) => {
  const keys: Array<{ name: string; optional: boolean }> = [];
  let depth = 0;
  let cur = '';
  for (const ch of body) {
    if ('{[('.includes(ch)) depth++;
    if ('}])'.includes(ch)) depth--;
    if (ch === ',' && depth === 0) { keys.push(cur); cur = ''; } else cur += ch;
  }
  if (cur.trim()) keys.push(cur);
  return keys.map((part) => {
    const name = part.split(':')[0].trim();
    return { name: name.replace(/\?$/, ''), optional: name.endsWith('?') };
  });
};
const checkShape = (value: any, ret: string | undefined, where: string) => {
  if (!ret) return;
  if (ret === 'null') { expect([where, value]).toEqual([where, null]); return; }
  if (ret.endsWith('[]')) {
    expect([where, Array.isArray(value)]).toEqual([where, true]);
    if (value.length) checkShape(value[0], ret.slice(0, -2), `${where}[0]`);
    return;
  }
  if (ret.startsWith('{')) {
    expect([where, typeof value === 'object' && value !== null]).toEqual([where, true]);
    const body = ret.slice(1, ret.lastIndexOf('}'));
    for (const k of topKeys(body)) {
      if (k.optional || !k.name) continue;
      expect([where, k.name in value]).toEqual([where, true]);
    }
    return;
  }
  if (ret === 'string') expect([where, typeof value]).toEqual([where, 'string']);
  if (ret === 'number') expect([where, typeof value]).toEqual([where, 'number']);
  if (ret === 'bytes') expect([where, value instanceof Uint8Array]).toEqual([where, true]);
};

// Methods the preview does not run (native-only: accessibility, IME, admin, USB, raw sockets, NFC card emulation,
// passkeys, push, the Bluetooth serial and BLE server/advertise sides, and the Agent's own develop module). Each is
// refused with "does not run in the preview" (unavailable), which the Agent reads as a warning.
const NOT_HERE = [
  'android.a11y.windowTree', 'android.a11y.perform', 'android.a11y.gesture', 'android.a11y.global', 'android.admin.lockNow', 'android.admin.status',
  'android.bluetooth.serial.connect', 'android.bluetooth.serial.write', 'android.bluetooth.serial.close', 'android.bluetooth.serial.status',
  'android.bluetooth.serial.listen', 'android.bluetooth.serial.listenStop', 'ble.readDescriptor', 'ble.writeDescriptor', 'ble.advertiseStart',
  'ble.advertiseStop', 'ble.serverAddService', 'ble.serverRemoveService', 'ble.serverClear', 'ble.serverNotify', 'ble.serverRespond',
  'develop.create', 'develop.import', 'develop.importAccess', 'develop.allowImport', 'develop.files', 'develop.read', 'develop.grep', 'develop.glob',
  'develop.write', 'develop.edit', 'develop.delete', 'develop.staged', 'develop.discard', 'develop.apply', 'develop.open', 'develop.logs',
  'android.ime.commitText', 'android.ime.deleteBefore', 'android.ime.sendKey', 'android.ime.setComposing', 'android.ime.finishComposing', 'android.ime.hide',
  'android.ime.switchKeyboard', 'android.ime.setHeight', 'net.discover', 'net.discoverStop', 'net.resolve', 'net.tcpConnect', 'net.tcpSend', 'net.udpSend',
  'net.udpListen', 'net.close', 'nfc.transceive', 'nfc.hceRegister', 'nfc.hceUnregister', 'nfc.hceRespond', 'passkeys.status', 'passkeys.create',
  'passkeys.get', 'android.nfc.payment.register', 'android.nfc.payment.unregister', 'android.nfc.payment.respond', 'push.register', 'push.unregister',
  'push.status', 'share.read', 'usb.requestPermission', 'usb.open', 'usb.close', 'usb.claimInterface',
  'usb.releaseInterface', 'usb.controlTransfer', 'usb.bulkTransfer', 'usb.interruptTransfer',
];

// The sample arguments the every-method run refuses on purpose, and why (each code is the one the Kotlin module gives).
const EXPECTED_REFUSALS: Record<string, string> = {
  'alarms.cancel': 'invalid_args', // "alarm not found": the sample id is not a scheduled alarm (AlarmsModule.kt)
  'android.accounts.requestSync': 'invalid_args', // "no such account": the earlier remove took it away (AccountsModule.kt)
  'android.accounts.setPeriodicSync': 'invalid_args',
  'android.calls.dtmf': 'invalid_args', // "no active call" (TelephonyModule.kt)
  'android.calls.end': 'invalid_args',
  'android.calls.hold': 'invalid_args',
  'android.notifications.open': 'invalid_args', // "no such notification": the earlier dismiss removed it (NotificationsModule.kt)
  'android.notifications.reply': 'invalid_args',
  'auth.start': 'invalid_args', // "nonce is not valid": the sample nonce was never prepared (AuthModule.kt)
  'calendar.delete': 'invalid_args', // "event not found" (CalendarModule.kt)
  'keystore.decrypt': 'invalid_args', // "The data does not match this key" (KeystoreModule.kt)
  'keystore.encrypt': 'invalid_args', // "No key named" (KeystoreModule.kt)
  'location.watchBackground': 'failed', // needs a location foreground session first (LocationModule.kt)
  'location.watchStop': 'invalid_args', // "no such watch" (LocationModule.kt)
  'nfc.makeReadOnly': 'invalid_args', // unknown tag (NfcModule.kt)
  'nfc.writeNdef': 'invalid_args',
};

// Plausible arguments for the methods whose names do not say enough; everything else gets a value by its type.
const OVERRIDE: Record<string, Record<string, any>> = {
  'contacts.search': { query: 'Contact' }, 'contacts.get': { id: '1' },
  'contacts.update': { id: '2', name: 'Contact B2' }, 'contacts.delete': { id: '26' },
  'calendar.listEvents': { start: T0 - DAY, end: T0 + 30 * DAY }, 'calendar.create': { calendarId: '1', title: 'Sample', dtStart: T0 + HOUR, dtEnd: T0 + 2 * HOUR },
  'calendar.update': { eventId: '2', title: 'Renamed' }, 'calendar.delete': { eventId: '99' },
  'android.sms.listMessages': { threadId: '1' }, 'android.sms.markRead': { id: '1' }, 'android.sms.delete': { id: '2' },
  'android.sms.send': { to: '+15550100', body: 'Hello' }, 'android.sms.sendMms': { to: '+15550100', data: new Uint8Array([1, 2]), mime: 'image/png' },
  'files.read': { path: `${DOCS}/notes.md` }, 'files.listDir': { path: DOCS }, 'files.stat': { path: `${DOCS}/notes.md` },
  'files.grep': { path: DOCS, pattern: 'milk' }, 'files.glob': { path: DOCS, pattern: '*.md' },
  'files.write': { path: `${DOCS}/sample.txt`, content: 'x' }, 'files.edit': { path: `${DOCS}/notes.md`, oldText: 'milk', newText: 'oat milk' },
  'files.append': { path: `${DOCS}/sample.txt`, content: 'y' }, 'files.mkdir': { path: `${DOCS}/New` },
  'files.copy': { from: `${DOCS}/shopping.txt`, to: `${DOCS}/copy.txt` }, 'files.move': { from: `${DOCS}/copy.txt`, to: `${DOCS}/moved.txt` },
  'files.rename': { path: `${DOCS}/moved.txt`, name: 'renamed.txt' }, 'files.delete': { path: `${DOCS}/renamed.txt` },
  'files.saveAs': { name: 'export.txt', data: new Uint8Array([65]), mime: 'text/plain' }, 'files.pickMedia': { mime: 'image/png' },
  'files.share': { path: `${DOCS}/notes.md` }, 'files.openWith': { path: `${DOCS}/notes.md` },
  'media.query': { kind: 'images' }, 'media.thumbnail': { id: '1', kind: 'images' }, 'media.read': { id: '1', kind: 'images' },
  'keystore.generate': { alias: 'shape_key', alg: 'EC_P256' }, 'keystore.sign': { alias: 'shape_key', data: new Uint8Array([1]) },
  'keystore.encrypt': { alias: 'shape_aes', data: new Uint8Array([1]) }, 'keystore.decrypt': { alias: 'shape_aes', iv: new Uint8Array(12), ciphertext: new Uint8Array(17) },
  'keystore.delete': { alias: 'shape_key' },
  'ble.connect': { deviceId: HR }, 'ble.disconnect': { deviceId: THERM }, 'ble.discover': { deviceId: HR }, 'ble.services': { deviceId: HR },
  'ble.read': { deviceId: HR, service: '180a', characteristic: '2a29' }, 'ble.readRssi': { deviceId: HR },
  'ble.notifyStart': { deviceId: HR, service: '180d', characteristic: '2a37' }, 'ble.notifyStop': { deviceId: HR, service: '180d', characteristic: '2a37' },
  'ble.write': { deviceId: BULB, service: 'fff0', characteristic: 'fff1', data: new Uint8Array([1, 200]) },
  'android.ble.createBond': { deviceId: HR }, 'android.ble.removeBond': { deviceId: HR },
  'android.ble.requestMtu': { deviceId: HR, mtu: 185 }, 'android.ble.connectionPriority': { deviceId: HR, priority: 'high' },
  'android.ble.setPhy': { deviceId: HR }, 'android.ble.refreshCache': { deviceId: HR },
  'android.ble.reliableWriteBegin': { deviceId: HR }, 'android.ble.reliableWriteExecute': { deviceId: HR }, 'android.ble.reliableWriteAbort': { deviceId: HR },
  'alarms.schedule': { triggerAt: T0 + HOUR, title: 'Tea', body: 'Ready' }, 'alarms.cancel': { id: 'a1' },
  'location.watchBackground': { intervalMs: 10000 }, 'location.watchStop': { watchId: 'w1' },
  'sensors.subscribe': { type: 'accelerometer', rateHz: 1 }, 'sensors.unsubscribe': { id: 's1' },
  'audio.setVolume': { stream: 'music', value: 7 }, 'audio.setRingerMode': { mode: 'vibrate' }, 'audio.route': { target: 'speaker' },
  'dnd.set': { filter: 'priority' }, 'torch.set': { on: true, level: 1 },
  'android.calls.place': { e164: '+15550100' }, 'android.calls.block': { e164: '+15550199' }, 'android.calls.unblock': { e164: '+15550199' },
  'android.telephony.ussd': { code: '*100#' }, 'android.calls.dtmf': { digit: '1' }, 'android.calllog.delete': { id: '1' },
  'android.calls.screenRespond': { callId: 'c1', action: 'silence' },
  'notifications.post': { title: 'Hi', body: 'There', id: 'n-shape' }, 'notifications.update': { id: 'n-shape', title: 'Hi', body: 'Again' },
  'notifications.cancel': { id: 'n-shape' }, 'notifications.createChannel': { id: 'ch1', name: 'Sample' }, 'notifications.deleteChannel': { id: 'ch1' },
  'android.notifications.dismiss': { key: '0|com.example.mail|1|sample1' }, 'android.notifications.reply': { key: '0|com.example.mail|1|sample1', actionIndex: 0, text: 'ok' },
  'android.notifications.open': { key: '0|com.example.mail|1|sample1' },
  'apps.icon': { package: 'com.example.notes' }, 'apps.launch': { package: 'com.example.notes' }, 'apps.webInstalled': { origins: ['https://example.com'] },
  'android.usage.stats': { sinceMs: T0 - DAY, untilMs: T0 },
  'android.accounts.add': { name: 'work@example.com' }, 'android.accounts.remove': { name: 'you@example.com' },
  'android.accounts.requestSync': { name: 'you@example.com' }, 'android.accounts.setPeriodicSync': { name: 'you@example.com', seconds: 3600 },
  'speech.speak': { text: 'Hello' },
  'auth.prepare': {},
  'auth.start': { url: 'https://login.example.com/auth?state=abc', nonce: 'a'.repeat(32) },
  'android.intents.start': { action: 'android.intent.action.VIEW', data: 'https://example.com' },
  'android.intents.startForResult': { action: 'android.intent.action.PICK', type: 'image/*' },
  'nfc.writeNdef': { tagId: 'tag-sample', records: [{ recordType: 'text', text: 'hi' }] }, 'nfc.makeReadOnly': { tagId: 'tag-sample' },
  'widgets.update': { title: 'Shape', id: 'w-shape' }, 'widgets.remove': { id: 'w-shape' },
  'android.tiles.request': { label: 'Sample' }, 'android.tiles.update': { label: 'Sample' },
  'display.setOrientation': { orientation: 'portrait' }, 'display.keepScreenOn': { on: true },
  'android.display.hideOverlays': { on: true }, 'display.print': {},
  'pip.enter': {}, 'wifi.suggest': { ssid: 'Sample Home' },
  'usb.list': {}, 'android.bluetooth.serial.listen': {},
  'android.calls.answer': {}, 'android.calls.reject': {}, 'android.calls.end': {}, 'android.calls.hold': { hold: true },
  'android.sms.listThreads': { limit: 3 }, 'contacts.create': { name: 'Shape Person' },
  'foreground.start': { type: 'location', title: 'Walk' }, 'foreground.update': { text: 'Halfway' },
  'media.setMetadata': { title: 'Song' }, 'media.setState': { state: 'playing' }, 'media.setActions': { actions: ['play'] },
  'location.geofenceAdd': { id: 'home', lat: 51.5, lng: -0.1, radiusM: 100 }, 'location.geofenceRemove': { id: 'home' },
  'nfc.read': {}, 'nfc.scanStart': {}, 'nfc.scanStop': {},
  'files.pickTree': {}, 'files.allowAll': {}, 'files.listVolumes': {},
  'android.intents.open': { url: 'https://example.com' }, 'android.intents.share': { text: 'hi' },
  'android.calllog.list': { limit: 3 },
};
const argsFor = (method: string, spec: Record<string, string>) => {
  if (OVERRIDE[method]) return { ...OVERRIDE[method] };
  const out: Record<string, any> = {};
  for (const [name, type] of Object.entries(spec)) {
    if (String(type).endsWith('?')) continue;
    if (type === 'number') out[name] = 1;
    else if (type === 'boolean') out[name] = true;
    else if (type === 'bytes') out[name] = new Uint8Array([1, 2, 3]);
    else if (type.endsWith('[]')) out[name] = ['x'];
    else out[name] = 'sample';
  }
  return out;
};

// ---- Pinning tests. Each names the Kotlin file whose answer it copies.

test('every method in the catalog answers with its promised fields, or is one the preview does not run', async () => {
  const p = everything();
  await connectBle(p);
  const notHere: string[] = [];
  const refused: Record<string, string> = {};
  for (const method of allMethods) {
    const m = CATALOG.methods[method];
    const args = argsFor(method, m.args || {});
    let value: any;
    try {
      const said = p.invoke(method, args);
      // Dictation takes a moment: move the clock on once its question is answered.
      if (method === 'speech.recognize') { await new Promise((r) => setTimeout(r, 5)); run(3000); }
      value = await said;
    } catch (e: any) {
      if (String(e.message).includes('does not run in the preview')) { notHere.push(method); continue; }
      expect([method, refusalCodes.has(e.code)]).toEqual([method, true]);
      refused[method] = e.code;
      continue;
    }
    checkShape(value, m.returns, method);
  }
  expect(notHere.sort()).toEqual([...NOT_HERE].sort());
  // Each refusal here is the phone's own answer to the sample arguments (an unknown id, no call, nothing connected, no
  // foreground session), not a missing answer. A new refusal shows up here and must be read before it is added.
  expect(refused).toEqual(EXPECTED_REFUSALS);
});

test('an undeclared capability is refused as not_granted, and device.id is 32 lower-case hex (DeviceIdSpec.kt)', async () => {
  const p = phone({ allowed: [], gated: ['contacts.list'], capabilities: [] });
  await expectErr(p.invoke('contacts.list', {}), 'not_granted');
  expect(await p.invoke('device.id', {})).toMatch(/^[0-9a-f]{32}$/);
});

test('contacts: ids are numbers as text, sorted by name, Contact A to Z (ContactsModule.kt)', async () => {
  const p = phone();
  const changed: any[] = [];
  p.subscribe('contacts.changed', (x: any) => changed.push(x));
  const all = (await p.invoke('contacts.list', {})) as any[];
  expect(all.map((c) => c.name)).toEqual(Array.from({ length: 26 }, (_, i) => `Contact ${String.fromCharCode(65 + i)}`));
  expect(all[0].id).toBe('1');
  expect(all[0].phones).toEqual(['+15550100']);
  expect(all.some((c) => c.phones.length === 0)).toBe(true);
  expect(all.some((c) => c.org === '')).toBe(true);
  // The query matches the display name only, not a phone or an email.
  expect(((await p.invoke('contacts.search', { query: '+15550100' })) as any[]).length).toBe(0);
  const made = (await p.invoke('contacts.create', { name: 'Sample Person', phone: '+15550150', email: 'sample@example.com' })) as any;
  expect(made.rawContactUri).toMatch(/^content:\/\/com\.android\.contacts\/raw_contacts\//);
  const back = (await p.invoke('contacts.search', { query: 'Sample Person' })) as any[];
  expect(back[0].phones).toEqual(['+15550150']);
  expect(changed.length).toBe(1);
  expect(((await p.invoke('contacts.list', { limit: 5 })) as any[]).length).toBe(5);
  await expectErr(p.invoke('contacts.get', { id: 'nope' }), 'invalid_args');
});

test('calendar: numeric calendar and event ids, read-only Holidays, weekly repeat, start order (CalendarModule.kt)', async () => {
  const p = phone();
  const cals = (await p.invoke('calendar.listCalendars', {})) as any[];
  expect(cals.find((c) => c.name === 'Holidays').writable).toBe(false);
  expect(typeof cals[0].id).toBe('number');
  const day = (await p.invoke('calendar.listEvents', { start: T0 - HOUR, end: T0 + DAY })) as any[];
  const titles = day.map((e) => e.title);
  expect(titles).toContain('Call the bank');
  expect(titles).toContain('Public holiday');
  expect(titles).not.toContain('Planning');
  expect(typeof day[0].eventId).toBe('number');
  const starts = day.map((e) => e.dtStart);
  expect([...starts].sort((a, b) => a - b)).toEqual(starts);
  await expectErr(p.invoke('calendar.create', { calendarId: '3', title: 'x', dtStart: T0, dtEnd: T0 + HOUR }), 'invalid_args');
  const made = (await p.invoke('calendar.create', { calendarId: '1', title: 'Sample', dtStart: T0 + HOUR, dtEnd: T0 + 2 * HOUR })) as any;
  const after = (await p.invoke('calendar.listEvents', { start: T0, end: T0 + DAY, calendarId: '1' })) as any[];
  expect(after.some((e) => e.eventId === made.eventId)).toBe(true);
  const weeks = (await p.invoke('calendar.listEvents', { start: T0 - 8 * DAY, end: T0 + 15 * DAY, calendarId: 1 })) as any[];
  const weekly = weeks.filter((e) => e.title === 'Weekly sync');
  expect(weekly.length).toBeGreaterThanOrEqual(3);
  expect(new Set(weekly.map((e) => e.eventId)).size).toBe(1);
  await expectErr(p.invoke('calendar.update', { eventId: weekly[0].eventId, dtStart: T0 }), 'invalid_args');
  await expectErr(p.invoke('calendar.update', { eventId: made.eventId }), 'invalid_args');
  await expectErr(p.invoke('calendar.delete', { eventId: 999 }), 'invalid_args');
});

test('sms: type is a number (1 inbox, 2 sent), ids are text, threads newest first (SmsModule.kt)', async () => {
  const succeed = phone({ choose: answer('succeed') });
  const threads = (await succeed.invoke('android.sms.listThreads', {})) as any[];
  expect(threads.length).toBe(6);
  const first = (await succeed.invoke('android.sms.listMessages', { threadId: '1' })) as any[];
  expect(first.every((m) => m.type === 1 || m.type === 2)).toBe(true);
  expect(typeof first[0].id).toBe('string');
  expect(typeof first[0].threadId).toBe('string');
  expect(typeof first[0].read).toBe('boolean');
  expect(first.map((m) => m.date)).toEqual([...first.map((m) => m.date)].sort((a, b) => b - a));
  const before = first.length;
  await succeed.invoke('android.sms.send', { to: '+15550100', body: 'Sent from the test' });
  const afterOk = (await succeed.invoke('android.sms.listMessages', { threadId: '1' })) as any[];
  expect(afterOk.length).toBe(before + 1);
  expect(afterOk[0]).toMatchObject({ body: 'Sent from the test', type: 2, read: true });

  const failed = phone({ choose: answer('fail') });
  const b2 = ((await failed.invoke('android.sms.listMessages', { threadId: '1' })) as any[]).length;
  await expectErr(failed.invoke('android.sms.send', { to: '+15550100', body: 'x' }), 'failed');
  expect(((await failed.invoke('android.sms.listMessages', { threadId: '1' })) as any[]).length).toBe(b2);

  const said = phone({ choose: answer('last') });
  const denied = await expectErr(said.invoke('android.sms.send', { to: '+15550100', body: 'x' }), 'denied');
  expect(denied.message).toBe('User denied this action');
  expect(denied.name).toBe('NotAllowedError');
  await expectErr(said.invoke('android.sms.send', { to: '*21#', body: 'x' }), 'invalid_args');
});

test('call log: numeric types, newest first, a duration on answered and outgoing calls (TelephonyModule.kt)', async () => {
  const p = phone();
  const log = (await p.invoke('android.calllog.list', {})) as any[];
  expect(log.every((c) => typeof c.type === 'number')).toBe(true);
  expect(log.map((c) => c.date)).toEqual([...log.map((c) => c.date)].sort((a, b) => b - a));
  const answered = log.filter((c) => c.type === 1 || c.type === 2);
  expect(answered.every((c) => c.duration > 0)).toBe(true);
  expect(log.filter((c) => c.type === 3).every((c) => c.duration === 0)).toBe(true);
  expect(((await p.invoke('android.calllog.list', { limit: 4 })) as any[]).length).toBe(4);
});

test('calls: state words, no active call, and E.164 numbers only (TelephonyModule.kt, BareboneInCallService.kt)', async () => {
  const states: string[] = [];
  const p = phone({ choose: answer('succeed') });
  p.subscribe('android.calls.state', (x: any) => states.push(x.state));
  await expectErr(p.invoke('android.calls.answer', {}), 'invalid_args');
  await expectErr(p.invoke('android.calls.place', { e164: '*21#' }), 'invalid_args');
  await expectErr(p.invoke('android.calls.place', { e164: '0123' }), 'invalid_args');
  await p.invoke('android.calls.place', { e164: '+15550100' });
  run(1200);
  expect(states[0]).toBe('dialing');
  expect(states).toContain('active');
  run(5000);
  expect(states[states.length - 1]).toBe('disconnected');
  await expectErr(p.invoke('android.calls.dtmf', { digit: 'x' }), 'invalid_args');
});

test('bluetooth: UUIDs are the full 36-character form in answers, 4 and 8 character input is accepted, deviceId is the MAC (BleJson.kt, BleCentral.kt)', async () => {
  const p = phone();
  await p.invoke('ble.connect', { deviceId: HR });
  run(400);
  const state = (await p.invoke('ble.state', {})) as any;
  expect(state).toMatchObject({ available: true, emulator: false, leSupported: true });
  expect('radioOwner' in state).toBe(false);
  const services = ((await p.invoke('ble.services', { deviceId: HR })) as any).services;
  expect(services.map((s: any) => s.uuid)).toContain('0000180d-0000-1000-8000-00805f9b34fb');
  const hrChar = services.find((s: any) => s.uuid.startsWith('0000180d')).characteristics[0];
  expect(hrChar.uuid).toBe('00002a37-0000-1000-8000-00805f9b34fb');
  // properties is the bit mask: NOTIFY 0x10; instanceId and descriptors as BleCentral.kt gives them.
  expect(hrChar.properties).toBe(0x10);
  expect(hrChar.descriptors).toEqual(['00002902-0000-1000-8000-00805f9b34fb']);
  expect(typeof hrChar.instanceId).toBe('number');
  expect(services.every((s: any) => s.type === 'primary')).toBe(true);
  // 4 and 8 character input, any case, reads the same characteristic.
  const short = (await p.invoke('ble.read', { deviceId: HR, service: '180A', characteristic: '2A29' })) as any;
  const full = (await p.invoke('ble.read', { deviceId: HR, service: '0000180a-0000-1000-8000-00805f9b34fb', characteristic: '00002a29-0000-1000-8000-00805f9b34fb' })) as any;
  expect(text(short.data)).toBe(text(full.data));
  // Any case is accepted and the id is the upper-case MAC; a short address is refused (BluetoothModule.kt MAC_REGEX).
  await p.invoke('ble.disconnect', { deviceId: HR });
  await p.invoke('ble.connect', { deviceId: 'c0:de:00:00:00:01' });
  run(400);
  expect((await p.invoke('ble.services', { deviceId: HR })) as any).toBeDefined();
  await expectErr(p.invoke('ble.connect', { deviceId: 'C0:DE:00' }), 'invalid_args');
});

test('bluetooth scan: name is empty when there is none, filters are honoured, manufacturer data is keyed by company id', async () => {
  const p = phone();
  const found: any[] = [];
  p.subscribe('ble.scanResult', (x: any) => found.push(x));
  await p.invoke('ble.scanStart', {});
  run(2500);
  const ids = new Set(found.map((x) => x.deviceId));
  expect(ids.has(HR) && ids.has(THERM) && ids.has(BULB) && ids.has(HEADPHONES)).toBe(true);
  const hr = found.find((x) => x.deviceId === HR);
  expect(hr.name).toBe('Heart rate monitor');
  expect(hr.serviceUuids).toEqual(['0000180d-0000-1000-8000-00805f9b34fb']);
  expect(hr.isConnectable).toBe(true);
  expect(hr.manufacturerData[89]).toBeInstanceOf(Uint8Array);
  expect(found.some((x) => x.name === '')).toBe(true);
  await p.invoke('ble.scanStop', {});

  const byName = phone();
  const named: any[] = [];
  byName.subscribe('ble.scanResult', (x: any) => named.push(x));
  await byName.invoke('ble.scanStart', { filters: [{ name: 'Light bulb' }] });
  run(2500);
  expect([...new Set(named.map((x) => x.deviceId))]).toEqual([BULB]);

  const byService = phone();
  const svc: any[] = [];
  byService.subscribe('ble.scanResult', (x: any) => svc.push(x));
  await byService.invoke('ble.scanStart', { serviceUuids: ['1809'] });
  run(2500);
  expect([...new Set(svc.map((x) => x.deviceId))]).toEqual([THERM]);

  const byMfr = phone();
  const mfr: any[] = [];
  byMfr.subscribe('ble.scanResult', (x: any) => mfr.push(x));
  await byMfr.invoke('ble.scanStart', { filters: [{ manufacturerId: 76 }] });
  run(2500);
  expect([...new Set(mfr.map((x) => x.deviceId))]).toEqual([BULB]);
});

test('bluetooth link: connect, notify and a pulse; disconnect stops the notifications (BleCentral.kt)', async () => {
  const p = phone();
  const conn: any[] = [];
  p.subscribe('ble.connection', (x: any) => conn.push(x));
  await p.invoke('ble.connect', { deviceId: HR });
  run(400);
  expect(conn[0]).toEqual({ deviceId: HR, connected: true, status: 0 });
  await expectErr(p.invoke('ble.services', { deviceId: THERM }), 'invalid_args');
  await expectErr(p.invoke('ble.connect', { deviceId: HEADPHONES }), 'unsupported');
  await p.invoke('ble.notifyStart', { deviceId: HR, service: '180d', characteristic: '2a37' });
  const pulses: any[] = [];
  p.subscribe('ble.characteristic', (x: any) => pulses.push(x));
  run(2100);
  expect(pulses.length).toBeGreaterThanOrEqual(2);
  expect(pulses[0]).toMatchObject({ deviceId: HR, service: '0000180d-0000-1000-8000-00805f9b34fb', characteristic: '00002a37-0000-1000-8000-00805f9b34fb' });
  expect(pulses[0].data.byteLength).toBe(2);
  await p.invoke('ble.disconnect', { deviceId: HR });
  run(200);
  const before = pulses.length;
  run(3000);
  expect(pulses.length).toBe(before);
  expect(conn[conn.length - 1]).toEqual({ deviceId: HR, connected: false, status: 0 });
});

test('bluetooth real: when the real radio is named, calls go to it, and its events come only from real-event', async () => {
  const calledWith: string[] = [];
  const p = phone({ real: ['ble.'], callReal: async (m: string) => { calledWith.push(m); return { real: m }; } });
  const got: any[] = [];
  p.subscribe('ble.scanResult', (x: any) => got.push(x));
  expect(await p.invoke('ble.state', {})).toEqual({ real: 'ble.state' });
  await p.invoke('ble.scanStart', {});
  run(2000);
  expect(got.length).toBe(0);
  p.deliver('ble.scanResult', { deviceId: 'AA:BB:CC:DD:EE:FF', rssi: -50 });
  expect(got.map((x) => x.deviceId)).toEqual(['AA:BB:CC:DD:EE:FF']);
  expect(calledWith).toEqual(['ble.state', 'ble.scanStart']);
});

test('keystore: AES round trip, DER signature, and alias errors (KeystoreModule.kt)', async () => {
  const p = phone();
  await p.invoke('keystore.generate', { alias: 'aes1', alg: 'AES_256' });
  await expectErr(p.invoke('keystore.generate', { alias: 'aes1', alg: 'AES_256' }), 'in_use');
  await expectErr(p.invoke('keystore.generate', { alias: 'x', alg: 'RSA' }), 'invalid_args');
  await expectErr(p.invoke('keystore.encrypt', { alias: 'nope', data: new Uint8Array([1]) }), 'invalid_args');
  const iv_and_ct = (await p.invoke('keystore.encrypt', { alias: 'aes1', data: new Uint8Array([1, 2, 3]) })) as any;
  expect(iv_and_ct.iv.byteLength).toBe(12);
  const back = (await p.invoke('keystore.decrypt', { alias: 'aes1', iv: iv_and_ct.iv, ciphertext: iv_and_ct.ciphertext })) as any;
  expect(Array.from(back.data)).toEqual([1, 2, 3]);
  const ec = (await p.invoke('keystore.generate', { alias: 'ec1', alg: 'EC_P256' })) as any;
  expect(ec.publicKeySpki.byteLength).toBeGreaterThan(0);
  const sig = (await p.invoke('keystore.sign', { alias: 'ec1', data: new Uint8Array([9]) })) as any;
  expect(sig.signature[0]).toBe(0x30);
  expect(await p.invoke('keystore.list', {})).toEqual(['aes1', 'ec1']);
  await p.invoke('keystore.delete', { alias: 'ec1' });
  expect(await p.invoke('keystore.list', {})).toEqual(['aes1']);
});

test('files: absolute paths under /storage/emulated/0, bytes on read, and a refusal outside the granted tree (FilesModule.kt)', async () => {
  const p = phone();
  const vols = (await p.invoke('files.listVolumes', {})) as any[];
  expect(vols[0].path).toBe(ROOT);
  await p.invoke('files.write', { path: `${DOCS}/t.txt`, content: 'hello\nworld' });
  const read = (await p.invoke('files.read', { path: `${DOCS}/t.txt` })) as any;
  expect(read.data).toBeInstanceOf(Uint8Array);
  expect(text(read.data)).toBe('hello\nworld');
  expect(read.mime).toBe('text/plain');
  expect(await p.invoke('files.edit', { path: `${DOCS}/t.txt`, oldText: 'world', newText: 'there' })).toEqual({ replacements: 1 });
  const ranged = (await p.invoke('files.read', { path: `${DOCS}/t.txt`, offset: 2, limit: 1 })) as any;
  expect(text(ranged.data)).toBe('there');
  expect(ranged.totalLines).toBe(2);
  await expectErr(p.invoke('files.edit', { path: `${DOCS}/t.txt`, oldText: 'nope', newText: 'x' }), 'invalid_args');
  await expectErr(p.invoke('files.stat', { path: 't.txt' }), 'not_granted');
  await expectErr(p.invoke('files.stat', { path: '/sdcard/Download/x' }), 'not_granted');
  await p.invoke('files.delete', { path: `${DOCS}/t.txt` });
  expect(((await p.invoke('files.stat', { path: `${DOCS}/t.txt` })) as any).exists).toBe(false);
});

test('files: listDir gives absolute paths; glob defaults to newest first; grep regex is on by default (FilesModule.kt, FilesText.kt)', async () => {
  const p = phone();
  const dir = (await p.invoke('files.listDir', { path: DOCS })) as any[];
  expect(dir.every((e) => e.path.startsWith(`${DOCS}/`))).toBe(true);
  expect(dir.find((e) => e.name === 'notes.md').isDir).toBe(false);
  const globbed = (await p.invoke('files.glob', { path: ROOT, pattern: '*.txt' })) as any;
  expect(globbed.paths[0]).toBe(`${ROOT}/Download/todo.txt`);
  expect(globbed.paths.every((x: string) => x.startsWith(ROOT + '/'))).toBe(true);
  expect(globbed.truncated).toBe(false);
  const grep = (await p.invoke('files.grep', { path: DOCS, pattern: 'mil+k' })) as any;
  expect(grep.matches.map((m: any) => m.path)).toContain(`${DOCS}/shopping.txt`);
  expect(grep.matches[0]).toMatchObject({ line: expect.any(Number), text: expect.any(String) });
  const context = (await p.invoke('files.grep', { path: DOCS, pattern: 'bread', regex: false, context: 1 })) as any;
  expect(context.matches[0].before).toEqual(['milk']);
  expect(context.matches[0].after).toEqual(['eggs']);
  await expectErr(p.invoke('files.grep', { path: DOCS, pattern: 'x', context: 9 }), 'invalid_args');
});

test('media: query is newest first with a default limit of 100 up to 500, videos are not listed as images (MediaModule.kt)', async () => {
  const p = phone();
  const photos = (await p.invoke('media.query', { kind: 'images' })) as any[];
  expect(photos.length).toBe(12);
  expect(typeof photos[0].id).toBe('string');
  expect(photos.map((x) => x.dateTaken)).toEqual([...photos.map((x) => x.dateTaken)].sort((a, b) => b - a));
  expect(((await p.invoke('media.query', { kind: 'images', limit: 3, offset: 1 })) as any[]).length).toBe(3);
  expect(((await p.invoke('media.query', { kind: 'video' })) as any[]).every((v) => v.durationMs > 0)).toBe(true);
  await expectErr(p.invoke('media.query', { kind: 'images', limit: 501 }), 'invalid_args');
  await expectErr(p.invoke('media.thumbnail', { id: '1', kind: 'images', size: 32 }), 'invalid_args');
  await expectErr(p.invoke('media.thumbnail', { id: '99', kind: 'images' }), 'invalid_args');
  const big = (await p.invoke('media.read', { id: '1', kind: 'images' })) as any;
  expect(big.mime).toBe('image/png');
  await expectErr(p.invoke('media.read', { id: '1', kind: 'video' }), 'unavailable');
});

test('payment: PaymentRequest is an EventTarget with an id; a declared app gets the three outcomes as DOMException names', async () => {
  const win: any = { navigator: {} };
  const request = (p: any, o: any = {}) => {
    p.install(win);
    return new win.PaymentRequest([{ supportedMethods: 'https://sample.example/pay' }], { id: 'order-1', total: { label: 'Coffee', amount: { currency: 'USD', value: '2.50' } } }, { requestPayerName: true, ...o });
  };
  const succeeds = request(phone({ capabilities: ['payments.request'], choose: answer('succeed') }));
  expect(succeeds).toBeInstanceOf(win.PaymentRequest);
  expect(succeeds).toBeInstanceOf(EventTarget);
  expect(succeeds.id).toBe('order-1');
  expect(succeeds.shippingAddress).toBeNull();
  expect(succeeds.shippingOption).toBeNull();
  expect(succeeds.shippingType).toBeNull();
  expect(await succeeds.hasEnrolledInstrument()).toBe(true);
  expect(await succeeds.canMakePayment()).toBe(true);
  const resp = await succeeds.show();
  expect(resp.payerName).toBe('Sample Payer');
  expect(resp.payerEmail).toBeNull();
  expect(resp.requestId).toBe('order-1');
  await resp.complete('success');

  const failed = request(phone({ capabilities: ['payments.request'], choose: answer('fail') }));
  const f = await failed.show().catch((e: any) => e);
  expect(f.name).toBe('OperationError');
  expect(f).toBeInstanceOf(DOMException);
  const cancelled = request(phone({ capabilities: ['payments.request'], choose: answer('last') }));
  const c = await cancelled.show().catch((e: any) => e);
  expect(c.name).toBe('AbortError');
  expect(c).toBeInstanceOf(DOMException);
  await expect(request(phone({ capabilities: ['payments.request'], choose: answer('succeed') })).show()).resolves.toBeDefined();
});

test('payment: an app that did not declare payments.request has no PaymentRequest at all (BareboneWebViewConfig.kt)', async () => {
  const p = phone({ capabilities: [], choose: answer('succeed') });
  const win: any = { navigator: {} };
  p.install(win);
  expect(win.PaymentRequest).toBeUndefined();
});

test('checks never ask: the configured outcome is used, and real BLE is not reached', async () => {
  const asked = (): never => { throw new Error('a check must not ask'); };
  const check = phone({ check: true, outcome: 'fail', choose: asked, real: ['ble.'], callReal: asked, capabilities: ['payments.request'] });
  await expectErr(check.invoke('android.sms.send', { to: '+15550100', body: 'x' }), 'failed');
  expect(((await check.invoke('ble.state', {})) as any).available).toBe(true);
  const win: any = { navigator: {} };
  check.install(win);
  const failed = await new win.PaymentRequest([{ supportedMethods: 'x' }], { total: { amount: { currency: 'USD', value: '1' } } }).show().catch((e: any) => e);
  expect(failed.name).toBe('OperationError');

  const ok = phone({ check: true, outcome: 'succeed', choose: asked, capabilities: ['payments.request'] });
  await ok.invoke('android.sms.send', { to: '+15550100', body: 'x' });
  ok.install(win);
  const resp = await new win.PaymentRequest([{ supportedMethods: 'x' }], { total: { amount: { currency: 'USD', value: '1' } } }).show();
  expect(typeof resp.requestId).toBe('string');
});

test('an answer the app edits does not change the sample phone', async () => {
  const p = phone();
  const one = (await p.invoke('contacts.get', { id: '1' })) as any;
  one.name = 'Changed by the app';
  one.phones.push('+15550999');
  const again = (await p.invoke('contacts.get', { id: '1' })) as any;
  expect(again.name).toBe('Contact A');
  expect(again.phones).toEqual(['+15550100']);
  const list = (await p.invoke('contacts.list', {})) as any[];
  list.length = 0;
  expect(((await p.invoke('contacts.list', {})) as any[]).length).toBe(26);
});

test('notifications: ids are a list of text, dismiss removes one and emits removed (NotificationsSpec.kt, NotificationsModule.kt)', async () => {
  const p = phone();
  const active = (await p.invoke('android.notifications.active', {})) as any[];
  expect(active[0]).toMatchObject({ package: 'com.example.mail', appLabel: 'Mail', ongoing: false, redacted: false });
  expect(active[0].actions[0]).toMatchObject({ index: 0, reply: true });
  const removed: any[] = [];
  p.subscribe('android.notifications.removed', (x: any) => removed.push(x));
  await p.invoke('android.notifications.dismiss', { key: active[0].key });
  expect(removed).toEqual([{ key: active[0].key, reason: 'dismissed' }]);
  expect(((await p.invoke('android.notifications.active', {})) as any[]).length).toBe(1);
  await expectErr(p.invoke('android.notifications.dismiss', { key: 'nope' }), 'invalid_args');
  await p.invoke('notifications.post', { title: 'Hi', body: 'There', id: 'n1' });
  expect(await p.invoke('notifications.list', {})).toEqual(['n1']);
  await expectErr(p.invoke('notifications.update', { id: 'nope', title: 'x', body: 'y' }), 'invalid_args');
});

test('alarms: ids are text, the time must be in the future, at most 100, and a fired alarm is gone (AlarmsModule.kt)', async () => {
  const p = phone();
  const fired: any[] = [];
  p.subscribe('alarms.fired', (x: any) => fired.push(x));
  const made = (await p.invoke('alarms.schedule', { triggerAt: T0 + 1000, title: 'Tea', body: 'Ready' })) as any;
  expect(made.exact).toBe(true);
  expect(typeof made.id).toBe('string');
  await expectErr(p.invoke('alarms.schedule', { triggerAt: T0 - 1, title: 'x', body: 'y' }), 'invalid_args');
  run(1200);
  expect(fired.map((x) => x.title)).toEqual(['Tea']);
  expect(await p.invoke('alarms.list', {})).toEqual([]);
  await expectErr(p.invoke('alarms.cancel', { id: made.id }), 'invalid_args');
});

test('sensors: camelCase names, at most 4 subscriptions, the rate is clamped to 1-50 (SensorSpec.kt)', async () => {
  const p = phone();
  const list = (await p.invoke('sensors.list', {})) as any[];
  expect(list.map((s) => s.type)).toContain('stepCounter');
  expect(list.map((s) => s.type)).toContain('ambientTemperature');
  const subs: string[] = [];
  for (const type of ['accelerometer', 'gyroscope', 'light', 'proximity', 'pressure']) {
    // "gyroscope" is not in the sample list, so it is refused on purpose.
    if (type === 'gyroscope') { await expectErr(p.invoke('sensors.subscribe', { type, rateHz: 5 }), 'invalid_args'); continue; }
    subs.push(((await p.invoke('sensors.subscribe', { type, rateHz: 500 })) as any).id);
  }
  // A fifth sensor is refused: at most 4 at a time (SensorSpec.kt).
  await expectErr(p.invoke('sensors.subscribe', { type: 'humidity' }), 'in_use');
  const readings: any[] = [];
  p.subscribe('sensors.reading', (x: any) => readings.push(x));
  run(1200);
  expect(readings.every((r) => typeof r.type === 'string' && Array.isArray(r.values))).toBe(true);
  expect(new Set(readings.map((r) => r.type))).toEqual(new Set(['accelerometer', 'light', 'proximity', 'pressure']));
  await p.invoke('sensors.unsubscribe', { id: subs[0] });
  const steps = (await p.invoke('sensors.stepsToday', {})) as any;
  expect(steps.days.length).toBe(7);
});

test('location: a background watch needs a location foreground session, is capped at 4, and a fix has its fields (LocationSpec.kt)', async () => {
  const p = phone();
  await expectErr(p.invoke('location.watchBackground', { intervalMs: 10000 }), 'failed');
  await p.invoke('foreground.start', { type: 'location', title: 'Walk' });
  await expectErr(p.invoke('location.watchBackground', { intervalMs: 1000 }), 'invalid_args');
  const fixes: any[] = [];
  p.subscribe('location.fix', (x: any) => fixes.push(x));
  const ids: string[] = [];
  for (let i = 0; i < 4; i++) ids.push(((await p.invoke('location.watchBackground', { intervalMs: 10000 })) as any).watchId);
  await expectErr(p.invoke('location.watchBackground', { intervalMs: 10000 }), 'in_use');
  run(10100);
  expect(fixes[0]).toMatchObject({ provider: 'gps', time: expect.any(Number) });
  expect(typeof fixes[0].lat).toBe('number');
  expect(fixes[0].accuracy).toEqual(expect.any(Number));
  await p.invoke('location.watchStop', { watchId: ids[0] });
  await expectErr(p.invoke('location.watchStop', { watchId: ids[0] }), 'invalid_args');
});

test('geofences: at most 20, and removing an unknown one is refused (GeofenceSpec.kt)', async () => {
  const p = phone();
  for (let i = 0; i < 20; i++) await p.invoke('location.geofenceAdd', { id: `g${i}`, lat: 51.5, lng: -0.1, radiusM: 100 });
  await expectErr(p.invoke('location.geofenceAdd', { id: 'g20', lat: 51.5, lng: -0.1, radiusM: 100 }), 'in_use');
  await p.invoke('location.geofenceRemove', { id: 'g0' });
  await expectErr(p.invoke('location.geofenceRemove', { id: 'g0' }), 'invalid_args');
});

test('wifi: security and band words, strongest first, and suggest says added or duplicate (WifiSpec.kt, WifiModule.kt)', async () => {
  const p = phone();
  const scan = (await p.invoke('wifi.scan', {})) as any;
  expect(scan.networks.map((n: any) => n.level)).toEqual([...scan.networks.map((n: any) => n.level)].sort((a: number, b: number) => b - a));
  expect(scan.networks.every((n: any) => ['enterprise', 'wpa2-wpa3', 'wpa3', 'owe', 'wpa2', 'wpa', 'wep', 'open'].includes(n.security))).toBe(true);
  expect(scan.networks.every((n: any) => ['2.4 GHz', '5 GHz', '6 GHz', null].includes(n.band))).toBe(true);
  expect(await p.invoke('wifi.suggest', { ssid: 'Sample Home' })).toEqual({ status: 'added' });
  expect(await p.invoke('wifi.suggest', { ssid: 'Sample Home' })).toEqual({ status: 'duplicate' });
  await expectErr(p.invoke('wifi.suggest', { ssid: '' }), 'invalid_args');
});

test('audio and torch: stream names, ringer words, device types, and the level range (AudioModule.kt, TorchModule.kt)', async () => {
  const p = phone();
  const vols = (await p.invoke('audio.getVolumes', {})) as any;
  expect(Object.keys(vols).sort()).toEqual(['alarm', 'music', 'notification', 'ring', 'voiceCall']);
  expect(vols.music).toEqual({ value: 6, max: 15 });
  expect(await p.invoke('audio.setVolume', { stream: 'music', value: 99 })).toEqual({ value: 15, max: 15 });
  await expectErr(p.invoke('audio.setVolume', { stream: 'music', value: 1.5 }), 'invalid_args');
  await expectErr(p.invoke('audio.setVolume', { stream: 'call', value: 1 }), 'invalid_args');
  expect(await p.invoke('audio.setRingerMode', { mode: 'vibrate' })).toEqual({ mode: 'vibrate' });
  await expectErr(p.invoke('audio.setRingerMode', { mode: 'loud' }), 'invalid_args');
  const devs = (await p.invoke('audio.devices', {})) as any[];
  expect(devs.every((d) => typeof d.id === 'string' && ['speaker', 'earpiece', 'wired', 'bluetooth', 'usb', 'other'].includes(d.type))).toBe(true);
  expect(await p.invoke('torch.state', {})).toEqual({ available: true, on: false, maxLevel: 1 });
  await expectErr(p.invoke('torch.set', { on: true, level: 2 }), 'invalid_args');
});

test('system stats: thermal status is a word, battery temperature is a number (SystemStatsModule.kt)', async () => {
  const p = phone();
  const s = (await p.invoke('system.stats', {})) as any;
  expect(typeof s.thermal.status).toBe('string');
  expect(['none', 'light', 'moderate', 'severe', 'critical', 'emergency', 'shutdown', 'unknown']).toContain(s.thermal.status);
  expect(typeof s.battery.tempC).toBe('number');
});

test('bonds and devices: bond state words and the link type (BleAdapter.kt)', async () => {
  const p = phone();
  const bonded = (await p.invoke('android.ble.bonded', {})) as any[];
  expect(bonded[0]).toMatchObject({ deviceId: HR, address: HR, bondState: 'bonded', type: 'le' });
  expect(['bonded', 'bonding', 'none']).toContain(bonded[0].bondState);
  expect(['le', 'classic', 'dual', 'unknown']).toContain(bonded[0].type);
});

test('nfc: a read with no tag is a cancel, the tag event lists ndef records (NfcModule.kt)', async () => {
  const cancel = phone({ choose: answer('cancel') });
  await expectErr(cancel.invoke('nfc.read', {}), 'cancelled');
  const read = (await phone({ choose: answer('succeed') }).invoke('nfc.read', {})) as any;
  expect(read.idHex).toMatch(/^[0-9A-F]+$/);
  const p = phone();
  const tags: any[] = [];
  p.subscribe('nfc.tag', (x: any) => tags.push(x));
  await p.invoke('nfc.scanStart', {});
  run(2100);
  expect(tags[0].techs).toContain('Ndef');
  expect(tags[0].ndef.records[0]).toMatchObject({ tnf: 1, type: 'T', payload: expect.any(Uint8Array) });
  expect(tags[0].ndef.canMakeReadOnly).toBe(true);
});

test('auth: the nonce is 32 lower-case hex, the redirect is <package>.auth:/cb/<nonce>, and a started sign-in needs a prepared nonce (AuthModule.kt)', async () => {
  const p = phone();
  const prep = (await p.invoke('auth.prepare', {})) as any;
  expect(prep.nonce).toMatch(/^[0-9a-f]{32}$/);
  expect(prep.redirectUri).toBe(`app.barebone.auth:/cb/${prep.nonce}`);
  const done = (await p.invoke('auth.start', { url: 'https://login.example.com/auth?state=abc', nonce: prep.nonce })) as any;
  expect(done.url.startsWith(`app.barebone.auth:/cb/${prep.nonce}?`)).toBe(true);
  await expectErr(p.invoke('auth.start', { url: 'http://login.example.com/', nonce: prep.nonce }), 'invalid_args');
  await expectErr(p.invoke('auth.start', { url: 'https://login.example.com/', nonce: 'a'.repeat(32) }), 'invalid_args');
  const cancel = phone({ choose: answer('last') });
  const pr2 = (await cancel.invoke('auth.prepare', {})) as any;
  await expectErr(cancel.invoke('auth.start', { url: 'https://login.example.com/', nonce: pr2.nonce }), 'cancelled');
});

test('pictures: a picked image is a real picture, and a picked video is not in the preview (FilesModule.kt pickMedia)', async () => {
  const p = phone({ choose: answer('succeed') });
  const picked = (await p.invoke('files.pickMedia', { mime: 'image/png' })) as any;
  expect(picked.mime).toBe('image/png');
  expect(typeof picked.url).toBe('string');
  await expectErr(p.invoke('files.pickMedia', { mime: 'text/plain' }), 'invalid_args');
  await expectErr(p.invoke('files.pickMedia', { mime: 'video/mp4' }), 'unavailable');
  await expectErr(phone({ choose: answer('last') }).invoke('files.pickMedia', { mime: 'image/png' }), 'cancelled');
});

test('apps and usage: package names and the launchable set (AppsModule.kt, UsageModule.kt)', async () => {
  const p = phone();
  const apps = (await p.invoke('apps.list', {})) as any[];
  expect(apps.every((a) => /^[a-z][\w]*(\.[\w]+)+$/i.test(a.package))).toBe(true);
  await expectErr(p.invoke('apps.launch', { package: 'not a package' }), 'invalid_args');
  await expectErr(p.invoke('apps.launch', { package: 'com.example.none' }), 'unavailable');
  const usage = (await p.invoke('android.usage.stats', { sinceMs: T0 - DAY, untilMs: T0 })) as any[];
  expect(usage.every((u) => typeof u.foregroundMs === 'number')).toBe(true);
});

test('speech: the id is text, and an empty text is invalid (SpeechModule.kt)', async () => {
  const p = phone();
  const said = (await p.invoke('speech.speak', { text: 'Hello' })) as any;
  expect(typeof said.id).toBe('string');
  await expectErr(p.invoke('speech.speak', { text: '' }), 'invalid_args');
  await expectErr(p.invoke('speech.speak', { text: 'Hi', lang: 'English' }), 'invalid_args');
});

test('dictation: listening, a partial text, then the outcome; finish keeps the words (SpeechModule.kt)', async () => {
  const caps = { allowed: allMethods, gated: allMethods, capabilities: allCaps };
  const settle = () => new Promise((r) => setTimeout(r, 5));
  for (const [pick, code] of [['succeed', ''], ['fail', ''], ['cancel', 'cancelled']]) {
    const m = phone({ ...caps, choose: answer(pick) });
    const heard: string[] = [];
    m.subscribe('speech.listening', () => heard.push('listening'));
    m.subscribe('speech.partial', (p: any) => heard.push(p.text));
    const said = m.invoke('speech.recognize', {});
    const checked = code ? expectErr(said, code) : said;
    await settle();
    run(3000);
    const r = await checked;
    if (!code) { expect(r.text).toBe(pick === 'fail' ? '' : 'Remind me to buy milk'); expect(heard).toEqual(pick === 'fail' ? ['listening'] : ['listening', 'Remind me to']); }
  }
  const m = phone(caps);
  const said = m.invoke('speech.recognize', {});
  await settle();
  await expectErr(m.invoke('speech.recognize', {}), 'in_use');
  run(900);
  await m.invoke('speech.finish', {});
  expect((await said).text).toBe('Remind me to');
});

test('every page that loads probe.js loads mock.js just before it', () => {
  const boot = resolve(import.meta.dir, '../apps/draft/__boot');
  for (const file of ['boot.js', 'tests.html']) {
    const scripts = [...readFileSync(resolve(boot, file), 'utf8').matchAll(/<script src="([^"]+)"/g)].map((m) => m[1].split('/').pop());
    expect([file, scripts[scripts.indexOf('probe.js') - 1]]).toEqual([file, 'mock.js']);
  }
});
