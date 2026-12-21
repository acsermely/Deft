// Sample data for the desktop preview. Shapes follow the native contract (state.get, apps.*, log.list, config.*).
const MIN = 60e3;
const HOUR = 3600e3;

const grant = (cap, title, description, level) => ({ cap, title, description, level, granted: level !== 'DENIED' });

/** Returns a fresh database for one mock session. */
export function sampleDb() {
  const now = Date.now();
  const files = {
    'theme.toml': '# Launcher colours. Written by the Appearance page.\naccent = "ember"\nappearance = "auto"\n',
    'shell.toml': '# Home screen and dock.\ntype_scale = 1.0\nrecents_count = 6\nwallpaper = "#1b1d22"\nsearch_center = false\ndock_radius = 28\ndock_alpha = 0.72\n',
    'links.toml': '# Where web links open.\nfallback_browser = ""\nopen_in = "tab"\n',
    'limits.toml': '# Limits for apps the agent writes.\nmax_text_bytes = 524288\nmax_binary_bytes = 20971520\nmax_files = 200\nmax_package_bytes = 33554432\n',
    'agent.toml': '# Agent model and behaviour. The API key is kept encrypted, not in this file.\nmodel = "quick-free"\neffort = "medium"\nfast = false\nweb_read = true\nmax_tokens = 4096\ncontext_window = 32000\n',
  };
  const details = {
    'a-clock': {
      grants: [grant('alarms', 'Alarms', 'Set alarms that ring on this phone.', 'WHILE_USING'), grant('notify', 'Notifications', 'Show a reminder when an alarm is due.', 'WHILE_USING')],
      special: [{ cap: 'calls', title: 'Phone calls', description: 'Answer and place calls.', granted: false }],
      background: { declared: true, granted: true, runs: [{ at: now - HOUR, result: 'alarm · finished · 1.2 s' }, { at: now - 26 * HOUR, result: 'alarm · finished · 0.9 s' }] },
      tools: { available: [{ name: 'clock.now', description: 'Current time and time zone' }, { name: 'clock.setAlarm (isolated)', description: 'Set an alarm at a time' }], enabled: true },
      openWith: [],
      files: null,
      project: { slug: 'clock', path: '/data/data/app.barebone/files/barebone/local/clock' },
    },
    'a-notes': {
      grants: [], special: [], background: null,
      tools: { available: [{ name: 'notes.search', description: 'Search your notes' }], enabled: false },
      openWith: [], files: { folder: null }, project: { slug: 'notes', path: '/data/data/app.barebone/files/barebone/local/notes' },
    },
    'p:scratch': {
      grants: [], special: [], background: null, tools: null, openWith: [], files: null,
      project: { slug: 'scratch', path: '/data/data/app.barebone/files/barebone/local/scratch' },
    },
    'w-weather': {
      grants: [grant('location', 'Location', 'Shows the forecast where you are.', 'WHILE_USING'), grant('notify', 'Notifications', 'Warn you about storms nearby.', 'DENIED')],
      special: [], background: { declared: true, granted: false, runs: [{ at: now - 5 * HOUR, result: 'schedule · finished · 0.4 s' }] },
      tools: null, openWith: [], files: null, project: null,
    },
    'w-maps': {
      grants: [grant('location', 'Location', 'Shows your position on the map.', 'WHILE_USING')],
      special: [{ cap: 'accessibility', title: 'Accessibility', description: 'Read the screen to help with directions.', granted: false }],
      background: null, tools: null,
      openWith: [{ key: 'geo', label: 'Map links from other apps' }],
      files: { folder: 'maps-lite' }, project: null,
    },
    'w-intranet': {
      grants: [grant('net.local', 'Local network', 'Reach devices on your Wi-Fi.', 'DENIED')],
      special: [], background: null, tools: null, openWith: [], files: null, project: null,
    },
  };
  const apps = [
    { id: 'a-clock', name: 'Clock', origin: 'https://clock.app.barebone.internal', startUrl: 'https://clock.app.barebone.internal/', kind: 'mine', slug: 'clock', insecure: false, icon: null },
    { id: 'a-notes', name: 'Notes', origin: 'https://notes.app.barebone.internal', startUrl: 'https://notes.app.barebone.internal/', kind: 'mine', slug: 'notes', insecure: false, icon: null },
    { id: null, name: 'Scratch pad', origin: '', startUrl: '', kind: 'mine', slug: 'scratch', insecure: false, icon: null },
    { id: 'w-weather', name: 'Weather', origin: 'https://weather.example.org', startUrl: 'https://weather.example.org/app', kind: 'website', slug: null, insecure: false, icon: null },
    { id: 'w-maps', name: 'Maps Lite', origin: 'https://maps.example.net', startUrl: 'https://maps.example.net/', kind: 'website', slug: null, insecure: false, icon: null },
    { id: 'w-intranet', name: 'Team intranet', origin: 'http://intranet.example', startUrl: 'http://intranet.example/', kind: 'website', slug: null, insecure: true, icon: null },
  ];
  const log = [
    { at: now - 4 * MIN, appId: 'a-clock', appName: 'Clock', capability: 'alarms', method: 'alarms.set', result: 'ok', detail: '07:00' },
    { at: now - 20 * MIN, appId: 'w-weather', appName: 'Weather', capability: 'location', method: 'location.current', result: 'ok', detail: '' },
    { at: now - 45 * MIN, appId: 'w-maps', appName: 'Maps Lite', capability: 'location', method: 'location.current', result: 'confirmed', detail: 'Asked each time' },
    { at: now - 2 * HOUR, appId: 'w-weather', appName: 'Weather', capability: 'net.fetch', method: 'fetch', result: 'ok', detail: 'api.example.org' },
    { at: now - 3 * HOUR, appId: 'w-maps', appName: 'Maps Lite', capability: 'notify', method: 'notify.show', result: 'denied', detail: '' },
    { at: now - 7 * HOUR, appId: 'a-clock', appName: 'Clock', capability: 'alarms', method: 'alarms.set', result: 'ok', detail: '06:30' },
  ];
  const state = {
    version: '1.7.0',
    debug: true,
    sharedFolders: false,
    theme: {
      accent: 'ember', appearance: 'auto', reduceTransparency: false, monochromeIcons: false,
      presets: [
        { name: 'ember', value: '#e8622c' }, { name: 'red', value: 'oklch(0.58 0.21 27)' },
        { name: 'violet', value: '#bd93f9' }, { name: 'frost', value: '#88c0d0' },
        { name: 'blue', value: '#7aa2f7' }, { name: 'pink', value: '#f472b6' },
        { name: 'teal', value: '#0f6f73' }, { name: 'amber', value: '#e0a33a' },
      ],
      wallpaperValue: 'wallpaper',
    },
    home: { typeScale: 1.0, recentsCount: 6, wallpaper: '#1b1d22', searchCenter: false },
    links: { fallbackBrowser: '', customTabs: true },
    limits: { maxTextBytes: 524288, maxBinaryBytes: 20971520, maxFiles: 200, maxPackageBytes: 33554432 },
    agent: {
      signedIn: true, keySource: 'sign_in', model: 'quick-free',
      models: [
        { id: 'quick-free', label: 'Quick', free: true },
        { id: 'balanced', label: 'Balanced', free: false },
        { id: 'deep', label: 'Deep', free: false },
      ],
      modelKnown: true,
      freeNote: 'Quick is free with a daily limit. Balanced and Deep use your plan.',
      effort: 'medium', efforts: ['low', 'medium', 'high'],
      fast: false, webRead: true, webLabel: 'Fetch pages you ask about',
      maxTokens: 4096, contextWindow: 32000,
    },
    roles: { home: true, browser: false },
  };
  return { state, apps, details, log, files, defaults: { ...files } };
}
